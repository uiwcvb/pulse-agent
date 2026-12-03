"""Regression tests for Dec 2026 Bug-Box fixes:
- 2026-12-03 08:36: schedule missing op silent list fallback, 12-char id prefix match, cancel->routine fallback, CN weekdays, compact list_routines
- BUG-2026-12-01-01: MultiApp (user 999) clone detection on phone launch
- BUG-2026-12-01-02: System intentresolver & empty-tree zero-diff click guardrails
- BUG-2026-11-30-04: Self-drawn empty-tree A<->B blind tap loop circuit breaker
- BUG-2026-11-30-05: admin(op="config") multi-brain endpoint drift warning & sync_brains
"""
from __future__ import annotations

import asyncio
import json
import sys
from pathlib import Path

import pytest

SERVER_DIR = Path(__file__).resolve().parents[1]
if str(SERVER_DIR) not in sys.path:
    sys.path.insert(0, str(SERVER_DIR))

from core.onboarding_service import handle_system_config_tool
from core.phone_vision_helpers import finalize_phone_vision_and_diff
from core.scheduler_engine import SchedulerEngine
from core.vfs_router import PhoneNodeSessionState
from main import create_app


def _make_brain(tmp_path: Path):
    app = create_app(tmp_path, scheduler=False)
    return app.state.brain


def test_normalize_weekdays_and_infer_schedule_op():
    assert SchedulerEngine.normalize_weekdays('一,二,三,四') == '1,2,3,4'
    assert SchedulerEngine.normalize_weekdays('周一至周五') == '1,2,3,4,5'
    assert SchedulerEngine.normalize_weekdays('工作日') == '1,2,3,4,5'
    assert SchedulerEngine.normalize_weekdays('周末') == '6,7'
    assert SchedulerEngine.normalize_weekdays('1,2,3,4,5,6,0') == '1,2,3,4,5,6,7'
    assert SchedulerEngine.normalize_weekdays('每天') == ''

    assert SchedulerEngine.infer_schedule_op({'add_routine': 'true', 'daily_time': '15:40', 'text': '课前提醒'}) == 'add_routine'
    assert SchedulerEngine.infer_schedule_op({'task_id': '669cad1fc132', 'daily_time': '07:45,09:35', 'weekdays': '1,2,3,4,5'}) == 'update_routine'
    assert SchedulerEngine.infer_schedule_op({'daily_time': '08:00', 'text': '早报'}) == 'add_routine'
    assert SchedulerEngine.infer_schedule_op({'delay_minutes': 15, 'text': '喝水'}) == 'schedule'
    assert SchedulerEngine.infer_schedule_op({}) == 'list'


@pytest.mark.asyncio
async def test_schedule_missing_op_prefix_update_cancel_and_compact_list(tmp_path: Path):
    brain = _make_brain(tmp_path)

    # 1. Missing `op` with add_routine="true" and Chinese weekdays must actually create the routine
    r_add = await brain._tool_schedule({
        'add_routine': 'true',
        'daily_time': '07:45,09:35',
        'weekdays': '一,二,三,四',
        'text': '课前 15 分钟弱提醒',
    })
    assert r_add.get('ok') is True
    assert r_add.get('scheduled') is True
    routine = r_add['routine']
    full_id = routine['id']
    assert len(full_id) == 16
    assert routine['weekdays'] == '1,2,3,4'

    # 2. Missing `op` with 12-char prefix task_id + daily_time/weekdays must infer update_routine and persist
    r_upd = await brain._tool_schedule({
        'task_id': full_id[:12],
        'daily_time': '07:45,09:35,13:45,15:35,18:15',
        'weekdays': '周一至周五',
        'enabled': True,
    })
    assert r_upd.get('ok') is True
    assert r_upd.get('updated') is True
    assert r_upd['routine']['id'] == full_id
    assert r_upd['routine']['daily_time'] == '07:45,09:35,13:45,15:35,18:15'
    assert r_upd['routine']['weekdays'] == '1,2,3,4,5'

    # 3. list_routines returns compact payload even when 25 done timers & long goals exist
    brain.store.state['timers'] = [
        {'id': f'timer-{i:04d}', 'goal': '历史提醒 ' * 40, 'due_at': 1700000000 + i, 'done': True}
        for i in range(25)
    ]
    r_list = await brain._tool_schedule({'op': 'list_routines'})
    assert r_list.get('ok') is True
    assert r_list.get('count') == 1
    assert r_list['routines'][0]['id'] == full_id
    assert '07:45,09:35,13:45,15:35,18:15' in r_list['routines'][0]['schedule_mode']
    assert len(json.dumps(r_list, ensure_ascii=False)) < 4000

    # 4. schedule(op="cancel", task_id=<12-char prefix>) falls back cleanly to deleting the routine
    r_can = await brain._tool_schedule({'op': 'cancel', 'task_id': full_id[:12]})
    assert r_can.get('ok') is True
    assert r_can.get('removed') is True
    assert r_can.get('cancelled_via') == 'routine_or_timer_fallback'
    assert brain.store.state['routines'] == []


@pytest.mark.asyncio
async def test_phone_resolver_empty_noop_and_blind_ping_pong_guardrails(tmp_path: Path):
    node_st = PhoneNodeSessionState(source='phone', last_size=(1080, 2400))

    async def _dummy_rpc(op, args):
        return {'ok': True}

    def _dummy_shot(raw, **kwargs):
        return '/shot.jpg'

    # 1. System intentresolver popup -> resolver_blocked=True & clicked_effective=False (BUG-2026-12-01-02)
    res_resolver = await finalize_phone_vision_and_diff(
        res={'ok': True, 'clicked': True, 'frame_diff_pct': 0.0, 'ui_changed': False},
        node_st=node_st,
        orig_requested_op='tap',
        op='tap',
        args={'include_image': False},
        pkg='com.android.intentresolver',
        node_count=0,
        cur_hash_now='',
        eff_disp_id=252,
        tapped_xy=(540, 1200),
        before_tree_hash='',
        before_pkg_state='com.android.intentresolver',
        before_nodes_state=0,
        scroll_dir='',
        workspace_root=tmp_path,
        raw_phone_rpc_fn=_dummy_rpc,
        prepare_chat_screenshot_fn=_dummy_shot,
    )
    assert res_resolver.get('resolver_blocked') is True
    assert res_resolver.get('clicked_effective') is False
    assert 'intentresolver' in str(res_resolver.get('warning') or '')

    # 2. Self-drawn empty-tree A<->B ping-pong on WeChat -> blind_loop_detected=True on 4th tap (BUG-2026-11-30-04)
    node_st2 = PhoneNodeSessionState(source='phone', last_size=(1080, 2400))
    pts = [(40, 50), (972, 2240), (42, 52), (970, 2238)]
    last_out = {}
    for pt in pts:
        last_out = await finalize_phone_vision_and_diff(
            res={'ok': True, 'clicked': True, 'frame_diff_pct': 68.0, 'visual_changed': True},
            node_st=node_st2,
            orig_requested_op='tap',
            op='tap',
            args={'include_image': False},
            pkg='com.tencent.mm',
            node_count=0,
            cur_hash_now='',
            eff_disp_id=252,
            tapped_xy=pt,
            before_tree_hash='',
            before_pkg_state='com.tencent.mm',
            before_nodes_state=0,
            scroll_dir='',
            workspace_root=tmp_path,
            raw_phone_rpc_fn=_dummy_rpc,
            prepare_chat_screenshot_fn=_dummy_shot,
        )
    assert last_out.get('blind_loop_detected') is True
    assert last_out.get('clicked_effective') is False
    assert 'A↔B' in str(last_out.get('warning') or '')


@pytest.mark.asyncio
async def test_phone_multiapp_user999_detection_on_launch(tmp_path: Path):
    brain = _make_brain(tmp_path)

    async def _fake_rpc(op: str, payload: dict, timeout: float = 15.0):
        if op == 'launch':
            return {
                'ok': True,
                'displayId': 252,
                'package': 'com.tencent.mobileqq',
                'node_count': 12,
                'ui_tree': 'pkg=com.tencent.mobileqq count=12 treeHash=abc123',
            }
        if op == 'shell' and 'pm list packages --user 999' in str(payload.get('command') or ''):
            return {'ok': True, 'output': 'package:com.tencent.mobileqq\npackage:com.tencent.mm\n'}
        return {'ok': True}

    brain._raw_phone_rpc = _fake_rpc
    res = await brain._tool_phone_workspace({'op': 'launch', 'target': 'com.tencent.mobileqq', 'include_image': False})
    assert res.get('ok') is True
    assert res.get('multi_app_detected') is True
    assert res.get('multi_app_user') == 999
    assert 'user 999' in str(res.get('multi_app_warning') or '')


@pytest.mark.asyncio
async def test_admin_config_multi_brain_endpoint_drift_warning_and_sync(tmp_path: Path):
    brain = _make_brain(tmp_path)
    brain.store.update_config({
        'api_base_url': 'https://api.old-primary.test/v1',
        'small_brain': {'base_url': 'https://api.old-primary.test/v1', 'model': 'old-small'},
        'big_brain': {'base_url': 'https://api.old-primary.test/v1', 'model': 'old-big'},
    })

    # 1. Updating only small_brain leaves primary & big_brain on old channel -> surfaces override_warning & effective_endpoints
    r1 = await handle_system_config_tool(brain, {
        'action': 'update',
        'small_brain': {'base_url': 'https://api.mistral.ai/v1', 'model': 'zai-glm-5-3-flash'},
    })
    assert r1.get('ok') is True
    assert 'override_warning' in r1
    assert 'small_brain' in r1['override_warning']
    assert r1['effective_endpoints']['primary']['api_base_url'] == 'https://api.old-primary.test/v1'
    assert r1['effective_endpoints']['small_brain']['base_url'] == 'https://api.mistral.ai/v1'
    assert r1['effective_endpoints']['big_brain']['base_url'] == 'https://api.old-primary.test/v1'

    # 2. Switching primary api_base_url with sync_brains=True aligns all three endpoints cleanly with no warning
    r2 = await handle_system_config_tool(brain, {
        'action': 'set',
        'api_base_url': 'https://api.example-switch.test/v1',
        'sync_brains': True,
    })
    assert r2.get('ok') is True
    assert 'override_warning' not in r2
    assert r2['effective_endpoints']['primary']['api_base_url'] == 'https://api.example-switch.test/v1'
    assert r2['effective_endpoints']['small_brain']['base_url'] == 'https://api.example-switch.test/v1'
    assert r2['effective_endpoints']['big_brain']['base_url'] == 'https://api.example-switch.test/v1'
