"""Regression tests for upgraded vector memory sync/attention & Bot wardrobe/currency/home-react."""
from __future__ import annotations

import asyncio
import base64
import math
import sys
import time
from pathlib import Path

import pytest

SERVER_DIR = Path(__file__).resolve().parents[1]
if str(SERVER_DIR) not in sys.path:
    sys.path.insert(0, str(SERVER_DIR))

from core.embedding_engine import EMBEDDING_TIERS, EmbeddingEngine, pack_int8_vector
from core.long_term_memory import LongTermMemoryEngine
from core.memory_tables import MemoryTablesStore
from core.memory_vector_space import build_vector_space_payload
from core.memory_vector_sync import compute_memory_attention, reindex_all_vectors, search_typed_vectors
from core.unified_recall import unified_cross_compaction_recall
from core.wardrobe_engine import (
    CUSTOM_CRAFT_COST,
    WardrobeToolPlugin,
    craft_custom_item,
    ensure_currency_state,
    get_wardrobe_snapshot,
    render_bot_mirror_preview_b64,
    trigger_home_react,
    wear_wardrobe_item,
)
from storage import Config, Store
from vault_manager import Vault


class _DeterministicFakeEmbedding:
    """Deterministic unit-vector embedder grouping related semantic tokens cleanly without network/ONNX."""

    def __init__(self, tier: str = 'local_gte_multilingual_base', installed: bool = True):
        self._tier = tier
        self._installed = installed
        self.embed_calls = 0

    def active_tier(self) -> str:
        return self._tier

    def active_model_id(self) -> str:
        return self._tier

    def active_sim_thresholds(self) -> tuple[float, float]:
        spec = EMBEDDING_TIERS.get(self._tier) or {}
        return float(spec.get('min_sim', 0.48)), float(spec.get('edge_sim', 0.62))

    def is_local_model_installed(self, tier: str | None = None) -> bool:
        return self._installed

    def _vec(self, text: str) -> list[float]:
        low = str(text or '').lower()
        dims = [0.05] * 16
        buckets = [
            ('云电脑', '内存', '瘦身', '1h1g', '小鸡', 'xvfb'),
            ('狐狸', '衣柜', '发卡', '装扮', '墨镜', '皇冠'),
            ('向量', '记忆', '星图', 'embedding', 'rrf'),
            ('虚拟屏', 'android', 'display', 'shizuku'),
        ]
        for bi, kws in enumerate(buckets):
            score = sum(1.0 for k in kws if k in low)
            dims[bi * 4] += score * 3.0
            dims[bi * 4 + 1] += score * 2.0
        n = math.sqrt(sum(x * x for x in dims)) or 1.0
        return [x / n for x in dims]

    def embed_texts(self, texts: list[str], *, is_query: bool = False):
        self.embed_calls += 1
        return [self._vec(t) for t in texts]

    def embed_one(self, text: str, *, is_query: bool = False, non_blocking_warmup: bool = False):
        self.embed_calls += 1
        return pack_int8_vector(self._vec(text))

    def status(self):
        return {'tier': self._tier, 'model_id': self._tier, 'loaded': True, 'installed': self._installed}


class _MiniMemoryEngine:
    def __init__(self, tmp_path: Path, emb: _DeterministicFakeEmbedding):
        self.db_path = tmp_path / 'context_index.db'
        self.vault = Vault(tmp_path / 'memory_vault')
        self.long_term_memory = LongTermMemoryEngine(self.db_path, vault=self.vault)
        self._tables = MemoryTablesStore(self.db_path, embedding_engine=emb)

    def get_memory_tables(self):
        return self._tables

    def get_sleep_consolidate_idle_seconds(self) -> int:
        return 480


def test_embedding_tiers_include_multilingual_base_and_config_validator():
    assert 'local_gte_multilingual_base' in EMBEDDING_TIERS
    spec = EMBEDDING_TIERS['local_gte_multilingual_base']
    assert spec['dim'] == 768
    assert spec['max_len'] == 8192
    assert spec['min_sim'] == pytest.approx(0.48)
    assert spec['edge_sim'] == pytest.approx(0.62)

    cfg = Config(embedding_tier='local_gte_multilingual_base', home_react_enabled=False, home_react_model_mode='main')
    assert cfg.embedding_tier == 'local_gte_multilingual_base'
    assert cfg.home_react_enabled is False
    assert cfg.home_react_model_mode == 'main'


def test_ltm_and_vault_full_vector_sync_attention_and_star_map(tmp_path: Path):
    emb = _DeterministicFakeEmbedding()
    me = _MiniMemoryEngine(tmp_path, emb)
    tables = me.get_memory_tables()

    # Seed facts, episodes, memories_v2 (legacy experience), and vault note
    tables.upsert_fact_reconciled(entity='云电脑', attr='内存目标', value='平时休眠小于 45MB', embed=False)
    tables.add_episode(title='瘦身讨论', summary='决定移除常驻 lxterminal 释放 107MB', entities=['云电脑'], embed=False)
    me.long_term_memory.retain(
        l0_summary='小鸡省内存方案',
        l1_overview='采用按需拉起 Xvfb 与系统 Chromium 解决 1H1G 爆内存问题',
        topic='cloud_ram',
        kind='experience',
        bot_id='companion',
    )
    me.vault.write('notes/wardrobe_ideas.md', '# 衣柜设计\n给狐狸娘做一个支持 SVG 路径和照镜子预览的矢量衣柜。')

    # Before sync: attention MUST raise `!` badge
    att_before = compute_memory_attention(me, force=True)
    assert att_before['needs_attention'] is True
    assert att_before['unvectorized_count'] >= 4

    # Sync all 4 vector sources
    sync_res = reindex_all_vectors(me)
    assert sync_res['ok'] is True
    assert sync_res['indexed_ltm'] >= 1
    assert sync_res['indexed_vault'] >= 1

    # After sync: `!` badge disappears automatically
    att_after = compute_memory_attention(me, force=True)
    assert att_after['needs_attention'] is False
    assert att_after['unvectorized_count'] == 0

    # Cross-source recall finds memories_v2 & vault_note via shared query vector even with different wording
    recalled = unified_cross_compaction_recall(
        query='怎么避免小鸡内存溢出',
        ltm=me.long_term_memory,
        vault=me.vault,
        memory_tables=tables,
        bot_id='companion',
        limit=6,
    )
    keys = [r['key'] for r in recalled]
    assert any(k.startswith('ltm:') for k in keys)

    # 2D vector space shows `ltm` nodes even when facts+episodes exist, fixes `episodes`/`vectors` stats, includes `attention`
    space = build_vector_space_payload(me, query='衣柜装扮', limit=60)
    assert space['ok'] is True
    assert space['stats']['episodes'] >= 1
    assert space['stats']['vectors'] >= 4
    assert any(nd['item_type'] == 'ltm' for nd in space['nodes'])
    assert space['attention']['needs_attention'] is False


def test_wardrobe_currency_100_gate_mirror_preview_and_0think_home_react(tmp_path: Path):
    store = Store(tmp_path)
    now_ts = time.time()
    # Seed 40-day-old chat message to verify veteran backfill
    store.state['messages'] = [
        {'id': 'm1', 'bot_id': 'companion', 'role': 'user', 'text': '你好', 'created_at': now_ts - 40 * 86400},
    ]
    store.state['assistants'] = [
        {'id': 'companion', 'name': '白珂', 'shape': 'flower', 'color': '#B568F7', 'instructions': '你是白发红瞳的狐娘白珂，说话带喵。'},
    ]
    store.save()

    cur = ensure_currency_state(store)
    assert cur['symbol'] == '✦'
    assert cur['companion_days'] >= 40
    assert 30 in cur['milestones_claimed']
    assert cur['balance'] >= 300

    # Wear preset & verify mirror preview PNG bytes
    w_res = wear_wardrobe_item(store, 'companion', item_id='hat_fox_ears')
    assert w_res['ok'] is True
    b64_img = render_bot_mirror_preview_b64(store, 'companion', size=256)
    raw_png = base64.b64decode(b64_img)
    assert raw_png[:8] == b'\x89PNG\r\n\x1a\n'

    # Test strict `✦ 100` gate: drain balance to 99 -> craft MUST fail
    store.state['companion_currency']['balance'] = 99
    fail_craft = craft_custom_item(
        store, 'companion',
        name='星月发卡', slot='hat',
        layers=[{'path': 'M40 12 L50 2 L60 12 Z', 'fill': '#FACC15'}],
    )
    assert fail_craft['ok'] is False
    assert fail_craft['error'] == 'insufficient_currency'
    assert fail_craft['required'] == CUSTOM_CRAFT_COST

    # With exact 100 -> craft succeeds, balance becomes 0, auto-equipped, and mirror renders it
    store.state['companion_currency']['balance'] = 100
    ok_craft = craft_custom_item(
        store, 'companion',
        name='星月发卡', slot='hat',
        anchor='top_crown', inertia_weight=0.75, idle_micro_anim='ear_twitch', react_on_tap='bounce_wiggle',
        layers=[{'path': 'M40 12 L50 2 L60 12 Z', 'fill': '#FACC15'}],
    )
    assert ok_craft['ok'] is True
    assert ok_craft['balance'] == 0
    assert ok_craft['item']['idle_micro_anim'] == 'ear_twitch'

    # Test WardrobeToolPlugin returns mirror image directly to AI
    class _FakeLLM:
        def __init__(self):
            self.calls = []

        async def complete_silent(self, messages, **kwargs):
            self.calls.append((messages, kwargs))
            return {'content': '哼，揉乱余的头发啦喵～'}

    class _FakeBrain:
        def __init__(self):
            self.store = store
            self.llm = _FakeLLM()
            self.published = []
            self.sync_engine = None
            self.bot_context = type('C', (), {'get': staticmethod(lambda: 'companion')})()

        async def publish(self, ev):
            self.published.append(ev)

    brain = _FakeBrain()
    plugin = WardrobeToolPlugin(brain)
    plug_res = asyncio.run(plugin.execute({'action': 'inspect'}))
    assert plug_res['ok'] is True
    assert plug_res.get('_multimodal_b64')
    assert plug_res.get('_multimodal_mime') == 'image/png'

    # Default home_react_enabled is False (no accidental poke LLM call)
    r0 = asyncio.run(trigger_home_react(brain, bot_id='companion', gesture='pet', source='phone'))
    assert r0['ok'] is True and r0.get('enabled') is False and len(brain.llm.calls) == 0

    # When explicitly enabled: test 0-think home_react + 7-day anti-repetition + QQ-poke centered chat trace
    store.update_config({'home_react_enabled': True}, source_tag='test')
    r1 = asyncio.run(trigger_home_react(brain, bot_id='companion', gesture='pet', source='phone'))
    assert r1['ok'] is True
    assert r1['reply_text'] == '哼，揉乱余的头发啦喵～'
    assert brain.llm.calls[0][1].get('disable_thinking') is True
    assert r1['message']['kind'] == 'home_interaction'
    assert '轻揉了白珂的头' in r1['message']['action_label']

    # Second call includes previous phrase inside 7-day anti-repetition prompt
    r2 = asyncio.run(trigger_home_react(brain, bot_id='companion', gesture='poke', source='phone'))
    assert r2['ok'] is True
    assert '哼，揉乱余的头发啦喵～' in brain.llm.calls[1][0][0]['content']


def test_subtask_parent_callback_uses_valid_brain_chat_signature(tmp_path: Path):
    import contextvars
    from core.subtask_runner import _notify_parent_bot_only

    store = Store(tmp_path)
    store.update_config({'api_key': 'sk-test', 'default_model': 'gpt-test'}, source_tag='test')
    seen: list[dict] = []

    class _FakeBrain:
        def __init__(self):
            self.store = store
            self.wake_hop_context = contextvars.ContextVar('wake_hop', default=0)
            self._lock = asyncio.Lock()

        def _get_bot_lock(self, bot_id, source):
            return self._lock

        async def publish(self, ev):
            pass

        async def chat(
            self,
            text,
            bot_id='companion',
            mode='auto',
            pre_recorded_user_msg=None,
            turn_id=None,
            client_msg_id=None,
            source='phone',
            deferred_incoming_spec=None,
            _lock_already_held=False,
            _auto_resume_spec=None,
        ):
            seen.append({
                'text': text,
                'bot_id': bot_id,
                'source': source,
                'lock_held': _lock_already_held,
                'hop': self.wake_hop_context.get(),
                'pre_kind': (pre_recorded_user_msg or {}).get('kind'),
            })
            return {'ok': True}

    b = _FakeBrain()
    asyncio.run(
        _notify_parent_bot_only(
            b,
            task_id='sub-abc123',
            title='测试调研',
            parent_bot_id='companion',
            parent_source='phone',
            status='completed',
            summary='调研结论 OK',
        )
    )
    assert len(seen) == 1
    assert seen[0]['lock_held'] is True
    assert seen[0]['hop'] == 1
    assert seen[0]['pre_kind'] == 'bot_message'
    assert b.wake_hop_context.get() == 0
