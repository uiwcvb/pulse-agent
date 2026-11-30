"""Regression tests for fixed Unified Memory v3.1 SSOT architecture, KV cache key, and config set alias.
Uses 100% synthetic placeholder data per AGENTS.md privacy iron rules.
"""
from __future__ import annotations

import time
from pathlib import Path

import pytest

from core.memory_engine import MemoryEngine
from core.memory_ssot import (
    infer_stateful_slot,
    purge_stale_model_vectors,
    route_extracted_memory,
    supersede_memory_item,
)
from core.unified_recall import format_unified_recall_block, unified_cross_compaction_recall
from storage import Store
from vault_manager import Vault


def test_ssot_slot_auto_supersedes_drifted_entity_trip_fact(tmp_path: Path):
    """Writing a revised train itinerary under a DIFFERENT entity name auto-supersedes the old active ticket."""
    store = Store(tmp_path / 'data')
    vault = Vault(tmp_path / 'vault')
    me = MemoryEngine(store, vault)
    mt = me.get_memory_tables()

    # 1. Old ticket recorded under one entity name
    r1 = mt.upsert_fact_reconciled(
        entity='东站返程火车票',
        attr='行程时刻',
        value='12-01 G1001 东站 -> 北站 14:00 发车',
        ttl_type='ephemeral',
        embed=False,
    )
    assert r1['ok'] is True and r1['action'] == 'INSERT'
    old_id = r1['id']

    # 2. Revised ticket recorded under a DRIFTED entity name with state-change wording
    r2 = mt.upsert_fact_reconciled(
        entity='11-30换票终局车票',
        attr='最新返程行程',
        value='已改签换票终局：11-30 G2002 东站 18:10 发车（旧票 G1001 已退票作废）',
        ttl_type='ephemeral',
        embed=False,
    )
    assert r2['ok'] is True
    assert r2['action'] == 'SUPERSEDE'
    assert old_id in (r2.get('superseded_ids') or [])

    # 3. Active query returns ONLY the new itinerary, while old row stays auditable as status='superseded'
    active_rows = mt.query_facts(query='几点 火车 返程', limit=10)
    active_ids = {f['id'] for f in active_rows}
    assert r2['id'] in active_ids
    assert old_id not in active_ids

    with mt._lock:
        old_row = mt._conn.execute('SELECT status, superseded_by FROM entity_facts WHERE id=?', (old_id,)).fetchone()
    assert old_row['status'] == 'superseded'
    assert old_row['superseded_by'] == r2['id']


def test_ssot_write_router_separates_facts_and_experiences_and_recall_hides_legacy_ltm_facts(tmp_path: Path):
    store = Store(tmp_path / 'data')
    vault = Vault(tmp_path / 'vault')
    me = MemoryEngine(store, vault)
    mt = me.get_memory_tables()

    # Legacy obsolete fact sitting in old memories_v2 table (simulating pre-SSOT state)
    me.long_term_memory.retain(
        l0_summary='东站返程火车票已购：12-01 G1001 14:00',
        l1_overview='旧行程 12-01 G1001 东站到北站',
        topic='old_train_ticket',
        kind='fact',
        bot_id='all',
        source='phone',
    )
    # New fact routed through SSOT goes strictly into entity_facts
    route_res = route_extracted_memory(
        me,
        kind='fact',
        topic='换票终局车票',
        l0_summary='已改签换票终局：11-30 G2002 18:10 东站出发',
        l1_overview='旧票已退，新行程 11-30 G2002 18:10 东站到北站',
        bot_id='companion',
        source='phone',
    )
    assert route_res['ok'] is True
    assert str(route_res.get('id') or '').startswith('ef-')

    # Experience routed through SSOT stays in memories_v2
    exp_res = route_extracted_memory(
        me,
        kind='experience',
        topic='demo_cli_tip',
        l0_summary='使用 curl --http2 检查服务健康状态',
        l1_overview='curl -fsS https://example.com/health',
        bot_id='companion',
        source='phone',
    )
    assert exp_res['ok'] is True

    # Recall must return the authoritative entity_fact and MUST NOT surface legacy memories_v2 `fact` rows
    hits = unified_cross_compaction_recall(
        query='几点的火车 东站 返程',
        ltm=me.long_term_memory,
        vault=vault,
        memory_tables=mt,
        bot_id='companion',
        limit=6,
    )
    assert hits
    assert all(not (h['source_type'] == 'ltm' and 'G1001' in (h['title'] + h['body'])) for h in hits)
    assert any(h['source_type'] == 'entity_fact' and 'G2002' in (h['title'] + h['body']) for h in hits)

    block = format_unified_recall_block(hits)
    assert '### 📌 现行事实与状态' in block
    assert "op='supersede'" in block


def test_supersede_memory_item_and_purge_stale_model_vectors(tmp_path: Path):
    store = Store(tmp_path / 'data')
    vault = Vault(tmp_path / 'vault')
    me = MemoryEngine(store, vault)
    mt = me.get_memory_tables()

    r = mt.upsert_fact_reconciled(entity='测试模型配置', attr='默认模型', value='demo-model-v1', ttl_type='stateful', embed=False)
    fid = r['id']
    assert infer_stateful_slot('测试模型配置', '默认模型', 'demo-model-v1') == 'slot:model_config'

    sup = supersede_memory_item(me, f'ef:{fid}', reason='已升级至 demo-model-v2')
    assert sup['ok'] is True and sup['retired'] == 1
    assert mt.query_facts(query='测试模型配置', limit=5) == []

    # Inject synthetic vectors from an active model and a retired legacy model, then verify purge
    now = time.time()
    with mt._lock:
        mt._conn.execute(
            "INSERT INTO memory_vectors(item_type, item_id, model_id, dim, vec_blob, text_hash, active, updated_at) VALUES ('fact','f1','active_m',4,X'01020304','h1',1,?)",
            (now,),
        )
        mt._conn.execute(
            "INSERT INTO memory_vectors(item_type, item_id, model_id, dim, vec_blob, text_hash, active, updated_at) VALUES ('fact','f1','old_retired_m',4,X'01020304','h1',1,?)",
            (now,),
        )
        mt._conn.commit()

    class _DummyEng:
        def active_model_id(self):
            return 'active_m'

    mt.embedding_engine = _DummyEng()
    purged = purge_stale_model_vectors(mt)
    assert purged['ok'] is True and purged['purged'] == 1
    with mt._lock:
        left = [row[0] for row in mt._conn.execute('SELECT model_id FROM memory_vectors').fetchall()]
    assert left == ['active_m']


@pytest.mark.asyncio
async def test_admin_config_accepts_set_alias_and_logs_model_switch(tmp_path: Path):
    from main import create_app

    app = create_app(tmp_path / 'data', scheduler=False)
    brain = app.state.brain
    res = await brain._tool_admin({
        'op': 'config',
        'action': 'set',
        'params': {'key': 'default_model', 'value': 'demo-flash-v2'},
    })
    assert res['ok'] is True
    assert res['saved'] is True
    assert 'default_model' in res['changed_keys']
    assert brain.store.config.default_model == 'demo-flash-v2'
