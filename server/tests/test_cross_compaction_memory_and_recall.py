"""Tests for cross-compaction memory continuity & 4-source hybrid recall."""
from __future__ import annotations

import asyncio
from pathlib import Path
import sys

SERVER_DIR = Path(__file__).resolve().parents[1]
if str(SERVER_DIR) not in sys.path:
    sys.path.insert(0, str(SERVER_DIR))

from core.compaction_service import (
    _build_fallback_summary,
    _retain_experiences_precompact,
    build_compaction_replay_messages,
    OPENCODE_SUMMARY_TEMPLATE,
)
from core.context_search import ContextSearchEngine
from core.long_term_memory import LongTermMemoryEngine
from core.unified_recall import (
    expand_recall_query,
    format_unified_recall_block,
    unified_cross_compaction_recall,
)
from vault_manager import Vault


def test_compaction_replay_flattens_tool_calls_and_dual_track_template():
    assert 'User Facts, Preferences & Commitments' in OPENCODE_SUMMARY_TEMPLATE
    assert 'Key Resolved Conclusions' in OPENCODE_SUMMARY_TEMPLATE

    older = [
        {'role': 'user', 'text': '帮我查一下土耳其卡的续费方式'},
        {
            'role': 'assistant',
            'text': '查到了，公用 Mastercard 5335 已经绑进苹果小号。',
            'turn_steps': [
                {'role': 'assistant', 'content': '查笔记', 'tool_calls': [{'id': 'c1', 'type': 'function', 'function': {'name': 'read_file', 'arguments': '{"path":"notes/tr.md"}'}}]},
                {'role': 'tool', 'tool_call_id': 'c1', 'content': 'Mastercard 5335 bound to Apple ID'},
            ],
        },
    ]
    msgs = build_compaction_replay_messages(older, previous_ledger='### 📋 核心进展与上下文摘要\n- 旧目标：保留 5335 纪律')
    assert all(m.get('role') != 'tool' for m in msgs)
    assert all('tool_calls' not in m for m in msgs)
    joined = '\n'.join(str(m.get('content') or '') for m in msgs)
    assert '5335' in joined
    assert '[Tool Result]: Mastercard 5335' in joined


def test_fallback_summary_preserves_previous_ledger():
    older = [{'role': 'user', 'text': '最新一句闲聊'}]
    fb = _build_fallback_summary(older, previous_ledger='## Objective\n- 关键长期目标：Bybit Card 办理')
    assert 'Bybit Card' in fb
    assert '继承上一轮锚定工作簿' in fb


def test_precompact_inline_experiences_json_and_all_bot_fact_sharing(tmp_path: Path):
    vault = Vault(tmp_path / 'memory_vault')
    ltm = LongTermMemoryEngine(tmp_path / 'ltm.db', vault=vault)
    summary = (
        '### 📋 核心进展与上下文摘要\n## Objective\n- 办理土区卡\n'
        '<experiences_json>[{"topic":"tr-card-5335","kind":"fact","outcome":"success",'
        '"l0":"Google One 土区续费用公用 Mastercard 5335","l1":"已绑定苹果小号，12月1日提醒续费"}]</experiences_json>'
    )
    asyncio.run(
        _retain_experiences_precompact(
            ltm,
            summary_text=summary,
            raw_transcript='dummy',
            bot_id='companion',
            source='phone',
            ctx_id='ctx-1234',
            silent_complete_fn=None,
        )
    )
    # Must be recallable by ANOTHER bot (e.g. research) because kind=fact -> bot_id="all"
    hits = ltm.recall('Mastercard 5335 土区续费', bot_id='research', limit=3)
    assert hits and any('5335' in h['l0_summary'] for h in hits)


def test_unified_4_source_recall_and_short_anaphora_expansion(tmp_path: Path):
    vault = Vault(tmp_path / 'memory_vault')
    vault.write('notes/google-apple-tr-region-status.md', '# 土区订阅状态\n- 公用 Mastercard 5335 已绑定苹果小号\n- 12-01 强提醒续费\n')
    ltm = LongTermMemoryEngine(tmp_path / 'ltm.db', vault=vault)
    ltm.retain(
        l0_summary='Kliq 独享卡优先走接码平台路线',
        l1_overview='避坑清单已确认，明早 7-10 点执行 5sim 接码',
        topic='kliq-card',
        kind='experience',
        bot_id='companion',
    )
    cs = ContextSearchEngine(tmp_path / 'ctx.db')
    cs.index_message({
        'id': 'old-msg-1',
        'bot_id': 'companion',
        'role': 'user',
        'kind': 'chat',
        'text': '我之前把 fubuki.com.cn 的域名解析改完了，记得检查移动端字号',
        'created_at': 1700000000.0,
    })

    # 1. Short anaphoric query expands using recent turns and hits vault note!
    recent = [
        {'role': 'user', 'content': '帮我看看 Google One 土区那个 5335 卡'},
        {'role': 'assistant', 'content': '好的，余记着那张 5335 卡绑在苹果小号上。'},
    ]
    exp_q, ents = expand_recall_query('之前那个怎么说的？', recent)
    assert '5335' in exp_q and '5335' in ents

    items = unified_cross_compaction_recall(
        query='之前那个怎么说的？',
        recent_turns=recent,
        ltm=ltm,
        vault=vault,
        context_search=cs,
        bot_id='companion',
        exclude_msg_ids={'active-msg-9'},
        limit=5,
    )
    assert any(it['source_type'] == 'vault_note' and 'google-apple-tr-region-status.md' in it['title'] for it in items)

    # 2. Archived pre-compaction message recall works
    items2 = unified_cross_compaction_recall(
        query='fubuki.com.cn 移动端字号',
        ltm=ltm,
        vault=vault,
        context_search=cs,
        bot_id='companion',
        limit=5,
    )
    assert any(it['source_type'] == 'archived_msg' and 'fubuki.com.cn' in it['body'] for it in items2)
    block = format_unified_recall_block(items2)
    assert '<recalled_memory' in block and "memory(op='ctx'" in block
    assert '(id=msg:old-msg-1)' in block and "delete_vector" in block


def test_memory_delete_vector_tool_purges_all_sources_and_stops_recall(tmp_path: Path):
    from core.canonical_tool_handlers import CanonicalToolHandlersMixin
    from core.memory_tables import MemoryTablesStore
    from core.tool_schemas import TOOLS

    # 1. Verify schema exposes delete_vector + id/ids/keyword/scope cleanly
    mem_tool = next(t for t in TOOLS if t['function']['name'] == 'memory')
    props = mem_tool['function']['parameters']['properties']
    assert 'delete_vector' in props['op']['enum']
    assert {'id', 'ids', 'keyword', 'scope', 'hard'}.issubset(set(props.keys()))

    vault = Vault(tmp_path / 'memory_vault')
    vault.write('notes/junk_spam_card.md', '# 垃圾召回测试\n老是召回这条垃圾碎片 ZZZJUNK999\n')
    ltm = LongTermMemoryEngine(tmp_path / 'unified.db', vault=vault)
    tables = MemoryTablesStore(tmp_path / 'unified.db')
    cs = ContextSearchEngine(tmp_path / 'unified.db')

    f_res = tables.upsert_fact_reconciled(entity='垃圾实体A', attr='状态', value='ZZZJUNK999 干扰聊天碎片')
    ep_res = tables.add_episode(title='垃圾情景B', summary='ZZZJUNK999 一直被召回的情景垃圾')
    ltm_res = ltm.retain(
        l0_summary='ZZZJUNK999 垃圾长期经验',
        l1_overview='这段错误经验一直卡在向量召回里 ZZZJUNK999',
        topic='junk_spam_999',
        kind='experience',
        bot_id='companion',
    )
    junk_msg = {
        'id': 'junk-msg-999',
        'bot_id': 'companion',
        'role': 'assistant',
        'kind': 'chat',
        'text': '这是归档历史里的垃圾消息 ZZZJUNK999 需要彻底屏蔽召回',
        'created_at': 1700000123.0,
    }
    cs.index_message(junk_msg)

    before_items = unified_cross_compaction_recall(
        query='ZZZJUNK999 垃圾碎片',
        ltm=ltm,
        vault=vault,
        context_search=cs,
        memory_tables=tables,
        bot_id='companion',
        limit=8,
    )
    before_keys = {it['key'] for it in before_items}
    assert f"ef:{f_res['id']}" in before_keys
    assert f"ep:{ep_res['id']}" in before_keys
    assert f"ltm:{ltm_res['id']}" in before_keys
    assert 'vault:notes/junk_spam_card.md' in before_keys
    assert 'msg:junk-msg-999' in before_keys

    # Build minimal Brain-like host inheriting CanonicalToolHandlersMixin
    class _FakeMemEngine:
        def __init__(self):
            self.long_term_memory = ltm
        def get_memory_tables(self):
            return tables
        def remove_pin(self, q):
            return {'ok': False, 'removed': False}

    class _FakeStore:
        def __init__(self):
            self.state = {}

    class _FakeBrain(CanonicalToolHandlersMixin):
        def __init__(self):
            self.memory_engine = _FakeMemEngine()
            self.context_search = cs
            self.vault = vault
            self.store = _FakeStore()
            self._cached_vault_context = 'cached'
            self._cached_pinned_by_bot = {}
            self._cached_pinned_block = ''

    brain = _FakeBrain()

    # 2. Delete all 5 recalled IDs in one shot via memory(op="delete_vector", ids=[...])
    del_res = asyncio.run(
        brain._tool_memory({
            'op': 'delete_vector',
            'ids': [
                f"ef:{f_res['id']}",
                f"ep:{ep_res['id']}",
                f"ltm:{ltm_res['id']}",
                'msg:junk-msg-999',
                'vault:notes/junk_spam_card.md',
            ],
        })
    )
    assert del_res['ok'] is True
    assert del_res['total_deleted'] == 5
    assert f_res['id'] in del_res['deleted_facts']
    assert ep_res['id'] in del_res['deleted_episodes']
    assert ltm_res['id'] in del_res['deleted_ltm']
    assert 'junk-msg-999' in del_res['deleted_archived']
    assert 'notes/junk_spam_card.md' in del_res['deleted_vault']

    # Re-syncing store messages must NOT resurrect suppressed archived message
    assert cs.sync_store_messages([junk_msg]) == 0

    after_items = unified_cross_compaction_recall(
        query='ZZZJUNK999 垃圾碎片',
        ltm=ltm,
        vault=vault,
        context_search=cs,
        memory_tables=tables,
        bot_id='companion',
        limit=8,
    )
    assert after_items == []

    # 3. Also verify keyword-based sweep via op="delete_vector" and op="delete"
    tables.upsert_fact_reconciled(entity='临时错记', attr='备注', value='KWJUNK777 关键词测试垃圾')
    tables.add_episode(title='KWJUNK777 错情景', summary='测试按词全删')
    ltm.retain(l0_summary='KWJUNK777 错经验', l1_overview='按词全删验证', topic='kwjunk777', bot_id='companion')
    kw_res = asyncio.run(brain._tool_memory({'op': 'delete', 'keyword': 'KWJUNK777'}))
    assert kw_res['ok'] is True
    assert kw_res['total_deleted'] == 3
    assert unified_cross_compaction_recall(
        query='KWJUNK777',
        ltm=ltm,
        vault=vault,
        context_search=cs,
        memory_tables=tables,
        bot_id='companion',
        limit=8,
    ) == []
    tables.close()


def test_deleted_and_rerolled_messages_are_never_recalled_as_archived(tmp_path: Path):
    cs = ContextSearchEngine(tmp_path / 'ctx_ghost.db')
    # Truly old archived message from before active window (should be recallable)
    cs.index_message({
        'id': 'arch-old-1',
        'bot_id': 'companion',
        'role': 'assistant',
        'kind': 'chat',
        'text': '很久以前压缩归档的正经历史记录 GHOSTTEST888',
        'created_at': 1700000100.0,
    })
    # Legacy ghost reroll message whose timestamp falls INSIDE active window (>= 1700005000.0)
    cs.index_message({
        'id': 'ghost-reroll-1',
        'bot_id': 'companion',
        'role': 'assistant',
        'kind': 'chat',
        'text': '刚才被主人重滚删掉的废稿 GHOSTTEST888',
        'created_at': 1700005200.0,
    })
    items = unified_cross_compaction_recall(
        query='GHOSTTEST888',
        context_search=cs,
        bot_id='companion',
        exclude_msg_ids={'active-user-1'},
        active_window_min_ts=1700005000.0,
        limit=5,
    )
    keys = [it['key'] for it in items]
    assert 'msg:arch-old-1' in keys
    assert 'msg:ghost-reroll-1' not in keys

    # Explicit edit overwrite replaces old text in messages_store / FTS5 immediately
    cs.index_message({
        'id': 'edit-msg-1',
        'bot_id': 'companion',
        'role': 'user',
        'kind': 'chat',
        'text': '修改前的错误原文 OLDTEXT999',
        'created_at': 1700000200.0,
    })
    cs.upsert_message_force({
        'id': 'edit-msg-1',
        'bot_id': 'companion',
        'role': 'user',
        'kind': 'chat',
        'text': '修改后的正确正文 NEWTEXT999',
        'created_at': 1700000200.0,
    })
    assert unified_cross_compaction_recall(query='OLDTEXT999', context_search=cs, bot_id='companion', limit=5) == []
    assert any(
        it['key'] == 'msg:edit-msg-1'
        for it in unified_cross_compaction_recall(query='NEWTEXT999', context_search=cs, bot_id='companion', limit=5)
    )


def test_stop_cancel_client_msg_id_never_blocks_new_messages():
    from core.brain_turn_ops_mixin import BrainTurnOpsMixin

    class _DummyBrain(BrainTurnOpsMixin):
        def __init__(self):
            self._cancelled_client_msg_ids = {}

    b = _DummyBrain()
    # Stopping cancels ONLY the explicitly named in-flight client_msg_id(s)
    b._record_cancelled_client_msg_ids('phone:companion', ['pending-1000-aaaa'])
    assert b._is_cancelled_client_msg_id('phone:companion', 'pending-1000-aaaa') is True
    # Any new message (even 1ms later or after app restart) is NEVER blocked!
    assert b._is_cancelled_client_msg_id('phone:companion', 'pending-1001-bbbb') is False
    assert b._is_cancelled_client_msg_id('phone:companion', '') is False
    assert b._is_cancelled_client_msg_id('phone:research', 'pending-1000-aaaa') is False
