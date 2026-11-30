"""Unit tests for Unified Memory v3: 8-minute incremental compiler, L0 in-place updates, L1 single truth & Verify-Before-Act."""
from __future__ import annotations

import asyncio
import json
import sqlite3
import time
from pathlib import Path

import pytest

from core.memory_consolidation_v3 import (
    build_unified_core_memory_block,
    verify_before_act_recall,
)
from core.memory_engine import MemoryEngine
from storage import Store
from vault_manager import Vault


def test_sleep_consolidate_v3_updates_l0_l1_without_double_writing_memories_v2(tmp_path: Path):
    store = Store(tmp_path)
    vault = Vault(tmp_path / 'memory_vault')
    me = MemoryEngine(store, vault)
    tables = me.get_memory_tables()

    # Seed a recent conversation containing both a daily supplement fact and an existing book platform account
    now_ts = time.time()
    store.state['last_sleep_consolidate'] = 0.0
    store.state['last_user'] = now_ts - 600.0
    store.state['messages'] = [
        {'id': 'm1', 'role': 'user', 'kind': 'chat', 'text': '我每天早餐后固定补充维他命 D3 胶囊，而且早开过 DemoBooks-42 国际书城账户了', 'created_at': now_ts - 620.0},
        {'id': 'm2', 'role': 'assistant', 'kind': 'chat', 'text': '记住了喵，维他命 D3 胶囊每天吃，DemoBooks-42 书城账户已开好。', 'created_at': now_ts - 610.0},
    ]
    store.save()

    async def _fake_silent_llm(_msgs):
        payload = {
            'core_block_updates': [
                {
                    'block_key': 'life_dossier',
                    'content': '- 日常营养与补剂：维他命 D3 胶囊 2000IU（每日早餐后长期补充）\n- 已有核心账户：DemoBooks-42 国际书城（已开好）；CloudLark（零散阅读卡）',
                },
                {
                    'block_key': 'recent_state',
                    'content': '- 2026-11-28：拍板短篇试读走 CloudLark 阅读卡、整套电子书走 DemoBooks-42',
                },
            ],
            'facts': [
                {
                    'entity': '用户日常习惯',
                    'attr': '长期补剂',
                    'value': '维他命 D3 胶囊 2000IU，用于每日早餐后常规营养补充',
                    'ttl_type': 'permanent',
                    'search_cues': '吃药 补剂 维他命 早餐',
                },
                {
                    'entity': '用户平台账户',
                    'attr': '电子书库',
                    'value': '已开立 DemoBooks-42 国际书城账户（编号 42），无需重新注册',
                    'ttl_type': 'permanent',
                    'search_cues': '电子书 书库 订阅 DemoBooks',
                },
            ],
            'relations': [
                {'src': '用户', 'relation': '已持有账户', 'dst': 'DemoBooks-42'},
            ],
            'episode': {
                'title': '确认电子书库订阅路线与日常补剂档案',
                'summary': '确认已持有 DemoBooks-42，零散试读改走 CloudLark；明确维他命 D3 为每日补剂。',
                'entities': ['用户', 'DemoBooks-42', '维他命 D3 胶囊'],
            },
        }
        return {'content': json.dumps(payload, ensure_ascii=False)}

    asyncio.run(me.sleep_time_consolidate(_fake_silent_llm))

    # 1. L0 core_blocks updated in-place & mirrored to profile/core_memory.md & included in static pinned block
    l0_block = build_unified_core_memory_block(me)
    assert '维他命 D3 胶囊' in l0_block
    assert 'DemoBooks-42 国际书城' in l0_block
    assert '维他命 D3 胶囊' in me.build_static_pinned_block()
    assert '维他命 D3 胶囊' in vault.read('profile/core_memory.md')

    # 2. L1 entity_facts, relations, episodes all populated cleanly (NO junk `特征_` keys!)
    facts = tables.query_facts(query='维他命', limit=5)
    assert any('维他命' in f['value'] and not f['attr'].startswith('特征_') for f in facts)
    rels = tables.query_relations(['用户'], limit=5)
    assert any(r['dst'] == 'DemoBooks-42' for r in rels)
    eps = tables.query_episodes('DemoBooks', limit=5)
    assert len(eps) >= 1

    # 3. Single source of truth: legacy memories_v2 was NOT double-written!
    conn = sqlite3.connect(me.long_term_memory.db_path)
    try:
        cnt = conn.execute('SELECT COUNT(*) FROM memories_v2').fetchone()[0]
    finally:
        conn.close()
    assert cnt == 0

    # 4. Verify-Before-Act preflight recall surfaces archived platform account before launching research
    vba = verify_before_act_recall(me, vault, '普通读者怎么新开境外电子书库订阅 DemoBooks 会员')
    assert 'DemoBooks-42' in vba


def test_bug03_rare_keyword_not_starved_by_common_terms_and_bug01_subtask_boot_reconcile(tmp_path: Path):
    from core.context_search import ContextSearchEngine
    from core.subtask_store import SubtaskStore

    # BUG-2026-11-28-03: 60 newer messages with common word '记录' must NOT starve an older message with rare exact word '秘典'
    cs = ContextSearchEngine(tmp_path / 'ctx.db')
    base_ts = time.time() - 3600.0
    cs.index_message({'id': 'old-rare', 'bot_id': 'companion', 'role': 'assistant', 'kind': 'chat', 'text': '这是独一无二的星港秘典设定存档', 'created_at': base_ts})
    for i in range(60):
        cs.index_message({'id': f'new-{i}', 'bot_id': 'companion', 'role': 'assistant', 'kind': 'chat', 'text': f'日常项目记录第 {i} 条', 'created_at': base_ts + 10 + i})

    res = cs.conversation_search(query='秘典 记录', bot_id='companion', limit=5)
    texts = [r.get('text', '') for r in res.get('results', [])]
    assert any('星港秘典' in t for t in texts), f'Rare exact keyword starved! got={texts}'

    # BUG-2026-11-28-01: mark_interrupted_on_boot must promote already-finished runs to completed, not false failed
    ss = SubtaskStore(tmp_path / 'ctx.db')
    ss.create_run(task_id='sub-done', title='记忆整理', parent_bot_id='companion', stage_total=8)
    ss.update_progress('sub-done', stage_idx=8, stage_total=8, progress_pct=100)
    ss.create_run(task_id='sub-half', title='中途重启', parent_bot_id='companion', stage_total=8)
    ss.update_progress('sub-half', stage_idx=3, stage_total=8, progress_pct=35)
    interrupted = ss.mark_interrupted_on_boot()
    assert interrupted == 1
    assert ss.get_run('sub-done')['status'] == 'completed'
    assert ss.get_run('sub-half')['status'] == 'failed'


@pytest.mark.asyncio
async def test_general_auto_recall_timeline_and_openbox_and_subtask_wakeup(tmp_path: Path):
    from core.context_search import ContextSearchEngine
    from core.unified_recall import unified_cross_compaction_recall
    from core.subtask_runner import _notify_parent_bot_only
    from vault_manager import Vault

    # 1. General auto-recall: unrelated recent turns must NOT drown explicit user topic; timeline + edited messages MUST recall
    vault = Vault(tmp_path / 'vault')
    vault.write('notes/starharbor.md', '# StarHarbor 书签\n最近讨论 StarHarbor 和同步配额。\n')
    vault.write('timeline/2026-11-27.md', '# 2026-11-27\n- 00:35 用户（编辑重发）：设定章节代号为星港图谱与云雀书匣\n- 00:36 助理：已牢记云雀书匣设定\n')
    cs = ContextSearchEngine(tmp_path / 'ctx2.db')
    now_t = time.time()
    cs.index_message({'id': 'm-edited', 'bot_id': 'companion', 'role': 'assistant', 'kind': 'chat', 'text': '已牢记云雀书匣设定与专属标签', 'created_at': now_t - 30})
    recent_noise = [
        {'role': 'user', 'content': '帮我查一下 StarHarbor 书签今天的同步配额'},
        {'role': 'assistant', 'content': 'StarHarbor 书签目前同步配额充足'},
    ]
    recalled = unified_cross_compaction_recall(
        query='云雀书匣进度怎么样了',
        recent_turns=recent_noise,
        vault=vault,
        context_search=cs,
        bot_id='companion',
        exclude_msg_ids={'m-current-only'},
        active_window_min_ts=now_t - 600,
        limit=5,
    )
    joined_recall = ' '.join(f"{it.get('title','')} {it.get('body','')}" for it in recalled)
    assert '云雀书匣' in joined_recall, f'General auto-recall missed edited/timeline topic! got={recalled}'

    # 2. BUG-2026-11-28-07: Openbox config MUST bind Close, Maximize, Iconify, and Client click focus
    ob_xml = (Path(__file__).resolve().parents[1] / 'computer-openbox.xml').read_text(encoding='utf-8')
    for ctx_name in ('Close', 'Maximize', 'Iconify', 'Client'):
        assert f'name="{ctx_name}"' in ob_xml, f'Missing Openbox mouse context: {ctx_name}'

    # 3. BUG-2026-11-28-04: _notify_parent_bot_only must reliably invoke brain.chat() with valid kwargs
    woken = []
    class _Cfg:
        providers = [{'api_key': 'sk-test'}]
        def effective_api_key(self, big=False): return 'sk-test'
        def effective_model(self, big=False): return 'gpt-test'
    class _FakeBrain:
        def __init__(self):
            self.store = type('St', (), {'config': _Cfg()})()
            self._lock = asyncio.Lock()
        def _get_bot_lock(self, bid, src): return self._lock
        async def publish(self, payload): pass
        async def chat(self, text, *, bot_id='companion', source='phone', mode='auto', pre_recorded_user_msg=None, _lock_already_held=False):
            woken.append((bot_id, source, mode, _lock_already_held, text))

    await _notify_parent_bot_only(
        _FakeBrain(),
        task_id='sub-demo1',
        title='云端书库对比调研',
        parent_bot_id='companion',
        parent_source='phone',
        status='completed',
        summary='DemoBooks 与 CloudLark 对比完成',
    )
    assert len(woken) == 1 and woken[0][0] == 'companion' and 'DemoBooks 与 CloudLark 对比完成' in woken[0][4]

    # 4. BUG-2026-11-29-01: timeline recall MUST NEVER echo the current user query or lines inside active_window_min_ts
    from vault_manager import now_iso
    today_s = now_iso()[:10]
    cur_hm = now_iso()[11:19]
    vault.write(
        f'timeline/{today_s}.md',
        f'# {today_s}\n- {today_s}T{cur_hm} 用户：今天下午的例会日程确认了吗\n- {today_s}T{cur_hm} 助理：已经帮你确认过了\n',
    )
    self_echo = unified_cross_compaction_recall(
        query='今天下午的例会日程确认了吗',
        recent_turns=[{'role': 'user', 'content': '今天下午的例会日程确认了吗'}],
        vault=vault,
        context_search=cs,
        bot_id='companion',
        active_window_min_ts=time.time() - 600.0,
        limit=5,
    )
    assert not any(it.get('source_type') == 'timeline_note' and '今天下午的例会日程确认了吗' in str(it.get('body', '')) for it in self_echo), (
        f'BUG-2026-11-29-01: timeline echoed current user turn! got={self_echo}'
    )
