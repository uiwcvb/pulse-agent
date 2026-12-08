"""Regression tests for Dec 04–07 Bug Box items:
- BUG-2026-12-07-02: blackboard post with params={'due_iso': ...} or due_at schedules properly.
- BUG-2026-12-07-03: scheduler health detects stalled daily_time catchup & routine engine flags error/stalled alerts.
- BUG-2026-12-07-01: non-vision main models receive _vision_hint (remind only, never auto-spawn subtask, never crash).
- BUG-2026-12-04-01: cloud desktop drag uses smooth multi-step trajectory with duration_ms.
- BUG-2026-12-04-02 & BUG-2026-12-07-04: honest typed/swipe verification (never lie typed=True when frame/tree unchanged).
- BUG-2026-12-05-01: phone RPC distinguishes offline_fast_fail vs rpc_timeout_reconnecting.
"""
from __future__ import annotations

import asyncio
import datetime as dt
import sys
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

SERVER_DIR = Path(__file__).resolve().parents[1]
if str(SERVER_DIR) not in sys.path:
    sys.path.insert(0, str(SERVER_DIR))

from core.blackboard_scheduler_helpers import parse_due_timestamp
from core.phone_controller import PhoneControllerMixin
from core.phone_vision_helpers import finalize_phone_vision_and_diff
from core.scheduler_engine import SchedulerEngine
from core.vision_engine import build_non_vision_image_hint, is_model_vision_capable
from computer_models import InputAction
from vault_manager import TZ


def test_bug_12_07_02_blackboard_parse_due_iso_and_scheduled_due_iso():
    now = time.time()
    future_iso = (dt.datetime.fromtimestamp(now + 7200, TZ)).isoformat(timespec='seconds')
    due_ts, meta = parse_due_timestamp({'due_iso': future_iso}, now)
    assert due_ts > now + 7100
    assert meta.get('kind') == 'alarm'

    due_ts2, meta2 = parse_due_timestamp({'scheduled_due_iso': future_iso}, now)
    assert due_ts2 > now + 7100
    assert meta2.get('kind') == 'alarm'

    due_ts3, meta3 = parse_due_timestamp({'due_at': now + 3600}, now)
    assert due_ts3 > now + 3500
    assert meta3.get('kind') == 'alarm'

    past_iso = (dt.datetime.fromtimestamp(now - 600, TZ)).isoformat(timespec='seconds')
    with pytest.raises(ValueError):
        parse_due_timestamp({'due_iso': past_iso}, now)


def test_bug_12_07_03_scheduler_health_and_view_detect_stalled_daily_routine():
    now = time.time()
    stalled_due = now - 2400  # 40 minutes overdue
    store = SimpleNamespace(
        state={
            'timers': [],
            'routines': [
                {
                    'id': 'rt-workstudy',
                    'bot_id': 'companion',
                    'enabled': True,
                    'daily_time': '18:10',
                    'weekdays': '1-5',
                    'next_run': stalled_due,
                    'goal': '工作日 18:10 勤工俭学班点提醒',
                    'consecutive_skips': 0,
                }
            ],
            'curiosity_next_run': now + 1800,
            'last_curiosity': now - 60,
        },
        config=SimpleNamespace(quiet_start_hour=0, quiet_end_hour=7, curiosity_interval_minutes=30),
        save=lambda: None,
    )
    wake = asyncio.Event()
    eng = SchedulerEngine(store, wake)
    health = eng.inspect_scheduler_health(now_t=now)
    assert health['healthy'] is False
    assert any(it['id'] == 'rt-workstudy' for it in health['stale_routines'])

    compact = eng.decorate_schedule_view(compact_routines_only=True)
    rt = compact['routines'][0]
    assert rt['schedule_state'] == 'stalled_catchup'
    assert rt['overdue_seconds'] >= 2300


def test_bug_12_07_01_non_vision_model_detection_and_hint():
    assert is_model_vision_capable('deepseek-chat') is False
    assert is_model_vision_capable('deepseek-reasoner') is False
    assert is_model_vision_capable('qwen-plus') is False
    assert is_model_vision_capable('mistral-large-latest') is True
    assert is_model_vision_capable('deepseek-v4-1-flash-1017') is True
    assert is_model_vision_capable('gemini-2.5-flash') is True
    assert is_model_vision_capable('qwen-vl-max') is True

    hint = build_non_vision_image_hint('deepseek-chat', 'phone-latest.jpg')
    assert 'deepseek-chat' in hint
    assert 'phone-latest.jpg' in hint
    assert 'subtask' in hint


def test_bug_12_04_01_input_action_supports_drag_duration_ms():
    act = InputAction(kind='drag', nx=180, ny=540, nx2=720, ny2=540, duration_ms=620, actor='user')
    assert act.kind == 'drag'
    assert act.duration_ms == 620
    assert act.nx2 == 720


def test_bug_12_04_02_and_07_04_honest_type_and_swipe_verification(tmp_path):
    class _NodeSt:
        session_id = 'test-sess'
        display_id = 5
        last_size = (1080, 2400)
        last_frame_hash = 'samehash'
        last_frame_bytes = b''
        last_pkg = ''
        last_tree_hash = ''
        last_node_count = 0
        recent_empty_taps: list = []

    async def _run():
        res_type = {
            'ok': True,
            'typed': True,
            'ui_tree': 'EditText "搜索"',
            'ui_changed': False,
            'frame_diff_pct': 0.0,
        }
        out_t = await finalize_phone_vision_and_diff(
            res=res_type,
            node_st=_NodeSt(),
            orig_requested_op='type',
            op='tap_and_type',
            args={'text': '海底捞', 'screenshot': 'none'},
            pkg='com.ss.android.ugc.aweme',
            node_count=10,
            cur_hash_now='h1',
            eff_disp_id=5,
            tapped_xy=(500, 200),
            before_tree_hash='h1',
            before_pkg_state='com.ss.android.ugc.aweme',
            before_nodes_state=10,
            scroll_dir='',
            workspace_root=tmp_path,
            raw_phone_rpc_fn=lambda *a, **kw: asyncio.sleep(0, result={}),
            prepare_chat_screenshot_fn=lambda *a, **kw: '',
        )
        assert out_t['typed'] is False
        assert out_t['typed_verified'] is False
        assert 'warning' in out_t

        res_swipe = {
            'ok': True,
            'swiped': True,
            'ui_tree': 'RecyclerView',
            'ui_changed': False,
            'frame_diff_pct': 0.0,
        }
        out_s = await finalize_phone_vision_and_diff(
            res=res_swipe,
            node_st=_NodeSt(),
            orig_requested_op='swipe',
            op='swipe',
            args={'direction': 'down', 'screenshot': 'none'},
            pkg='com.twitter.android',
            node_count=12,
            cur_hash_now='h2',
            eff_disp_id=5,
            tapped_xy=None,
            before_tree_hash='h2',
            before_pkg_state='com.twitter.android',
            before_nodes_state=12,
            scroll_dir='down',
            workspace_root=tmp_path,
            raw_phone_rpc_fn=lambda *a, **kw: asyncio.sleep(0, result={}),
            prepare_chat_screenshot_fn=lambda *a, **kw: '',
        )
        assert out_s['swiped_effective'] is False
        assert 'warning' in out_s

    asyncio.run(_run())


def test_bug_12_05_01_phone_rpc_distinguishes_offline_vs_timeout():
    class _DummyPhone(PhoneControllerMixin):
        def __init__(self, online: bool):
            self.phone_pending = {}
            self.phone_online_checker = lambda: online
            self.bot_context = SimpleNamespace(get=lambda: 'companion')
            self.source_context = SimpleNamespace(get=lambda: 'phone')

        async def publish(self, event: dict):
            return None

    async def _run():
        off = await _DummyPhone(False)._raw_phone_rpc('status', {}, timeout=0.2)
        assert off['ok'] is False
        assert off['failure_kind'] == 'offline_fast_fail'
        assert off['elapsed_ms'] == 0

        tout = await _DummyPhone(True)._raw_phone_rpc('status', {}, timeout=0.05)
        assert tout['ok'] is False
        assert tout['failure_kind'] == 'rpc_timeout_reconnecting'
        assert tout['timed_out'] is True
        assert tout['elapsed_ms'] >= 40

    asyncio.run(_run())


def test_bug_12_08_03_dsh_phone_screenshot_return_no_attribute_error(tmp_path: Path):
    """BUG-2026-12-08-03: real Brain + DshBrainAdapter returning a phone screenshot must never raise `'Brain' object has no attribute '_bot'`."""
    from main import create_app

    app = create_app(data_dir=tmp_path / 'dsh_bot_fix', scheduler=False)
    brain = app.state.brain

    async def _fake_phone(args):
        return {
            'ok': True,
            'op': args.get('op', 'screenshot'),
            'saved_screenshot': 'uploads/fake.jpg',
            '_multimodal_b64': 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
            '_multimodal_mime': 'image/png',
        }

    brain._tool_phone = _fake_phone
    brain._tool_phone_workspace = _fake_phone

    async def _run():
        # 1) Vision-capable model (e.g. deepseek-v4-1-flash-1017) attaches image cleanly
        brain.store.update_config({'default_model': 'deepseek-v4-1-flash-1017'})
        brain.dsh_adapter._get_or_init_turn_acc('turn-vis-1')
        res_vis = await brain.dsh_adapter.execute_tool_from_sidecar(
            name='phone', args={'op': 'screenshot'}, bot_id='companion', source='phone', turn_id='turn-vis-1'
        )
        assert res_vis['ok'] is True, res_vis
        assert res_vis['result']['_image_attached'] is True
        assert res_vis.get('image_b64')

        # 2) Non-vision model (e.g. deepseek-chat) omits image and attaches neutral _vision_hint without raising
        brain.store.update_config({'default_model': 'deepseek-chat'})
        brain.dsh_adapter._get_or_init_turn_acc('turn-txt-1')
        res_txt = await brain.dsh_adapter.execute_tool_from_sidecar(
            name='phone', args={'op': 'tap', 'nx': 500, 'ny': 500}, bot_id='companion', source='phone', turn_id='turn-txt-1'
        )
        assert res_txt['ok'] is True, res_txt
        assert res_txt['result']['_image_attached'] is False
        assert res_txt['result']['vision_skipped_non_vision_model'] is True
        assert 'subtask' in res_txt['result']['_vision_hint']
        assert not res_txt.get('image_b64')

    asyncio.run(_run())
