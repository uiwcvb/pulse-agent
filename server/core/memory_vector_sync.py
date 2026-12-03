"""
[Module Responsibility]
Unified Vector Coverage, Calibrated Similarity Search & Memory Attention State Machine
(`server/core/memory_vector_sync.py`).

Extends `memory_vectors` beyond `entity_facts`/`episodes` to cover `memories_v2` (`item_type='ltm'`)
and non-log `memory_vault` notes (`item_type='vault'`), provides model-calibrated peak-window
vector retrieval, non-blocking incremental async indexing, and computes the cross-client
`memory_attention` indicator (`!` badge until vectors are synchronized/organized).
"""
from __future__ import annotations

import logging
import sqlite3
import threading
import time
from typing import Any

from core.embedding_engine import cosine_similarity_blobs, pack_int8_vector, text_sha1

logger = logging.getLogger(__name__)

_SKIP_VAULT_PREFIXES = (
    'experiences/', 'timeline/', 'conversations/', '.migration_backups/',
    '.history/', 'logs/', 'config/', 'notes/compact_', 'notes/ledger_', 'skills/',
)
_ATTENTION_CACHE_LOCK = threading.Lock()
_ATTENTION_CACHE: dict[str, tuple[float, dict[str, Any]]] = {}
_ASYNC_EMBED_SEM = threading.Semaphore(2)


def invalidate_attention_cache() -> None:
    with _ATTENTION_CACHE_LOCK:
        _ATTENTION_CACHE.clear()


def is_indexable_vault_path(rel_path: str) -> bool:
    p = str(rel_path or '').replace('\\', '/').lstrip('/')
    if not p or p == 'INDEX.md' or not p.endswith('.md'):
        return False
    return not p.startswith(_SKIP_VAULT_PREFIXES)


def build_ltm_embed_text(topic: str, l0: str, l1: str, keywords: str = '') -> str:
    parts = [p for p in (str(topic or '').strip(), str(l0 or '').strip(), str(l1 or '').strip()[:520]) if p]
    kw = str(keywords or '').strip()[:160]
    if kw:
        parts.append(f'关键词: {kw}')
    return ' | '.join(parts)[:1200]


def build_vault_embed_text(rel_path: str, content: str) -> str:
    lines = [ln.strip() for ln in str(content or '').splitlines() if ln.strip() and not ln.strip().startswith('---')]
    body = ' '.join(lines[:24])[:900]
    return f'{rel_path} | {body}'[:1200]


def get_calibrated_thresholds(embedding_engine: Any) -> tuple[float, float]:
    if embedding_engine is None:
        return 0.48, 0.62
    if hasattr(embedding_engine, 'active_sim_thresholds'):
        try:
            return embedding_engine.active_sim_thresholds()
        except Exception:
            pass
    return 0.48, 0.62


def search_typed_vectors(
    tables: Any,
    item_type: str,
    query_vec: bytes | None,
    *,
    min_sim: float | None = None,
    peak_window: float = 0.14,
    limit: int = 16,
) -> list[tuple[str, float]]:
    """Return `[(item_id, sim)]` sorted descending with model-calibrated threshold + peak window."""
    if tables is None or not query_vec:
        return []
    eng = getattr(tables, 'embedding_engine', None)
    if eng is None:
        return []
    mid = eng.active_model_id()
    if not mid or mid == 'off':
        return []
    eff_min = float(min_sim) if min_sim is not None else get_calibrated_thresholds(eng)[0]
    with tables._lock:
        vrows = tables._conn.execute(
            'SELECT item_id, vec_blob FROM memory_vectors WHERE item_type=? AND model_id=? AND active=1',
            (item_type, mid),
        ).fetchall()
    if not vrows:
        return []
    hits: list[tuple[str, float]] = []
    for vr in vrows:
        sim = float(cosine_similarity_blobs(query_vec, bytes(vr['vec_blob'])))
        if sim >= eff_min:
            hits.append((str(vr['item_id']), sim))
    if not hits:
        return []
    hits.sort(key=lambda x: x[1], reverse=True)
    top_sim = hits[0][1]
    floor = max(eff_min, top_sim - max(0.05, float(peak_window)))
    filtered = [(iid, sim) for iid, sim in hits if sim >= floor]
    return filtered[: max(1, int(limit or 16))]


def _list_active_ltm_rows(memory_engine: Any) -> list[dict[str, Any]]:
    ltm = getattr(memory_engine, 'long_term_memory', None)
    if ltm is None:
        return []
    try:
        conn = ltm._connect()
        try:
            rows = conn.execute(
                'SELECT id, topic, l0_summary, l1_overview, keywords, updated_at '
                'FROM memories_v2 WHERE valid_until IS NULL ORDER BY updated_at DESC LIMIT 2000'
            ).fetchall()
            return [dict(r) for r in rows]
        finally:
            conn.close()
    except Exception:
        return []


def _list_indexable_vault_notes(memory_engine: Any) -> list[tuple[str, str]]:
    vault = getattr(memory_engine, 'vault', None)
    if vault is None:
        return []
    out: list[tuple[str, str]] = []
    try:
        for f in vault.files():
            rel = str(f.get('path') or '')
            if not is_indexable_vault_path(rel):
                continue
            txt = vault.read(rel)
            if txt and len(txt.strip()) >= 12:
                out.append((rel, txt))
    except Exception:
        pass
    return out


def sync_extra_vectors(
    memory_engine: Any,
    *,
    batch_size: int = 8,
    progress_cb=None,
    cancel_check=None,
) -> dict[str, Any]:
    """Incrementally vectorize all active `memories_v2` (`ltm`) and non-log `vault_notes` (`vault`)."""
    tables = memory_engine.get_memory_tables()
    eng = getattr(tables, 'embedding_engine', None)
    if eng is None or eng.active_model_id() == 'off':
        return {'ok': True, 'skipped': True, 'reason': 'embedding_off', 'indexed_ltm': 0, 'indexed_vault': 0}
    mid = eng.active_model_id()
    ltm_rows = _list_active_ltm_rows(memory_engine)
    vault_notes = _list_indexable_vault_notes(memory_engine)

    with tables._lock:
        existing_hashes = {
            (str(r['item_type']), str(r['item_id'])): str(r['text_hash'])
            for r in tables._conn.execute(
                "SELECT item_type, item_id, text_hash FROM memory_vectors WHERE model_id=? AND active=1 AND item_type IN ('ltm', 'vault')",
                (mid,),
            ).fetchall()
        }

    pending_ltm: list[tuple[str, str, str, str]] = []
    active_ltm_ids: set[str] = set()
    for r in ltm_rows:
        rid = str(r['id'])
        active_ltm_ids.add(rid)
        txt = build_ltm_embed_text(r.get('topic', ''), r.get('l0_summary', ''), r.get('l1_overview', ''), r.get('keywords', ''))
        if not txt:
            continue
        th = text_sha1(txt)
        if existing_hashes.get(('ltm', rid)) != th:
            pending_ltm.append(('ltm', rid, txt, th))

    pending_vault: list[tuple[str, str, str, str]] = []
    active_vault_ids: set[str] = set()
    for rel, content in vault_notes:
        active_vault_ids.add(rel)
        txt = build_vault_embed_text(rel, content)
        if not txt:
            continue
        th = text_sha1(txt)
        if existing_hashes.get(('vault', rel)) != th:
            pending_vault.append(('vault', rel, txt, th))

    indexed_ltm = 0
    indexed_vault = 0
    step_bs = max(1, int(batch_size or 8))

    for phase_name, bucket in (('ltm', pending_ltm), ('vault', pending_vault)):
        total_b = len(bucket)
        done_b = 0
        if callable(progress_cb):
            try:
                progress_cb(phase_name, 0, total_b)
            except Exception:
                pass
        for i in range(0, total_b, step_bs):
            if callable(cancel_check) and cancel_check():
                invalidate_attention_cache()
                return {
                    'ok': False,
                    'cancelled': True,
                    'model_id': mid,
                    'indexed_ltm': indexed_ltm,
                    'indexed_vault': indexed_vault,
                    'total_ltm': len(ltm_rows),
                    'total_vault': len(vault_notes),
                }
            chunk = bucket[i : i + step_bs]
            vecs = eng.embed_texts([c[2] for c in chunk], is_query=False)
            if not vecs:
                return {
                    'ok': False,
                    'model_id': mid,
                    'indexed_ltm': indexed_ltm,
                    'indexed_vault': indexed_vault,
                    'error': eng.status().get('last_error') or 'embed_unavailable',
                }
            now = time.time()
            with tables._lock:
                for (itype, iid, _txt, th), vec in zip(chunk, vecs):
                    blob = pack_int8_vector(vec)
                    tables._conn.execute(
                        """INSERT INTO memory_vectors(item_type, item_id, model_id, dim, vec_blob, text_hash, active, updated_at)
                           VALUES (?, ?, ?, ?, ?, ?, 1, ?)
                           ON CONFLICT(item_type, item_id, model_id) DO UPDATE SET
                               dim=excluded.dim, vec_blob=excluded.vec_blob, text_hash=excluded.text_hash, active=1, updated_at=excluded.updated_at""",
                        (itype, iid, mid, max(0, len(blob) - 4), sqlite3.Binary(blob), th, now),
                    )
                    if itype == 'ltm':
                        indexed_ltm += 1
                    else:
                        indexed_vault += 1
                    done_b += 1
                tables._conn.commit()
            invalidate_attention_cache()
            if callable(progress_cb):
                try:
                    progress_cb(phase_name, done_b, total_b)
                except Exception:
                    pass
            time.sleep(0.08)

    # Prune retired ltm/vault vectors for this model
    with tables._lock:
        for itype, active_set in (('ltm', active_ltm_ids), ('vault', active_vault_ids)):
            rows = tables._conn.execute(
                'SELECT item_id FROM memory_vectors WHERE item_type=? AND model_id=? AND active=1',
                (itype, mid),
            ).fetchall()
            stale = [str(r['item_id']) for r in rows if str(r['item_id']) not in active_set]
            for sid in stale:
                tables._conn.execute(
                    'DELETE FROM memory_vectors WHERE item_type=? AND item_id=? AND model_id=?',
                    (itype, sid, mid),
                )
        tables._conn.commit()

    invalidate_attention_cache()
    return {
        'ok': True,
        'model_id': mid,
        'indexed_ltm': indexed_ltm,
        'indexed_vault': indexed_vault,
        'total_ltm': len(ltm_rows),
        'total_vault': len(vault_notes),
    }


def reindex_all_vectors(
    memory_engine: Any,
    *,
    batch_size: int = 8,
    progress_cb=None,
    cancel_check=None,
) -> dict[str, Any]:
    """Synchronize vectors across ALL 4 active sources: facts, episodes, memories_v2, vault_notes."""
    tables = memory_engine.get_memory_tables()
    base = tables.reindex_vectors(batch_size=batch_size, progress_cb=progress_cb, cancel_check=cancel_check)
    if base.get('cancelled'):
        invalidate_attention_cache()
        return {**base, 'ok': False, 'cancelled': True, 'attention': compute_memory_attention(memory_engine, force=True)}
    if not base.get('ok'):
        invalidate_attention_cache()
        return base
    extra = sync_extra_vectors(memory_engine, batch_size=batch_size, progress_cb=progress_cb, cancel_check=cancel_check)
    if extra.get('cancelled'):
        invalidate_attention_cache()
        return {
            'ok': False,
            'cancelled': True,
            'model_id': base.get('model_id') or extra.get('model_id') or '',
            'indexed_core': int(base.get('indexed') or 0),
            'indexed_ltm': int(extra.get('indexed_ltm') or 0),
            'indexed_vault': int(extra.get('indexed_vault') or 0),
            'indexed_total': int(base.get('indexed') or 0) + int(extra.get('indexed_ltm') or 0) + int(extra.get('indexed_vault') or 0),
            'attention': compute_memory_attention(memory_engine, force=True),
        }
    tables.delete_vector_rows('', cleanup_orphans=True)
    invalidate_attention_cache()
    return {
        'ok': bool(base.get('ok') and extra.get('ok')),
        'model_id': base.get('model_id') or extra.get('model_id') or '',
        'indexed_core': int(base.get('indexed') or 0),
        'indexed_ltm': int(extra.get('indexed_ltm') or 0),
        'indexed_vault': int(extra.get('indexed_vault') or 0),
        'indexed_total': int(base.get('indexed') or 0) + int(extra.get('indexed_ltm') or 0) + int(extra.get('indexed_vault') or 0),
        'total_active': int(base.get('total_active') or 0) + int(extra.get('total_ltm') or 0) + int(extra.get('total_vault') or 0),
        'error': extra.get('error') or base.get('error') or '',
        'attention': compute_memory_attention(memory_engine, force=True),
    }


def embed_item_async(memory_engine: Any, item_type: str, item_id: str, text: str) -> None:
    """Non-blocking background single-item vector upsert (never adds chat latency)."""
    if not item_id or not str(text or '').strip():
        return
    try:
        tables = memory_engine.get_memory_tables()
        eng = getattr(tables, 'embedding_engine', None)
        if eng is None or eng.active_model_id() == 'off':
            return
        if hasattr(eng, 'is_local_model_installed') and not eng.is_local_model_installed():
            return
        can_auto_load = hasattr(eng, 'should_wait_for_warmup') and bool(eng.should_wait_for_warmup())
        if not can_auto_load and hasattr(eng, 'is_loaded_for_active_tier') and not eng.is_loaded_for_active_tier():
            return
    except Exception:
        return

    def _job() -> None:
        # Block briefly on semaphore instead of dropping concurrent writes from the same turn
        if not _ASYNC_EMBED_SEM.acquire(timeout=30.0):
            return
        try:
            with tables._lock:
                tables._upsert_vector_locked(item_type, item_id, text, active=True)
                tables._conn.commit()
            invalidate_attention_cache()
        except Exception as exc:
            logger.debug('Async vector upsert failed (%s:%s): %s', item_type, item_id, exc)
        finally:
            _ASYNC_EMBED_SEM.release()

    threading.Thread(target=_job, name=f'vec-upsert-{item_type}', daemon=True).start()


def hook_async_embed_vault(memory_engine: Any, rel_path: str, text: str) -> None:
    if is_indexable_vault_path(rel_path):
        embed_item_async(memory_engine, 'vault', rel_path, build_vault_embed_text(rel_path, text))


def hook_async_embed_ltm(memory_engine: Any, mem_id: str, topic: str, l0: str, l1: str, keywords: str) -> None:
    embed_item_async(memory_engine, 'ltm', mem_id, build_ltm_embed_text(topic, l0, l1, keywords))


def compute_memory_attention(memory_engine: Any, *, force: bool = False) -> dict[str, Any]:
    """Compute cross-client `!` attention badge state for unvectorized / unorganized memories."""
    tables = memory_engine.get_memory_tables()
    cache_key = str(getattr(tables, 'db_path', 'mem'))
    now_m = time.monotonic()
    if not force:
        with _ATTENTION_CACHE_LOCK:
            hit = _ATTENTION_CACHE.get(cache_key)
            if hit is not None and (now_m - hit[0]) < 8.0:
                return dict(hit[1])

    eng = getattr(tables, 'embedding_engine', None)
    mid = eng.active_model_id() if eng is not None and hasattr(eng, 'active_model_id') else 'off'
    tier = eng.active_tier() if eng is not None and hasattr(eng, 'active_tier') else mid
    installed = eng.is_local_model_installed(tier) if eng is not None and hasattr(eng, 'is_local_model_installed') else True

    if tier == 'off' or mid == 'off':
        res = {
            'needs_attention': False,
            'unvectorized_count': 0,
            'pending_legacy_count': 0,
            'total_items': 0,
            'vectorized_count': 0,
            'active_tier': 'off',
            'active_model': 'off',
            'model_installed': True,
            'reason': '',
        }
        with _ATTENTION_CACHE_LOCK:
            _ATTENTION_CACHE[cache_key] = (now_m, res)
        return dict(res)

    now_ts = time.time()
    ltm_rows = _list_active_ltm_rows(memory_engine)
    vault_notes = _list_indexable_vault_notes(memory_engine)
    with tables._lock:
        fact_ids = {
            str(r['id'])
            for r in tables._conn.execute(
                "SELECT id FROM entity_facts WHERE status='active' AND (expires_at IS NULL OR expires_at > ?)",
                (now_ts,),
            ).fetchall()
        }
        ep_ids = {
            str(r['id'])
            for r in tables._conn.execute(
                "SELECT id FROM episodes WHERE rolled_up_into='' AND status='active'"
            ).fetchall()
        }
        vec_keys = {
            (str(r['item_type']), str(r['item_id']))
            for r in tables._conn.execute(
                'SELECT item_type, item_id FROM memory_vectors WHERE model_id=? AND active=1',
                (mid,),
            ).fetchall()
        }

    ltm_ids = {str(r['id']) for r in ltm_rows}
    vault_ids = {rel for rel, _ in vault_notes}

    miss_fact = sum(1 for fid in fact_ids if ('fact', fid) not in vec_keys)
    miss_ep = sum(1 for eid in ep_ids if ('episode', eid) not in vec_keys)
    miss_ltm = sum(1 for lid in ltm_ids if ('ltm', lid) not in vec_keys)
    miss_vault = sum(1 for vid in vault_ids if ('vault', vid) not in vec_keys)

    total_items = len(fact_ids) + len(ep_ids) + len(ltm_ids) + len(vault_ids)
    unvectorized = miss_fact + miss_ep + miss_ltm + miss_vault
    vectorized = max(0, total_items - unvectorized)
    pending_legacy = len(ltm_ids)

    # Small trickle of newly-written chat items (<=12 when library is already indexed):
    # silently self-heal in background instead of flashing false `!` badges after every chat turn.
    can_auto_heal = (
        installed
        and vectorized > 0
        and 0 < unvectorized <= 12
        and eng is not None
        and hasattr(eng, 'should_wait_for_warmup')
        and bool(eng.should_wait_for_warmup())
    )
    if can_auto_heal:
        def _heal() -> None:
            if not _ASYNC_EMBED_SEM.acquire(blocking=False):
                return
            try:
                reindex_all_vectors(memory_engine, batch_size=8)
            except Exception:
                pass
            finally:
                _ASYNC_EMBED_SEM.release()
        threading.Thread(target=_heal, name='vec-auto-heal', daemon=True).start()

    # Fresh zero-state vault (0 facts, 0 episodes, 0 ltm, only untouched seed/system templates) should not flash a yellow `!` badge
    has_user_memories = bool(fact_ids or ep_ids or ltm_ids)
    non_template_vault = False
    if not has_user_memories and vault_notes:
        from vault_manager import TEMPLATES
        auto_empty_paths = {'profile/memory_ledger.md', 'profile/pinned_memories.md'}
        non_template_vault = any(
            rel not in auto_empty_paths and (rel not in TEMPLATES or (txt.strip() != str(TEMPLATES.get(rel) or '').strip()))
            for rel, txt in vault_notes
        )
    is_fresh_empty_vault = (not has_user_memories) and (not non_template_vault) and (vectorized == 0)

    needs_attention = False if is_fresh_empty_vault else ((not installed) or (unvectorized > 0 and not can_auto_heal))
    reason = ''
    if not installed:
        reason = f'向量模型 {tier} 尚未下载，点击下载并同步全部记忆向量'
    elif unvectorized > 0:
        parts = []
        if miss_fact + miss_ep > 0:
            parts.append(f'{miss_fact + miss_ep} 条事实/情景')
        if miss_ltm > 0:
            parts.append(f'{miss_ltm} 条长期经验')
        if miss_vault > 0:
            parts.append(f'{miss_vault} 篇笔记')
        reason = f'当前模型 ({tier}) 尚有 {unvectorized} 条记忆待整理向量化（{"、".join(parts)}）'

    res = {
        'needs_attention': bool(needs_attention),
        'unvectorized_count': int(unvectorized),
        'pending_legacy_count': int(pending_legacy),
        'missing_breakdown': {
            'facts': int(miss_fact),
            'episodes': int(miss_ep),
            'ltm': int(miss_ltm),
            'vault': int(miss_vault),
        },
        'total_items': int(total_items),
        'vectorized_count': int(vectorized),
        'active_tier': tier,
        'active_model': mid,
        'model_installed': bool(installed),
        'reason': reason,
    }
    with _ATTENTION_CACHE_LOCK:
        _ATTENTION_CACHE[cache_key] = (now_m, res)
    return dict(res)
