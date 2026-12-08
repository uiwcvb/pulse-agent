"""End-to-end objective probe matrix for the v4.0.65 notification pipeline overhaul (BUG-2026-12-08-01)."""
from __future__ import annotations

import os
import sys
import time
from pathlib import Path

from fastapi.testclient import TestClient
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from core.notification_hub import NotificationHub, normalize_conversation_title
from main import create_app
from security import CryptoBox, b64, unb64
from storage import Store
from vault_manager import Vault


def _make_hub(tmp_path: Path) -> tuple[Store, Vault, NotificationHub]:
    data_dir = tmp_path / 'data'
    store = Store(data_dir)
    vault = Vault(data_dir / 'memory_vault')
    return store, vault, NotificationHub(store, vault)


def test_probe_1_messaging_style_and_inbox_lines_preserved_losslessly(tmp_path: Path):
    """All 5 folded MessagingStyle messages and folded-count hints must survive into session history."""
    _, _, hub = _make_hub(tmp_path)
    now_ms = int(time.time() * 1000)
    res = hub.ingest_raw_notifications([
        {
            'seq': 1,
            'package': 'com.tencent.mm',
            'app': '微信',
            'conversation_title': '信工俱乐部',
            'title': '信工俱乐部',
            'text': '[5条]彭吉旭: 安全知识竞赛通知.docx',
            'timestamp_ms': now_ms,
            'messages': [
                {'sender': '杨镇银', 'text': '明天上午一教211答疑验收', 'timestamp_ms': now_ms - 40000},
                {'sender': '杨镇银', 'text': '地点更正为一教213，带电脑插线板', 'timestamp_ms': now_ms - 30000},
                {'sender': '杨镇银', 'text': '12-10周四下午基教全员必须答辩', 'timestamp_ms': now_ms - 20000},
                {'sender': '李明', 'text': '收到！', 'timestamp_ms': now_ms - 10000},
                {'sender': '彭吉旭', 'text': '安全知识竞赛通知.docx', 'timestamp_ms': now_ms},
            ],
        },
        {
            'seq': 2,
            'package': 'com.tencent.mm',
            'app': '微信',
            'title': '教务通知群',
            'text': '[4条]班长: 最后一条摘要',
            'timestamp_ms': now_ms,
        },
    ], from_push=True, max_seq=2)
    assert res['added'] == 2
    assert res['updated'] == 4  # 4 additional lines expanded into 信工俱乐部
    q = hub.query_inbox(app_query='信工俱乐部', mark_seen=False)
    assert q['count'] == 1
    hist = '\n'.join(q['notifications'][0]['history'])
    assert '一教211答疑验收' in hist
    assert '地点更正为一教213' in hist
    assert '12-10周四下午基教全员必须答辩' in hist
    assert '安全知识竞赛通知.docx' in hist
    assert q['notifications'][0]['has_unexpanded_fold'] is False

    q2 = hub.query_inbox(app_query='教务通知群', mark_seen=False)
    assert q2['count'] == 1
    assert q2['notifications'][0]['has_unexpanded_fold'] is True
    assert q2['notifications'][0]['folded_count'] == 4


def test_probe_2_qq_dynamic_unread_suffix_normalized_and_migrated(tmp_path: Path):
    """QQ `(2条新消息)..(24条新消息)` must converge into ONE session, never evicting older groups."""
    store, vault, hub = _make_hub(tmp_path)
    now_ms = int(time.time() * 1000)
    assert normalize_conversation_title('星河社（星河大学）(24条新消息)') == '星河社（星河大学）'
    assert normalize_conversation_title('BlueV Creator Community：') == 'BlueV Creator Community'

    batch = [
        {'seq': 1, 'package': 'com.tencent.mm', 'app': '微信', 'title': '信工俱乐部', 'text': '重要答辩通知', 'timestamp_ms': now_ms - 500000}
    ]
    for i in range(2, 26):
        batch.append({
            'seq': i,
            'package': 'com.tencent.mobileqq',
            'app': 'QQ',
            'title': f'捏麻麻滴小团体({i}条新消息)',
            'text': f'路人: 水群消息 {i}',
            'timestamp_ms': now_ms - (30 - i) * 1000,
        })
    hub.ingest_raw_notifications(batch, from_push=True, max_seq=25)
    inbox = store.state['notification_inbox']
    assert len(inbox) == 2
    qq_entry = next(x for x in inbox if x['package'] == 'com.tencent.mobileqq')
    assert qq_entry['title'] == '捏麻麻滴小团体'
    assert len(qq_entry['history']) == 24

    # Also verify lossless migration of legacy fragmented entries on restart
    store.state['notification_inbox'] = [
        {'id': 'a', 'conv_key': 'com.tencent.mobileqq::星河社', 'package': 'com.tencent.mobileqq', 'app': 'QQ', 'title': '星河社', 'text': '第一条', 'history': ['[08:00] 第一条'], 'fingerprints': ['f1'], 'timestamp': time.time() - 60, 'time_bj': '2026-12-08 08:00:00'},
        {'id': 'b', 'conv_key': 'com.tencent.mobileqq::星河社(2条新消息)', 'package': 'com.tencent.mobileqq', 'app': 'QQ', 'title': '星河社(2条新消息)', 'text': '第二条', 'history': ['[08:01] 第二条'], 'fingerprints': ['f2'], 'timestamp': time.time() - 30, 'time_bj': '2026-12-08 08:01:00'},
    ]
    store.save()
    hub2 = NotificationHub(store, vault)
    assert len(store.state['notification_inbox']) == 1
    assert store.state['notification_inbox'][0]['title'] == '星河社'
    assert len(store.state['notification_inbox'][0]['history']) == 2
    assert hub2.get_pipeline_metrics()['inbox_sessions'] == 1


def test_probe_3_120_burst_idempotency_and_pipeline_accounting(tmp_path: Path):
    """120 distinct bursts + duplicate replay achieve 100% recall, 0 duplicates, and exact metrics."""
    store, _, hub = _make_hub(tmp_path)
    now_ms = int(time.time() * 1000)
    items = [
        {
            'seq': i,
            'package': 'com.tencent.mm',
            'app': '微信',
            'title': f'课程群-{i}',
            'text': f'PROBE-TOKEN-{i}',
            'timestamp_ms': now_ms + i * 100,
        }
        for i in range(1, 121)
    ]
    r1 = hub.ingest_raw_notifications(items[:50], from_push=True, max_seq=50)
    r2 = hub.ingest_raw_notifications(items[50:100], from_push=True, max_seq=100)
    r3 = hub.ingest_raw_notifications(items[100:], from_push=True, max_seq=120)
    # Replay batch 2 to test idempotency under network retry
    r_dup = hub.ingest_raw_notifications(items[50:100], from_push=True, max_seq=100)

    assert r1['added'] == 50 and r2['added'] == 50 and r3['added'] == 20
    assert r_dup['added'] == 0 and r_dup['updated'] == 0 and r_dup['deduped'] == 50
    assert len(store.state['notification_inbox']) == 120
    tokens_found = {it['text'] for it in store.state['notification_inbox']}
    assert len(tokens_found) == 120
    m = hub.get_pipeline_metrics()
    assert m['ingested_new'] == 120
    assert m['deduped'] == 50
    assert m['last_ack_seq'] == 120


def test_probe_4_active_chat_delta_breaks_idle_gate_deadlock(tmp_path: Path):
    """Minimal-token `[新通知]` block with per-session cursor breaks idle deadlock and avoids duplicate injection."""
    store, _, hub = _make_hub(tmp_path)
    store.state['last_user'] = time.time() - 5.0  # User actively chatting!
    hub.ingest_raw_notifications([
        {
            'seq': 10,
            'package': 'com.tencent.mm',
            'app': '微信',
            'title': '信工俱乐部',
            'text': '杨镇银: 明天上午一教213答疑，周四基教答辩',
            'timestamp_ms': int(time.time() * 1000),
        }
    ], from_push=True, max_seq=10)

    delta_turn_1 = hub.build_turn_delta_hint(max_items=8, mark_delivered=True, session_key='phone:companion')
    assert '[新通知]' in delta_turn_1
    assert '信工俱乐部' in delta_turn_1
    assert '一教213答疑' in delta_turn_1
    assert 'add_filter' in delta_turn_1

    # Second turn in the same session with no new notifications produces empty delta (0 tokens)
    delta_turn_2 = hub.build_turn_delta_hint(max_items=8, mark_delivered=True, session_key='phone:companion')
    assert delta_turn_2 == ''
    # Another independent session/bot still sees it via its own cursor (zero cross-session clobbering!)
    delta_other_session = hub.build_turn_delta_hint(max_items=8, mark_delivered=True, session_key='pc:companion')
    assert '信工俱乐部' in delta_other_session
    assert hub.get_pipeline_metrics()['delivered_to_chat'] == 2


def test_probe_7_curiosity_continues_main_conversation_with_shared_cursor(tmp_path: Path):
    """Periodic curiosity continues the main conversation history directly (no isolated session) and shares the unified notification cursor."""
    import asyncio
    app = create_app(data_dir=tmp_path / 'cur_main_ctx', scheduler=False)
    store = app.state.store
    brain = app.state.brain
    store.update_config({'small_brain': {'api_key': 'test-key', 'model': 'deepseek-v4-1-flash-1017'}, 'default_model': 'deepseek-v4-1-flash-1017'})
    store.message('user', '明天上午一教有没有课？', bot_id='companion', source='phone')
    store.message('assistant', '课表上午没课，有事我随时提醒你喵。', bot_id='companion', source='phone', llm_text='课表上午没课，有事我随时提醒你喵。')
    brain.notification_hub.ingest_raw_notifications([{
        'seq': 1,
        'package': 'com.tencent.mm',
        'app': '微信',
        'title': '信工俱乐部',
        'text': '杨镇银: 明天上午一教213答疑',
        'timestamp_ms': int(time.time() * 1000),
    }])

    captured: list[list[dict]] = []

    async def fake_complete_silent(messages, tools=None, big=False, bot_id=None, tool_choice=None):
        captured.append(list(messages))
        return {'role': 'assistant', 'content': '主人，信工俱乐部刚发通知明天上午一教213答疑喵！'}

    brain.llm.complete_silent = fake_complete_silent
    res = asyncio.run(brain.curiosity(manual=True, bot_id='companion', source='phone'))
    assert res and captured
    sent_msgs = captured[0]
    # Must contain actual main conversation history (continuing main dialog, not a fresh 2-message silo!)
    assert len(sent_msgs) >= 4
    assert any('明天上午一教有没有课' in str(m.get('content', '')) for m in sent_msgs)
    assert '[新通知]' in str(sent_msgs[-1].get('content', ''))
    assert '一教213答疑' in str(sent_msgs[-1].get('content', ''))
    # Unified cursor is now advanced -> immediate next chat turn won't re-inject the same notification
    next_delta, cnt = brain.notification_hub.format_compact_unread('phone:companion', advance=False)
    assert cnt == 0 and next_delta == ''


def test_probe_5_adversarial_filter_zero_false_positives_on_im(tmp_path: Path):
    """Noise floods are 100% blocked while IM/SMS chats mentioning VPN/流量 have 0% false positives."""
    store, _, hub = _make_hub(tmp_path)
    now_ms = int(time.time() * 1000)
    res = hub.ingest_raw_notifications([
        # Noise samples
        {'package': 'moe.nb4a', 'app': 'NekoBox', 'title': 'proxy', 'text': '代理： 0 B/s↑ 802 B/s↓', 'ongoing': True, 'timestamp_ms': now_ms},
        {'package': 'com.oplus.battery', 'app': '电池', 'title': '正在进行智能充电保护', 'text': '系统会学习充电习惯', 'ongoing': False, 'timestamp_ms': now_ms},
        {'package': 'com.github.kr328.clash', 'app': 'Clash', 'title': 'Clash for Android', 'text': '规则模式 运行中', 'ongoing': True, 'timestamp_ms': now_ms},
        # Critical IM/SMS messages containing adversarial keywords
        {'package': 'com.tencent.mm', 'app': '微信', 'title': '信工俱乐部', 'text': '实验室路由器VPN已连接不上，改用内网交答辩报告', 'ongoing': False, 'timestamp_ms': now_ms},
        {'package': 'com.tencent.mobileqq', 'app': 'QQ', 'title': '班群', 'text': '大家注意今日流量超标提醒，明天考勤照常', 'ongoing': False, 'timestamp_ms': now_ms},
        {'package': 'com.android.mms', 'app': '信息', 'title': '教务处', 'text': '【验证码】882910，您正在登录选课系统', 'ongoing': False, 'timestamp_ms': now_ms},
    ])
    assert res['filtered'] == 3
    assert res['added'] == 3
    titles = {it['title'] for it in store.state['notification_inbox']}
    assert titles == {'信工俱乐部', '班群', '教务处'}
    blocked = store.state['notification_filtered_stats']['recent_blocked']
    assert any('builtin-vpn-proxy' in b for b in blocked)


def test_probe_6_ws_encrypted_notification_batch_and_ack_roundtrip(tmp_path: Path):
    """Real encrypted /ws/client roundtrip: Android pushes notification_batch -> server ingests & replies notification_ack."""
    old_tok = os.environ.get('AGENT_TOKEN')
    os.environ['AGENT_TOKEN'] = 'notif-ws-test-token'
    try:
        app = create_app(data_dir=tmp_path / 'ws_data', scheduler=False)
        brain = app.state.brain
        with TestClient(app) as client:
            pub_b64 = client.get('/api/transport').json()['public_key']
            pub_key = serialization.load_der_public_key(unb64(pub_b64))
            sym_key = os.urandom(32)
            enc_key = b64(pub_key.encrypt(sym_key, padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None)))
            hello_frame = CryptoBox.seal(sym_key, {'token': 'notif-ws-test-token', 'source': 'phone', 'device_id': 'qa-phone', 'timestamp': time.time()})
            hello_env = {'key': enc_key, **hello_frame}
            with client.websocket_connect('/ws/client') as ws:
                ws.send_json(hello_env)
                conn_evt = CryptoBox.frame(sym_key, ws.receive_json())
                assert conn_evt['type'] == 'connected'
                assert isinstance(conn_evt.get('notification_filters'), list)
                assert len(conn_evt['notification_filters']) >= 3

                batch_evt = {
                    'type': 'notification_batch',
                    'source': 'phone',
                    'max_seq': 42,
                    'items': [
                        {
                            'seq': 42,
                            'package': 'com.tencent.mm',
                            'app': '微信',
                            'title': '信工俱乐部',
                            'text': '实时推送探针 WS-ACK-42',
                            'timestamp_ms': int(time.time() * 1000),
                        }
                    ],
                    'metrics': {'captured_total': 42, 'dropped_noise_total': 999},
                }
                ws.send_json(CryptoBox.seal(sym_key, batch_evt))
                ack_evt = CryptoBox.frame(sym_key, ws.receive_json())
                assert ack_evt['type'] == 'notification_ack'
                assert ack_evt['ack_seq'] == 42
                assert ack_evt['added'] == 1

                # Verify AI adding a custom filter pushes live `notification_filters_sync` over WS!
                import asyncio
                res_af = asyncio.run(
                    brain._tool_phone_workspace({
                        'op': 'notifications',
                        'action': 'add_filter',
                        'filter_app': '新加速器',
                        'filter_package': 'com.example.newbooster',
                        'reason': '高频延迟刷屏',
                    })
                )
                assert res_af['ok'] is True
                assert res_af['synced_to_phone'] is True
                sync_evt = CryptoBox.frame(sym_key, ws.receive_json())
                assert sync_evt['type'] == 'notification_filters_sync'
                assert any(r.get('package') == 'com.example.newbooster' for r in sync_evt.get('filters') or [])

            q = brain.notification_hub.query_inbox(app_query='信工俱乐部', mark_seen=False)
            assert q['count'] == 1
            assert 'WS-ACK-42' in q['notifications'][0]['latest_text']
            m = brain.notification_hub.get_pipeline_metrics()
            assert m['last_ack_seq'] == 42
            assert m['phone_metrics']['dropped_noise_total'] == 999
    finally:
        if old_tok is None:
            os.environ.pop('AGENT_TOKEN', None)
        else:
            os.environ['AGENT_TOKEN'] = old_tok


def test_probe_8_bg_and_subtask_wakeup_relayed_after_busy_turn(tmp_path: Path):
    """When a bg_task or subtask finishes while the parent turn is busy (DSH or native),
    the parent turn's finally block must automatically relay-wake the main conversation."""
    import asyncio
    app = create_app(data_dir=tmp_path / 'bg_relay_test', scheduler=False)
    store = app.state.store
    brain = app.state.brain
    store.update_config({'small_brain': {'api_key': 'test-key', 'model': 'deepseek-v4-1-flash-1017'}, 'default_model': 'deepseek-v4-1-flash-1017'})

    seen_prompts: list[str] = []

    async def fake_complete(messages, tools=None, big=False):
        last_txt = str((messages[-1] if messages else {}).get('content') or '')
        seen_prompts.append(last_txt)
        if len(seen_prompts) == 1:
            # While turn 1 is still busy, simulate a background task finishing and queueing an urgent interrupt
            brain.clock_wheel.enqueue_urgent_interrupt(
                'companion', 'phone',
                '⚙️ [后台任务 `bg-99` 已结束 (exit=0)]\n尾部输出：BUILD_OK_RELAY_TOKEN',
                item_id='bg-99', kind='bg_task',
            )
            return {'role': 'assistant', 'content': '好的，后台任务已启动喵。'}
        return {'role': 'assistant', 'content': '收到，后台任务 bg-99 已跑通（BUILD_OK_RELAY_TOKEN）！'}

    brain.complete = fake_complete

    async def _run():
        await brain.chat('帮我跑个后台任务', bot_id='companion', source='phone')
        for _ in range(30):
            if len(seen_prompts) >= 2:
                break
            await asyncio.sleep(0.1)

    asyncio.run(_run())
    assert len(seen_prompts) >= 2, f'Expected auto wakeup relay turn, got prompts={seen_prompts}'
    assert 'BUILD_OK_RELAY_TOKEN' in seen_prompts[1]


def test_probe_9_storage_maintenance_prunes_old_blackboard_and_dsh_attachments(tmp_path: Path):
    """Storage maintenance prunes >14d closed blackboard posts and >14d DSH sidecar attachments while keeping active items."""
    data_dir = tmp_path / 'storage_gc'
    store = Store(data_dir)
    now = time.time()
    old_ts = now - 20 * 86400.0
    store.state['blackboard_posts'] = (
        [{'id': f'open-{i}', 'status': 'open', 'updated_at': old_ts} for i in range(3)]
        + [{'id': f'old-done-{i}', 'status': 'completed', 'updated_at': old_ts} for i in range(95)]
        + [{'id': f'recent-done-{i}', 'status': 'completed', 'updated_at': now - 3600} for i in range(5)]
    )
    att_dir = data_dir / 'dsh_sessions' / 'attachments'
    att_dir.mkdir(parents=True, exist_ok=True)
    old_f = att_dir / 'old_img.png'
    new_f = att_dir / 'new_img.png'
    old_f.write_bytes(b'old')
    new_f.write_bytes(b'new')
    os.utime(old_f, (old_ts, old_ts))

    store._scrub_state_bloat()
    bb_ids = {p['id'] for p in store.state['blackboard_posts']}
    assert all(f'open-{i}' in bb_ids for i in range(3))
    assert all(f'recent-done-{i}' in bb_ids for i in range(5))
    assert not any(pid.startswith('old-done-') for pid in bb_ids)
    assert not old_f.exists()
    assert new_f.exists()
