"""Regression tests for v4.0.58 reliability fixes, CDP scroll, and rootless notification reply."""
from __future__ import annotations

import asyncio
import time
from pathlib import Path
from unittest.mock import patch

import pytest

from core.notification_hub import NotificationHub
from core.tool_schemas import TOOLS
from storage import Store
from vault_manager import Vault


def test_phone_tool_schema_includes_reply_notification_within_14_tools():
    assert len(TOOLS) == 14
    phone_tool = next(t for t in TOOLS if t['function']['name'] == 'phone')
    ops = phone_tool['function']['parameters']['properties']['op']['enum']
    assert 'reply_notification' in ops
    assert 'notifications' in ops


def test_notification_hub_preserves_sbn_key_and_can_reply(tmp_path: Path):
    store = Store(tmp_path)
    vault = Vault(tmp_path / 'vault')
    hub = NotificationHub(store, vault)
    hub.ingest_raw_notifications([
        {
            'sbn_key': '0|com.demo.chat|42|null|10001',
            'can_reply': True,
            'package': 'com.demo.chat',
            'app': 'DemoChat',
            'title': 'Alice',
            'text': 'Are you asleep?',
            'timestamp_ms': int(time.time() * 1000),
        }
    ])
    res = hub.query_inbox(app_query='Alice', limit=10)
    assert res['count'] == 1
    item = res['notifications'][0]
    assert item['sbn_key'] == '0|com.demo.chat|42|null|10001'
    assert item['can_reply'] is True


@pytest.mark.asyncio
async def test_phone_controller_reply_notification_dispatches_rpc(tmp_path: Path):
    from main import create_app

    app = create_app(tmp_path / 'data', scheduler=False)
    brain = app.state.brain
    sent: list[tuple[str, dict]] = []

    async def fake_rpc(op: str, params: dict, timeout: float = 12.0):
        sent.append((op, dict(params)))
        return {'ok': True, 'op': 'reply_notification', 'replied': True, 'sbn_key': params.get('sbn_key')}

    brain._raw_phone_rpc = fake_rpc  # type: ignore[method-assign]
    bad = await brain._tool_phone({'op': 'reply_notification', 'target': ''})
    assert bad['ok'] is False

    good = await brain._tool_phone({'op': 'reply_notification', 'target': '0|com.demo.chat|42', 'text': '已睡，明早回'})
    assert good['ok'] is True and good['replied'] is True
    assert sent and sent[0][0] == 'reply_notification'
    assert sent[0][1]['sbn_key'] == '0|com.demo.chat|42'


def test_cdp_scroll_dispatches_mouse_wheel():
    from cloud_os import agent_browser

    calls: list[list[tuple]] = []

    def fake_ws(ws_url, commands, timeout=3.0):
        calls.append(commands)
        return [{'id': 1, 'result': {}}]

    with patch.object(agent_browser, '_cdp_get_targets', return_value=[{'type': 'page', 'url': 'https://example.com', 'webSocketDebuggerUrl': 'ws://127.0.0.1:9222/page/1'}]), \
         patch.object(agent_browser, '_ws_cdp_call', side_effect=fake_ws):
        ok, err = agent_browser.cdp_scroll(640, 360, 0, -360)
    assert ok is True and err == ''
    assert calls and calls[0][0][0] == 'Input.dispatchMouseEvent'
    assert calls[0][0][1]['type'] == 'mouseWheel'
    assert calls[0][0][1]['deltaY'] == -360


@pytest.mark.asyncio
async def test_compaction_runs_experience_retain_async_and_skips_on_cancel(tmp_path: Path):
    from core import compaction_service
    from core.memory_engine import MemoryEngine

    store = Store(tmp_path / 'data')
    vault = Vault(tmp_path / 'vault')
    me = MemoryEngine(store, vault)
    now_t = time.time()
    msgs = []
    for i in range(10):
        msgs.append({
            'id': f'u-{i}', 'role': 'user', 'bot_id': 'companion', 'source': 'phone',
            'text': f'第 {i} 轮讨论话题 ' + ('内容片段 ' * 25), 'created': now_t - 600 + i * 20, 'created_at': now_t - 600 + i * 20,
        })
        msgs.append({
            'id': f'a-{i}', 'role': 'assistant', 'bot_id': 'companion', 'source': 'phone',
            'text': f'第 {i} 轮回复细节 ' + ('详细步骤 ' * 25), 'created': now_t - 595 + i * 20, 'created_at': now_t - 595 + i * 20,
        })
    store.state['messages'] = msgs

    retain_started = asyncio.Event()
    release_retain = asyncio.Event()
    retain_done = asyncio.Event()

    async def slow_retain(*args, **kwargs):
        retain_started.set()
        await release_retain.wait()
        retain_done.set()

    valid_summary = (
        '### 📋 核心进展与上下文摘要\n\n'
        '## Objective\n- Test non-blocking compaction\n\n'
        '## Requirements\n- Keep latency low\n\n'
        '## Completed Work\n- Prepared synthetic turns\n\n'
        '## Files & Resources\n- (none)\n\n'
        '## Pending & Next Steps\n- Verify async retain\n'
    )

    async def fast_stream(_msgs, _sys, _cb):
        return {'content': valid_summary}

    async def dummy_silent(_msgs):
        return {'content': '{"experiences": []}'}

    with patch.object(compaction_service, '_retain_experiences_precompact', side_effect=slow_retain):
        res = await compaction_service.execute_streaming_compaction(
            me, bot_id='companion', source='phone', force=True,
            llm_stream_fn=fast_stream, silent_complete_fn=dummy_silent,
        )
        assert res and res['compacted'] is True
        # Compaction MUST return before background experience extraction completes
        assert not retain_done.is_set()
        await asyncio.wait_for(retain_started.wait(), timeout=0.5)
        release_retain.set()
        await asyncio.wait_for(retain_done.wait(), timeout=1.0)

    # When cancel_check trips before commit, experience retain must NOT be scheduled
    retain_started.clear()
    with patch.object(compaction_service, '_retain_experiences_precompact', side_effect=slow_retain):
        cancelled = await compaction_service.execute_streaming_compaction(
            me, bot_id='companion', source='phone', force=True,
            llm_stream_fn=fast_stream, silent_complete_fn=dummy_silent,
            cancel_check=lambda: True,
        )
        assert cancelled and cancelled.get('cancelled') is True
        await asyncio.sleep(0.05)
        assert not retain_started.is_set()


def test_brain_tools_mixin_defers_compact_below_hard_limit_and_surfaces_status_above():
    src_path = Path(__file__).resolve().parents[1] / 'core' / 'brain_tools_mixin.py'
    code = src_path.read_text(encoding='utf-8')
    assert 'hard_sync_limit = max(c_thresh + 30_000, int(c_thresh * 1.30))' in code
    assert 'await self._auto_compact_if_needed(bot_id, source=src, silent=False)' in code
    assert 'defer_post_turn_compact = True' in code
    assert '_bg_post_turn_compact' in code


def test_llm_client_extracts_mistral_array_thinking_and_text():
    from core.llm_client import LLMClient

    r1, t1 = LLMClient._extract_delta_reasoning_and_text({
        'content': [{'type': 'thinking', 'thinking': [{'type': 'text', 'text': '一步步推导'}], 'closed': False}],
    })
    assert r1 == '一步步推导' and t1 == ''

    r2, t2 = LLMClient._extract_delta_reasoning_and_text({
        'content': [
            {'type': 'think', 'thinking': '收尾思考'},
            {'type': 'text', 'text': '最终答案'},
        ],
    })
    assert r2 == '收尾思考' and t2 == '最终答案'

    r3, t3 = LLMClient._extract_delta_reasoning_and_text({'content': '普通字符串'})
    assert r3 == '' and t3 == '普通字符串'
