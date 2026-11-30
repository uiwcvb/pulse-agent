"""Single-Source-of-Truth (SSOT) Memory Routing, Slot Reconciliation & Bi-Temporal Invalidation.

Fixed 3-Tier Memory Architecture Contract (incremental-only going forward):
- L0 Live World State (`core_blocks`, incl. `recent_state` shared by main chat + proactive beats)
- L1 Authoritative Facts (`entity_facts`, sole owner of mutable/permanent facts & decisions)
   + Procedural Experiences (`memories_v2`, strictly `kind='experience'` lessons/how-tos)
- L2 Immutable Audit & Full-Text Archive (`episodes`, `memory_vault`, `messages_fts`, `tool_chunks_fts`)

Rules:
1. Facts & decisions NEVER write into legacy `memories_v2` when `memory_tables` is present.
2. Mutable stateful/ephemeral facts are normalized into canonical domain slots (`slot:*`) so free-form
   entity renaming still triggers automatic `SUPERSEDE` + vector deactivation (`active=0`).
3. Obsolete facts are non-destructively invalidated (`status='superseded'`, `valid_until`, `superseded_by`)
   while remaining auditable in SQLite; vectors of retired/stale embedding models are purged cleanly.
"""
from __future__ import annotations

import json
import re
import time
from typing import Any

from core.embedding_engine import cosine_similarity_blobs
from core.long_term_memory import _extract_terms

STATEFUL_SLOT_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ('slot:trip_active', re.compile(r'(?:火车|高铁|动车|车次|车票|返程|去程|改签|退票|换票|航班|机票|出发|发车|候补|12306|[GDZKTC]\d{1,4}\b)', re.I)),
    ('slot:model_config', re.compile(r'(?:主脑|默认模型|当前模型|大?模型配置|base_url|api_key|worker_model|embedding|套餐|订阅池)', re.I)),
    ('slot:finance_balance', re.compile(r'(?:余额|账本|花销|卡号|尾号|储蓄卡|信用卡|额度|存款|负债|待报销|退款进度)', re.I)),
    ('slot:schedule_upcoming', re.compile(r'(?:闹钟|叫醒|日程|课表|考试|面试|截止|deadline|约会|开会|订婚|安排)', re.I)),
    ('slot:device_channel', re.compile(r'(?:当前手机|手机通道|虚拟屏|root\s*授权|云电脑|pc\s*节点|shizuku)', re.I)),
)

SLOT_QUERY_CUES: dict[str, str] = {
    'slot:trip_active': 'slot:trip_active 火车 高铁 车票 行程',
    'slot:model_config': 'slot:model_config 主脑 模型 配置',
    'slot:finance_balance': 'slot:finance_balance 余额 账本 卡号',
    'slot:schedule_upcoming': 'slot:schedule_upcoming 日程 闹钟 安排',
    'slot:device_channel': 'slot:device_channel 手机 虚拟屏 云电脑',
}

def expand_slot_query(query: str) -> str:
    """Append canonical slot token if query asks about a mutable domain (e.g. '几点的火车' -> 'slot:trip_active')."""
    slot = infer_stateful_slot('', '', query, ttl_type='stateful')
    if slot and slot not in (query or ''):
        return f'{query} {slot}'.strip()
    return str(query or '').strip()

_CHANGE_SIGNAL_RE = re.compile(
    r'(?:终局|已改|改为|换票|改签|退票|已退|取消|作废|不再|替换|换成|切到|切换|更新为|最新|已完结|已变更|已失效|纠正|更正)',
    re.I,
)


def infer_stateful_slot(entity: str, attr: str, value: str = '', ttl_type: str = 'stateful') -> str:
    """Map mutable/ephemeral facts onto a stable canonical domain slot to prevent entity-name drift."""
    ttl = str(ttl_type or 'stateful').strip().lower()
    if ttl == 'permanent':
        return ''
    hay = f'{entity or ""} {attr or ""} {value or ""}'
    for slot_name, rx in STATEFUL_SLOT_PATTERNS:
        if rx.search(hay):
            return slot_name
    return ''


def has_state_change_signal(text: str) -> bool:
    return bool(_CHANGE_SIGNAL_RE.search(str(text or '')))


def find_conflicting_slot_fact_ids_locked(
    conn: Any,
    *,
    new_entity: str,
    new_attr: str,
    new_value: str,
    new_ttl_type: str,
    slot_tag: str,
    exclude_id: str = '',
    new_vec: bytes | None = None,
    active_model_id: str = '',
) -> list[str]:
    """
    Locate active mutable `entity_facts` rows superseded by a newer fact in the same domain slot.
    Never retires `permanent` / `identity_rule` rows automatically.
    """
    if str(new_ttl_type or '').lower() not in ('stateful', 'ephemeral'):
        return []
    new_terms = set(_extract_terms(f'{new_entity} {new_attr} {new_value}'))
    change_hint = has_state_change_signal(f'{new_entity} {new_attr} {new_value}')

    rows = conn.execute(
        """SELECT id, canonical_entity, aliases_json, attr, value, ttl_type, fact_kind, search_cues
           FROM entity_facts
           WHERE status='active' AND ttl_type IN ('stateful', 'ephemeral') AND fact_kind != 'identity_rule'
           ORDER BY updated_at DESC LIMIT 200"""
    ).fetchall()
    if not rows:
        return []

    vec_by_id: dict[str, bytes] = {}
    if new_vec and active_model_id:
        ids = [str(r['id']) for r in rows]
        ph = ','.join('?' for _ in ids)
        for vr in conn.execute(
            f"SELECT item_id, vec_blob FROM memory_vectors WHERE item_type='fact' AND model_id=? AND active=1 AND item_id IN ({ph})",
            [active_model_id, *ids],
        ).fetchall():
            if vr['vec_blob']:
                vec_by_id[str(vr['item_id'])] = bytes(vr['vec_blob'])

    conflicts: list[str] = []
    for r in rows:
        rid = str(r['id'])
        if exclude_id and rid == exclude_id:
            continue
        r_ent = str(r['canonical_entity'] or '')
        r_attr = str(r['attr'] or '')
        r_val = str(r['value'] or '')
        r_cues = str(r['search_cues'] or '')
        r_slot = infer_stateful_slot(r_ent, r_attr, f'{r_val} {r_cues}', ttl_type=str(r['ttl_type'] or 'stateful'))
        same_slot = bool(slot_tag and (slot_tag in r_cues or r_slot == slot_tag))
        if not same_slot:
            continue

        # Vector similarity + lexical overlap check inside the same domain slot
        sim = 0.0
        rb = vec_by_id.get(rid)
        if new_vec and rb:
            try:
                sim = float(cosine_similarity_blobs(new_vec, rb))
            except Exception:
                sim = 0.0
        r_terms = set(_extract_terms(f'{r_ent} {r_attr} {r_val}'))
        overlap = len(new_terms & r_terms)

        # High confidence conflict: same mutable slot + explicit state-change signal OR cross-entity drifted duplicate
        same_entity_diff_attr = (r_ent.strip().lower() == str(new_entity or '').strip().lower() and r_attr.strip().lower() != str(new_attr or '').strip().lower())
        if same_entity_diff_attr and not change_hint:
            continue
        if sim >= 0.85 or (change_hint and (sim >= 0.62 or overlap >= 2)) or (slot_tag == 'slot:trip_active' and change_hint):
            conflicts.append(rid)
    return conflicts


def route_extracted_memory(
    memory_engine: Any,
    *,
    kind: str,
    topic: str,
    l0_summary: str,
    l1_overview: str,
    outcome: str = 'success',
    bot_id: str = 'companion',
    source: str = 'phone',
    ctx_id: str = '',
    urls: list[str] | None = None,
    importance: float = 1.25,
) -> dict[str, Any]:
    """
    Canonical SSOT write router for compaction / background extractors:
    - `fact` / `decision` -> `entity_facts` (single authoritative fact store)
    - `experience`        -> `memories_v2` (procedural lessons & reusable commands/URLs)
    """
    k_norm = str(kind or 'experience').strip().lower()
    l0 = str(l0_summary or '').strip()
    l1 = str(l1_overview or '').strip()
    tp = str(topic or '').strip()
    if not (l0 or l1):
        return {'ok': False, 'skipped': True, 'reason': 'empty'}

    mt = memory_engine.get_memory_tables() if hasattr(memory_engine, 'get_memory_tables') else getattr(memory_engine, '_memory_tables', None)
    if k_norm in ('fact', 'decision') and mt is not None:
        entity = tp or l0[:48]
        attr = '决策定论' if k_norm == 'decision' else '状态事实'
        val = f'{l0} — {l1}' if (l0 and l1 and l0 not in l1) else (l1 or l0)
        slot = infer_stateful_slot(entity, attr, val, ttl_type='stateful')
        ttl = 'ephemeral' if slot == 'slot:trip_active' else ('stateful' if (slot or k_norm == 'decision') else 'permanent')
        aliases = [slot] if slot else []
        cues = ' '.join(x for x in (slot, tp, ' '.join(urls or [])[:120]) if x).strip()
        return mt.upsert_fact_reconciled(
            entity=entity[:120],
            attr=attr,
            value=val[:1200],
            aliases=aliases,
            ttl_type=ttl,
            source_ref=f'ctx:{ctx_id}' if ctx_id else f'compact:{source}:{bot_id}',
            search_cues=cues[:400],
            bot_id='all' if k_norm == 'fact' else bot_id,
            confidence=0.92 if k_norm == 'decision' else 0.88,
            embed=True,
        )

    ltm = getattr(memory_engine, 'long_term_memory', None)
    if ltm is None:
        return {'ok': False, 'error': 'long_term_memory unavailable'}
    return ltm.retain(
        l0_summary=(l0 or l1[:100])[:180],
        l1_overview=l1 or l0,
        topic=tp,
        kind='experience',
        bot_id=bot_id,
        source=source,
        l2_ctx_id=ctx_id,
        source_urls=[str(u) for u in (urls or []) if u],
        outcome=str(outcome or 'success'),
        importance=importance,
    )


def supersede_memory_item(
    memory_engine: Any,
    target_id: str,
    *,
    new_id: str = '',
    reason: str = '',
) -> dict[str, Any]:
    """
    Non-destructively retire an obsolete fact (`ef:*`) or legacy LTM entry (`ltm:*`):
    sets `status='superseded'` / `valid_until=now` / `superseded_by` and deactivates its vector (`active=0`).
    """
    raw = str(target_id or '').strip()
    if not raw:
        return {'ok': False, 'error': '需要提供 id（如 ef:ef-xxx 或 ltm:mem-xxx）'}
    now = time.time()
    sup_ref = str(new_id or reason or 'superseded_by_user').strip()[:160]
    mt = memory_engine.get_memory_tables() if hasattr(memory_engine, 'get_memory_tables') else getattr(memory_engine, '_memory_tables', None)
    ltm = getattr(memory_engine, 'long_term_memory', None)

    if raw.startswith('ltm:') or raw.startswith('mem-'):
        mid = raw[4:] if raw.startswith('ltm:') else raw
        if ltm is None:
            return {'ok': False, 'error': 'long_term_memory 未初始化'}
        conn = ltm._connect()
        try:
            cur = conn.execute(
                'UPDATE memories_v2 SET valid_until=?, superseded_by=?, updated_at=? WHERE id=? AND valid_until IS NULL',
                (now, sup_ref, now, mid),
            )
            conn.commit()
            changed = cur.rowcount
        finally:
            conn.close()
        if mt is not None:
            with mt._lock:
                mt._deactivate_vector_locked('ltm', mid)
                mt._conn.commit()
        return {'ok': bool(changed), 'target_type': 'ltm', 'id': mid, 'superseded_by': sup_ref, 'retired': int(changed)}

    fid = raw[3:] if raw.startswith('ef:') else raw
    if mt is None:
        return {'ok': False, 'error': 'memory_tables 未初始化'}
    with mt._lock:
        cur = mt._conn.execute(
            "UPDATE entity_facts SET status='superseded', valid_until=?, superseded_by=?, updated_at=? WHERE id=? AND status='active'",
            (now, sup_ref, now, fid),
        )
        mt._deactivate_vector_locked('fact', fid)
        mt._conn.commit()
        changed = cur.rowcount
    return {'ok': bool(changed), 'target_type': 'entity_fact', 'id': fid, 'superseded_by': sup_ref, 'retired': int(changed)}


def purge_stale_model_vectors(memory_tables: Any) -> dict[str, Any]:
    """Delete vector rows belonging to retired embedding `model_id`s so `memory_vectors` stays lean."""
    if memory_tables is None:
        return {'ok': False, 'purged': 0}
    eng = getattr(memory_tables, 'embedding_engine', None)
    active_model = eng.active_model_id() if eng is not None and hasattr(eng, 'active_model_id') else ''
    if not active_model or active_model == 'off':
        return {'ok': True, 'purged': 0, 'skipped': 'no_active_model'}
    with memory_tables._lock:
        cur = memory_tables._conn.execute(
            'DELETE FROM memory_vectors WHERE model_id != ?',
            (active_model,),
        )
        purged = cur.rowcount
        memory_tables._conn.commit()
    return {'ok': True, 'active_model': active_model, 'purged': int(purged)}


def render_memory_ledger_md(mt: Any) -> str:
    """Render human-auditable Markdown mirror (`memory_vault/profile/memory_ledger.md`)."""
    from vault_manager import now_iso
    lines = ['# 长期记忆结构化账本 (Memory Ledger)\n', f'> 更新时间：{now_iso()} · 由 SSOT 三层长期记忆架构自动镜像生成，支持 `/memory reorganize` 深度整理与 `/memory rollback` 回滚\n']
    core_txt = mt.build_static_core_blocks_text(max_total_chars=4400)
    if core_txt:
        lines.append('## 一、L0 活态核心块 (`core_blocks`)\n')
        lines.append(core_txt + '\n')
    facts = mt.query_facts(limit=300)
    by_ent: dict[str, list[dict[str, Any]]] = {}
    for f in facts:
        by_ent.setdefault(f['entity'], []).append(f)
    lines.append(f'## 二、L1 唯一权威实体事实表 (`entity_facts`, 活跃 {len(facts)} 条)\n')
    for ent, items in sorted(by_ent.items()):
        lines.append(f'### {ent}')
        for it in items:
            ttl_tag = f"[{it['ttl_type']}/{it.get('fact_kind', 'core_fact')}]"
            lines.append(f"- **{it['attr']}** {ttl_tag} (`{it['id']}`): {it['value']}")
        lines.append('')
    with mt._lock:
        rels = mt._conn.execute("SELECT src_entity, relation, dst_entity FROM entity_relations WHERE status='active' ORDER BY updated_at DESC LIMIT 80").fetchall()
    if rels:
        lines.append(f'## 三、实体关联图 (`entity_relations`, 活跃 {len(rels)} 条)\n')
        for rl in rels:
            lines.append(f"- `{rl['src_entity']}` --[{rl['relation']}]--> `{rl['dst_entity']}`")
        lines.append('')
    eps = mt.query_episodes('', limit=30)
    lines.append(f'## 四、L2 情景时间金字塔 (`episodes`, 近期 {len(eps)} 条)\n')
    for ep in eps:
        lines.append(f"- **[{ep.get('tier', 'L0_detail')}] {ep['title']}** (`{ep['id']}`): {ep['summary'][:220]}")
    return '\n'.join(lines).strip() + '\n'
