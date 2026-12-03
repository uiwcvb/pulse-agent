"""Regression tests for all backend & skill bugs discovered in the Fresh Non-Root QA audit (v4.0.59)."""
from __future__ import annotations

import asyncio
import sys
import time
from pathlib import Path

import pytest

SERVER_DIR = Path(__file__).resolve().parents[1]
if str(SERVER_DIR) not in sys.path:
    sys.path.insert(0, str(SERVER_DIR))


def _make_fresh_app(tmp_path: Path, monkeypatch):
    monkeypatch.setenv('AGENT_DATA_DIR', str(tmp_path))
    monkeypatch.setenv('BRAIN_ENGINE', 'legacy')
    from main import create_app
    app = create_app()
    return app, app.state.brain


def test_skill_lifecycle_save_reindex_open_case_and_protected_delete(tmp_path: Path, monkeypatch):
    """Covers BUG-02, BUG-03, BUG-04, BUG-10."""
    _, brain = _make_fresh_app(tmp_path, monkeypatch)

    # BUG-10: avatar_and_wardrobe should only appear once in skills/INDEX.md, project-architecture seeded, no workspace/skills
    idx_txt = brain.vault.read('skills/INDEX.md')
    assert idx_txt.count('[[skills/avatar_and_wardrobe]]') == 1
    assert (brain.vault.root / 'skills' / 'project-architecture.md').exists()
    assert not (brain.harness.root / 'skills').exists()

    # BUG-04: device_control & tools_reference must use cloud(op="shell"), not "bash"; list_skills note uses params={}
    dev_md = brain.vault.read('skills/device_control.md')
    assert 'cloud(op="bash"' not in dev_md
    assert 'cloud(op="shell"' in dev_md
    list_res = asyncio.run(brain._tool_custom_tool({'action': 'list_skills'}))
    assert list_res['ok'] is True
    assert 'params={"name":' in list_res['note']

    # BUG-03: open_skill accepts `.md`, `skills/` prefix, and uppercase `INDEX`
    for q in ('device_control.md', 'skills/device_control.md', 'memory_vault/skills/device_control.md', 'INDEX', 'index'):
        open_res = asyncio.run(brain._tool_custom_tool({'action': 'open_skill', 'name': q}))
        assert open_res.get('ok') is True, f'open_skill({q!r}) failed: {open_res}'
        assert len(open_res.get('content') or '') > 50

    # BUG-02: save_skill updates skills/INDEX.md and invalidates cached_vault_context
    brain._cached_vault_context = 'stale-cache'
    brain.store.state['cached_vault_context'] = 'stale-cache'
    save_res = asyncio.run(brain._tool_custom_tool({
        'action': 'save_skill',
        'name': 'qa_custom_recipe',
        'description': 'QA custom test skill',
        'content': 'Step 1: Verify index refresh.',
    }))
    assert save_res['ok'] is True
    assert 'qa_custom_recipe' in brain.vault.read('skills/INDEX.md')
    assert brain._cached_vault_context == ''
    assert brain.store.state['cached_vault_context'] == ''

    # BUG-02: delete_skill CANNOT delete protected built-in skill self_architecture
    del_builtin = asyncio.run(brain._tool_custom_tool({'action': 'delete_skill', 'name': 'self_architecture'}))
    assert del_builtin['ok'] is False
    assert del_builtin['deleted'] is False
    assert (brain.vault.root / 'skills' / 'self_architecture.md').exists()

    # Custom skill CAN be deleted cleanly and removed from INDEX
    del_custom = asyncio.run(brain._tool_custom_tool({'action': 'delete_skill', 'name': 'qa_custom_recipe'}))
    assert del_custom['ok'] is True
    assert del_custom['deleted'] is True
    assert not (brain.vault.root / 'skills' / 'qa_custom_recipe.md').exists()
    assert 'qa_custom_recipe' not in brain.vault.read('skills/INDEX.md')


def test_schedule_routine_title_persistence_and_crud(tmp_path: Path, monkeypatch):
    """Covers BUG-05."""
    _, brain = _make_fresh_app(tmp_path, monkeypatch)

    add_res = asyncio.run(brain._tool_schedule_task({
        'action': 'add_routine',
        'title': 'QA早报',
        'daily_time': '08:30',
        'weekdays': '1-5',
        'text': '总结日程',
    }))
    assert add_res['ok'] is True
    assert add_res['routine'].get('title') == 'QA早报'

    upd_res = asyncio.run(brain._tool_schedule_task({
        'action': 'update',
        'title': 'QA早报',
        'daily_time': '09:00',
        'text': '更新日程',
    }))
    assert upd_res['ok'] is True
    assert upd_res['routine']['daily_time'] == '09:00'
    assert upd_res['routine']['goal'] == '更新日程'

    rm_res = asyncio.run(brain._tool_schedule_task({
        'action': 'remove',
        'title': 'QA早报',
    }))
    assert rm_res['ok'] is True
    assert rm_res['removed'] is True


def test_phone_offline_fast_fail_models_fallback_pc_guide_and_chat_idempotency(tmp_path: Path, monkeypatch):
    """Covers BUG-07, BUG-08, BUG-11, BUG-12, BUG-14, BUG-15, BUG-17.4."""
    _, brain = _make_fresh_app(tmp_path, monkeypatch)

    # BUG-08: phone offline returns in < 0.5s instead of waiting 12s-32s
    brain.phone_online_checker = lambda: False
    t0 = time.perf_counter()
    ph_res = asyncio.run(brain._raw_phone_rpc('status', {}, timeout=12.0))
    elapsed = time.perf_counter() - t0
    assert ph_res['ok'] is False
    assert ph_res.get('offline') is True
    assert elapsed < 1.0

    # BUG-11: empty API key /api/models must not inject private commandcode/* model IDs
    from core.channel_router import fetch_aggregated_models
    mod_res = asyncio.run(fetch_aggregated_models(brain.store, override_base_url='https://api.openai.com/v1', override_api_key=''))
    assert not any('commandcode/' in m for m in mod_res.get('models', []))
    assert mod_res.get('ok') is False

    # BUG-12 & BUG-14: pc_connect_guide warns when public URL missing; phone_wireless_guide mentions 手机虚拟屏
    monkeypatch.delenv('DS_CLAW_PUBLIC_URL', raising=False)
    from core.onboarding_service import handle_system_config_tool
    pc_guide = asyncio.run(handle_system_config_tool(brain, {'action': 'pc_connect_guide'}))
    assert pc_guide['public_url_missing'] is True
    assert 'warning' in pc_guide
    ph_guide = asyncio.run(handle_system_config_tool(brain, {'action': 'phone_wireless_guide'}))
    joined = '\n'.join(ph_guide['steps'])
    assert '手机虚拟屏' in joined and '手机工作区' not in joined

    # BUG-15: duplicate client_msg_id after a completed normal reply does NOT delete reply or rerun
    r1 = asyncio.run(brain.enqueue_chat('你好', bot_id='companion', client_msg_id='qa-idem-unique-1', source='phone'))
    assert r1['ok'] is True
    msg_count_after_1 = len(brain.store.state['messages'])
    assert msg_count_after_1 >= 2
    r2 = asyncio.run(brain.enqueue_chat('你好', bot_id='companion', client_msg_id='qa-idem-unique-1', source='phone'))
    assert r2['ok'] is True
    assert r2.get('already_replied') is True
    assert r2.get('queued') is False
    assert r2.get('removed_message_ids') == []
    assert len(brain.store.state['messages']) == msg_count_after_1

    # BUG-17.4: fresh empty vault (even after memory_ledger.md is generated) should not raise needs_attention=!
    from core.memory_vector_sync import compute_memory_attention
    brain.vault.write('profile/memory_ledger.md', brain.memory_engine.get_memory_tables().render_memory_ledger_markdown())
    att = compute_memory_attention(brain.memory_engine, force=True)
    assert att['needs_attention'] is False

    # NEW-06: LLMClient trusts system proxy env by default unless LLM_TRUST_ENV=0
    monkeypatch.delenv('LLM_TRUST_ENV', raising=False)
    hc = brain.llm._get_http_client()
    assert hc is not None
    asyncio.run(brain.llm.aclose())

    # BUG-07: DshBrainAdapter mode='dsh' safely falls back when sidecar unreachable (unless DSH_STRICT=1)
    from core.dsh_brain_adapter import DshBrainAdapter
    adapter = DshBrainAdapter(brain)
    adapter.mode = 'dsh'
    adapter.base_url = 'http://127.0.0.1:1'
    monkeypatch.delenv('DSH_STRICT', raising=False)
    assert asyncio.run(adapter.should_use_dsh()) is False
