"""Unified 4-Source Cross-Compaction Hybrid Recall Engine.

Combines:
1. LongTermMemory (`memories_v2`, full active scan — no 200-row cap)
2. Memory Vault Markdown notes (`notes/*.md`, `profile/*.md`, excluding noisy raw logs)
3. Archived historical messages & prior compact summaries (`messages_store`, excluding active window)
4. Entity-aware boosting (card digits, domains, task/post IDs, capitalized/proper nouns)
5. Context-aware query expansion for short / anaphoric follow-ups ("继续刚才那个", "之前那张卡呢")
6. RRF (Reciprocal Rank Fusion) across lexical BM25/2-gram + entity hits + optional cached embeddings.
"""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
import math
import re
import threading
import time
from typing import Any, Iterable

from core.long_term_memory import _extract_terms

_RECALL_EXECUTOR = ThreadPoolExecutor(max_workers=4, thread_name_prefix='recall')
_VAULT_CACHE_LOCK = threading.Lock()
_VAULT_FILE_CACHE: dict[tuple[str, str], tuple[float, int, str, str]] = {}
_VAULT_LIST_CACHE: dict[str, tuple[float, list[dict[str, Any]]]] = {}


def invalidate_recall_caches() -> None:
    """Clear in-process vault recall caches immediately after memory/note deletion."""
    with _VAULT_CACHE_LOCK:
        _VAULT_FILE_CACHE.clear()
        _VAULT_LIST_CACHE.clear()

_ANAPHORA_RE = re.compile(
    r'(?:刚才|之前|上次|前面|上面|那个|那张|那条|那份|这个|继续|接着|还记得|提过|说过|约好|定的|怎么说|进展)'
)
_ENTITY_RE = re.compile(
    r'(?:bb-\d+|ctx-[a-z0-9]+|[a-zA-Z0-9-]+\.(?:com|cn|org|net|io|ai|cc|dev|md|py|kt)\b|\b\d{4,6}\b|[A-Z][a-zA-Z0-9_+-]{2,24})'
)


def extract_entities(text: str) -> list[str]:
    seen: set[str] = set()
    out: list[str] = []
    for m in _ENTITY_RE.findall(text or ''):
        low = m.lower()
        if low in seen or low in ('http', 'https', 'true', 'false', 'none', 'null'):
            continue
        seen.add(low)
        out.append(m)
        if len(out) >= 12:
            break
    return out


def expand_recall_query(current_query: str, recent_turns: list[dict[str, Any]] | None = None) -> tuple[str, list[str]]:
    """Expand short/anaphoric user messages with terms/entities from the last 2-3 turns without polluting explicit topic queries."""
    q = (current_query or '').strip()
    entities = extract_entities(q)
    if not q:
        return '', []
    primary_terms = _extract_terms(q)
    has_anaphora = bool(_ANAPHORA_RE.search(q))
    # Only pull prior-turn context when the user explicitly uses anaphora ("那个/刚才/之前/怎么说") or has no concrete terms yet.
    need_expand = has_anaphora or (len(q) < 12 and not primary_terms and not entities)
    if not need_expand or not recent_turns:
        return q, entities

    ctx_snippets: list[str] = []
    for m in reversed(recent_turns[-6:]):
        if not isinstance(m, dict):
            continue
        role = str(m.get('role') or '')
        if role not in ('user', 'assistant'):
            continue
        raw_c = m.get('content')
        if isinstance(raw_c, list):
            txt = ' '.join(str(p.get('text') or '') for p in raw_c if isinstance(p, dict) and p.get('type') == 'text')
        else:
            txt = str(raw_c or m.get('text') or '')
        txt = txt.strip()
        if not txt or txt == q or '核心进展与上下文摘要' in txt or '<recalled_' in txt:
            continue
        ctx_snippets.append(txt[:260])
        if len(ctx_snippets) >= 3:
            break

    if not ctx_snippets:
        return q, entities
    joined_ctx = ' '.join(ctx_snippets)
    ctx_terms = _extract_terms(joined_ctx)[:6]
    ctx_ents = extract_entities(joined_ctx)
    merged_ents = list(dict.fromkeys([*entities, *ctx_ents]))[:12]
    extra = ' '.join(t for t in [*ctx_ents[:3], *ctx_terms[:4]] if t.lower() not in q.lower())
    expanded = f'{q} {extra}'.strip() if extra else q
    return expanded[:500], merged_ents


def _lexical_score(
    hay_lower: str,
    terms: list[str],
    entities: list[str],
    raw_query_lower: str,
    *,
    primary_terms: list[str] | None = None,
) -> float:
    if not hay_lower:
        return 0.0
    score = 0.0
    if raw_query_lower and len(raw_query_lower) >= 3 and raw_query_lower in hay_lower:
        score += 6.0
    p_set = {t.lower() for t in (primary_terms or ()) if t}
    hit_primary = 0
    hit_ctx = 0
    for t in terms:
        tl = t.lower()
        if tl in hay_lower:
            if not p_set or tl in p_set:
                hit_primary += 1
            else:
                hit_ctx += 1
    if hit_primary:
        denom = max(1.0, min(len(p_set) if p_set else len(terms), 6))
        score += hit_primary * 2.2 + (hit_primary / denom) * 3.0
    if hit_ctx:
        score += hit_ctx * 0.55
    hit_ents = sum(1 for e in entities if e.lower() in hay_lower)
    if hit_ents:
        score += hit_ents * 3.8
    return score


def _search_vault_notes(
    vault: Any,
    query: str,
    terms: list[str],
    entities: list[str],
    *,
    primary_terms: list[str] | None = None,
    limit: int = 4,
) -> list[dict[str, Any]]:
    if vault is None or not (terms or entities):
        return []
    q_low = query.strip().lower()
    scored: list[tuple[float, dict[str, Any]]] = []
    vault_root = str(getattr(vault, 'root', id(vault)))
    now_m = time.monotonic()
    files: list[dict[str, Any]] | None = None
    with _VAULT_CACHE_LOCK:
        cached_list = _VAULT_LIST_CACHE.get(vault_root)
        if cached_list is not None and (now_m - cached_list[0]) < 8.0:
            files = cached_list[1]
    if files is None:
        try:
            files = vault.files()
        except Exception:
            return []
        with _VAULT_CACHE_LOCK:
            _VAULT_LIST_CACHE[vault_root] = (now_m, files)
    for f in files:
        p = str(f.get('path') or '')
        if not p or p == 'INDEX.md' or p.startswith(('experiences/', 'timeline/', 'conversations/', 'skills/', '.migration_backups/', 'notes/compact_')):
            continue
        f_mtime = float(f.get('modified') or f.get('mtime') or f.get('updated_at') or 0.0)
        f_size = int(f.get('bytes') or f.get('size') or 0)
        cache_key = (vault_root, p)
        content = ''
        hay = ''
        with _VAULT_CACHE_LOCK:
            hit = _VAULT_FILE_CACHE.get(cache_key)
            if hit is not None and hit[0] == f_mtime and hit[1] == f_size:
                content, hay = hit[2], hit[3]
        if not content:
            try:
                content = vault.read(p)
            except Exception:
                continue
            if not content:
                continue
            hay = (p + '\n' + content[:24000]).lower()
            with _VAULT_CACHE_LOCK:
                if len(_VAULT_FILE_CACHE) > 2048:
                    _VAULT_FILE_CACHE.clear()
                _VAULT_FILE_CACHE[cache_key] = (f_mtime, f_size, content, hay)
        sc = _lexical_score(hay, terms, entities, q_low, primary_terms=primary_terms)
        if sc < 2.2:
            continue
        matched_lines: list[str] = []
        scan_terms = (primary_terms or terms)[:8]
        for ln in content.splitlines():
            ln_s = ln.strip()
            if not ln_s or ln_s.startswith('---'):
                continue
            ln_low = ln_s.lower()
            if any(e.lower() in ln_low for e in entities) or any(t.lower() in ln_low for t in scan_terms):
                matched_lines.append(ln_s[:180])
                if len(matched_lines) >= 4:
                    break
        excerpt = ' | '.join(matched_lines) if matched_lines else content.strip()[:260]
        from vault_manager import fmt_compact_ts
        v_day = fmt_compact_ts(f_mtime, include_time=False) if f_mtime > 0 else ''
        scored.append((sc, {
            'source_type': 'vault_note',
            'key': f'vault:{p}',
            'badge': f'笔记:{p} {v_day}'.strip(),
            'title': p,
            'body': excerpt[:380],
            'score': sc,
            'updated_at': f_mtime,
        }))
    scored.sort(key=lambda x: x[0], reverse=True)
    return [x[1] for x in scored[:limit]]


def _parse_timeline_line_ts(day_str: str, line: str) -> float:
    """Parse approximate epoch timestamp from a `timeline/YYYY-MM-DD.md` line (returns 0.0 if unknown)."""
    import datetime as _dt
    from vault_manager import TZ as _TZ
    m_iso = re.search(r'(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}(?::\d{2})?)', line)
    if m_iso:
        t_part = m_iso.group(2) if len(m_iso.group(2)) == 8 else (m_iso.group(2) + ':00')
        try:
            return _dt.datetime.fromisoformat(f'{m_iso.group(1)}T{t_part}').replace(tzinfo=_TZ).timestamp()
        except Exception:
            pass
    m_day = re.search(r'(\d{4}-\d{2}-\d{2})', day_str)
    m_hm = re.search(r'\b(\d{2}:\d{2}(?::\d{2})?)\b', line[:48])
    if m_day and m_hm:
        t_part = m_hm.group(1) if len(m_hm.group(1)) == 8 else (m_hm.group(1) + ':00')
        try:
            return _dt.datetime.fromisoformat(f'{m_day.group(1)}T{t_part}').replace(tzinfo=_TZ).timestamp()
        except Exception:
            pass
    return 0.0


def _search_timeline_notes(
    vault: Any,
    raw_query: str,
    primary_terms: list[str],
    entities: list[str],
    *,
    active_window_min_ts: float | None = None,
    recent_turns: list[dict[str, Any]] | None = None,
    limit: int = 2,
) -> list[dict[str, Any]]:
    """General-purpose recall over daily `timeline/*.md` (captures historical/edited conversations while strictly excluding current-window self-echo)."""
    if vault is None or not (primary_terms or entities):
        return []
    vault_root = str(getattr(vault, 'root', id(vault)))
    now_m = time.monotonic()
    files: list[dict[str, Any]] | None = None
    with _VAULT_CACHE_LOCK:
        cached_list = _VAULT_LIST_CACHE.get(vault_root)
        if cached_list is not None and (now_m - cached_list[0]) < 8.0:
            files = cached_list[1]
    if files is None:
        try:
            files = vault.files()
        except Exception:
            return []
        with _VAULT_CACHE_LOCK:
            _VAULT_LIST_CACHE[vault_root] = (now_m, files)
    tl_files = [
        f for f in files
        if str(f.get('path') or '').startswith('timeline/') and str(f.get('path') or '').endswith('.md')
    ]
    tl_files.sort(key=lambda x: str(x.get('path') or ''), reverse=True)
    tl_files = tl_files[:30]
    if not tl_files:
        return []

    q_low = raw_query.strip().lower()
    p_terms = [t.lower() for t in primary_terms if len(t.strip()) >= 2][:8]
    e_terms = [e.lower() for e in entities if len(e.strip()) >= 2][:6]
    if not p_terms and not e_terms:
        return []

    # Build recent active-turn text fingerprints so current/recent messages NEVER self-echo as "recalled memory" (BUG-2026-11-29-01)
    recent_norms: list[str] = []
    if len(q_low) >= 4:
        recent_norms.append(q_low)
    for m in (recent_turns or [])[-8:]:
        if not isinstance(m, dict):
            continue
        raw_c = m.get('content')
        if isinstance(raw_c, list):
            txt_m = ' '.join(str(p.get('text') or '') for p in raw_c if isinstance(p, dict) and p.get('type') == 'text')
        else:
            txt_m = str(raw_c or m.get('text') or '')
        t_clean = ' '.join(txt_m.split()).strip().lower()
        if len(t_clean) >= 6:
            recent_norms.append(t_clean[:120])

    # First pass: read cached timeline contents and measure document frequency for IDF rarity weighting
    loaded: list[tuple[str, str, str]] = []
    term_df: dict[str, int] = {t: 0 for t in p_terms}
    for f in tl_files:
        p = str(f.get('path') or '')
        f_mtime = float(f.get('modified') or f.get('mtime') or f.get('updated_at') or 0.0)
        f_size = int(f.get('bytes') or f.get('size') or 0)
        cache_key = (vault_root, p)
        content = ''
        hay = ''
        with _VAULT_CACHE_LOCK:
            hit = _VAULT_FILE_CACHE.get(cache_key)
            if hit is not None and hit[0] == f_mtime and hit[1] == f_size:
                content, hay = hit[2], hit[3]
        if not content:
            try:
                content = vault.read(p)
            except Exception:
                continue
            if not content:
                continue
            hay = content.lower()
            with _VAULT_CACHE_LOCK:
                if len(_VAULT_FILE_CACHE) > 2048:
                    _VAULT_FILE_CACHE.clear()
                _VAULT_FILE_CACHE[cache_key] = (f_mtime, f_size, content, hay)
        matched_any = False
        for t in p_terms:
            if t in hay:
                term_df[t] += 1
                matched_any = True
        if not matched_any and any(e in hay for e in e_terms):
            matched_any = True
        if matched_any:
            loaded.append((p, content, hay))

    scored: list[tuple[float, dict[str, Any]]] = []
    min_ts_cutoff = (float(active_window_min_ts) - 60.0) if (active_window_min_ts is not None and active_window_min_ts > 0) else 0.0
    for p, content, _hay in loaded:
        lines = content.splitlines()
        best_line_score = 0.0
        best_lines: list[tuple[float, str]] = []
        day_lbl = p.split('/')[-1].removesuffix('.md')
        for idx, raw_ln in enumerate(lines):
            ln_s = raw_ln.strip()
            if len(ln_s) < 6 or ln_s.startswith('---') or ln_s.startswith('# '):
                continue
            # Strictly exclude lines that fall inside the active conversation window or echo recent turns / current query
            if min_ts_cutoff > 0:
                ln_ts = _parse_timeline_line_ts(day_lbl, ln_s)
                if ln_ts > 0 and ln_ts >= min_ts_cutoff:
                    continue
            ln_low = ' '.join(ln_s.split()).lower()
            if any((rn in ln_low) or (len(ln_low) >= 8 and ln_low in rn) for rn in recent_norms):
                continue
            l_sc = 0.0
            if q_low and len(q_low) >= 3 and q_low in ln_low:
                l_sc += 8.0
            for t in p_terms:
                if t in ln_low:
                    df = max(1, term_df.get(t, 1))
                    l_sc += 2.5 + (5.0 / (1.0 + math.log1p(df)))
            for e in e_terms:
                if e in ln_low:
                    l_sc += 4.5
            if l_sc >= 3.2:
                ctx_parts = [ln_s[:220]]
                if idx + 1 < len(lines) and lines[idx + 1].strip() and not lines[idx + 1].strip().startswith('#'):
                    nxt_s = lines[idx + 1].strip()
                    nxt_low = ' '.join(nxt_s.split()).lower()
                    if not any(rn in nxt_low for rn in recent_norms):
                        ctx_parts.append(nxt_s[:140])
                best_lines.append((l_sc, ' '.join(ctx_parts)))
                if l_sc > best_line_score:
                    best_line_score = l_sc
        if not best_lines:
            continue
        best_lines.sort(key=lambda x: x[0], reverse=True)
        dedup_snippets: list[str] = []
        for _, sn in best_lines:
            if sn not in dedup_snippets:
                dedup_snippets.append(sn)
            if len(dedup_snippets) >= 2:
                break
        excerpt = ' | '.join(dedup_snippets)[:380]
        scored.append((best_line_score, {
            'source_type': 'timeline_note',
            'key': f'tl:{p}',
            'badge': f'实录:{day_lbl}',
            'title': p,
            'body': excerpt,
            'score': round(best_line_score, 3),
        }))
    scored.sort(key=lambda x: x[0], reverse=True)
    return [x[1] for x in scored[:limit]]


def _search_archived_messages(
    context_search: Any,
    query: str,
    terms: list[str],
    entities: list[str],
    *,
    primary_terms: list[str] | None = None,
    bot_id: str,
    exclude_msg_ids: Iterable[str] | None = None,
    active_window_min_ts: float | None = None,
    limit: int = 3,
) -> list[dict[str, Any]]:
    if context_search is None or not query.strip():
        return []
    excl_set = set(exclude_msg_ids or ())
    try:
        res = context_search.conversation_search(
            query=query,
            bot_id=bot_id,
            limit=max(limit + 6, 10),
            exclude_msg_ids=excl_set,
            vault=None,
        )
    except Exception:
        return []
    out: list[dict[str, Any]] = []
    q_low = query.strip().lower()
    p_set = [t.lower() for t in (primary_terms or ()) if t]
    for r in (res.get('results') or []):
        # Never recall deleted/rerolled/undone ghost messages whose timestamp falls inside the current active room window
        r_kind = str(r.get('kind') or 'chat')
        r_ts = float(r.get('created_at') or 0.0)
        if active_window_min_ts is not None and active_window_min_ts > 0 and r_ts >= active_window_min_ts and r_kind != 'compact_summary':
            continue
        mid = str(r.get('msg_id') or '')
        if mid and mid in excl_set and r_kind != 'compact_summary':
            continue
        txt = str(r.get('text') or '').strip()
        if not txt or len(txt) < 10:
            continue
        txt_low = txt.lower()
        # Require at least one primary term / entity hit when primary terms exist so unrelated context expansions never leak in
        if p_set and not any(t in txt_low for t in p_set) and not any(e.lower() in txt_low for e in entities):
            continue
        sc = float(r.get('score') or 0.0) + _lexical_score(txt_low, terms, entities, q_low, primary_terms=primary_terms) * 0.5
        if sc < 3.5:
            continue
        from vault_manager import fmt_compact_ts
        t_str = fmt_compact_ts(r.get('created_at') or r.get('time'), include_time=True) or str(r.get('time') or '')[:16]
        speaker = str(r.get('speaker') or r.get('role') or '')
        out.append({
            'source_type': 'archived_msg',
            'key': f"msg:{mid or len(out)}",
            'badge': f'历史:{t_str} {speaker}'.strip(),
            'title': txt.splitlines()[0][:90],
            'body': txt[:360],
            'score': sc,
        })
        if len(out) >= limit:
            break
    return out


_TRIVIAL_ACK_RE = re.compile(
    r'^(?:好|好的|好呀|好哒|嗯|嗯嗯|行|行吧|可以|收到|明白|了解|知道了|谢谢|感谢|快点|继续|接着|ok|okay|yes|yep|no|nope|thx|thanks|1|2|3|[。，！？、!?.~～\s]+)+$',
    re.IGNORECASE,
)


def unified_cross_compaction_recall(
    *,
    query: str,
    recent_turns: list[dict[str, Any]] | None = None,
    ltm: Any = None,
    vault: Any = None,
    context_search: Any = None,
    memory_tables: Any = None,
    bot_id: str = 'companion',
    exclude_msg_ids: Iterable[str] | None = None,
    active_window_min_ts: float | None = None,
    limit: int = 5,
    max_chars: int = 2400,
) -> list[dict[str, Any]]:
    """Run multi-source hybrid recall with query expansion, 0ms cold-start guard, and RRF fusion."""
    raw_q = (query or '').strip()
    if not raw_q or (len(raw_q) <= 10 and _TRIVIAL_ACK_RE.fullmatch(raw_q) and not _ANAPHORA_RE.search(raw_q)):
        return []
    primary_terms = _extract_terms(raw_q)
    expanded_q, entities = expand_recall_query(raw_q, recent_turns)
    if not expanded_q or len(expanded_q) < 2:
        return []
    terms = _extract_terms(expanded_q)
    if not terms and not entities:
        return []

    lists_for_rrf: list[list[dict[str, Any]]] = []
    shared_q_vec: bytes | None = None
    eng_ref = getattr(memory_tables, 'embedding_engine', None) if memory_tables is not None else None
    non_blocking_q = not (
        eng_ref is not None
        and hasattr(eng_ref, 'should_wait_for_warmup')
        and bool(eng_ref.should_wait_for_warmup())
    )
    if memory_tables is not None and hasattr(memory_tables, 'embed_query_fast'):
        try:
            shared_q_vec = memory_tables.embed_query_fast(expanded_q, non_blocking_warmup=non_blocking_q)
        except Exception:
            shared_q_vec = None

    def _run_memory_tables() -> list[list[dict[str, Any]]]:
        if memory_tables is None:
            return []
        sub_lists: list[list[dict[str, Any]]] = []
        try:
            from core.memory_ssot import expand_slot_query
            slot_q = expand_slot_query(expanded_q)
            fact_hits = memory_tables.query_facts(
                query=slot_q, limit=max(limit, 6), query_vec=shared_q_vec, non_blocking_warmup=non_blocking_q,
            )
            from vault_manager import fmt_compact_ts
            norm_facts: list[dict[str, Any]] = []
            for f in fact_hits:
                f_ts = float(f.get('updated_at') or f.get('created_at') or 0.0)
                ft = fmt_compact_ts(f_ts, include_time=False) if f_ts > 0 else ''
                ft_s = f' {ft}' if ft else ''
                norm_facts.append({
                    'source_type': 'entity_fact',
                    'key': f"ef:{f.get('id')}",
                    'badge': f"现行事实:{f.get('entity', '')}{ft_s}",
                    'title': f"{f.get('entity', '')} · {f.get('attr', '')}",
                    'body': str(f.get('value') or '')[:380],
                    'score': float(f.get('score') or 0.0),
                    'updated_at': f_ts,
                    'ttl_type': str(f.get('ttl_type') or 'stateful'),
                    'search_cues': str(f.get('search_cues') or ''),
                })
            if norm_facts:
                sub_lists.append(norm_facts)
                if hasattr(memory_tables, 'query_relations'):
                    rel_seeds = list(dict.fromkeys([
                        *(str(f.get('entity') or '') for f in fact_hits[:5]),
                        *entities[:5],
                    ]))
                    rels = memory_tables.query_relations(rel_seeds, limit=5)
                    if rels:
                        rel_lines = [f"{r['src']} -[{r['relation']}]-> {r['dst']}" for r in rels]
                        sub_lists.append([{
                            'source_type': 'entity_relation',
                            'key': 'er:graph',
                            'badge': '实体关联',
                            'title': '关联关系 (1-hop)',
                            'body': '；'.join(rel_lines)[:340],
                            'score': 4.0,
                        }])
            ep_hits = memory_tables.query_episodes(
                expanded_q, bot_id=bot_id, limit=3, query_vec=shared_q_vec, non_blocking_warmup=non_blocking_q,
            )
            norm_eps: list[dict[str, Any]] = []
            for ep in ep_hits:
                ctx_n = f' (ctx_id="{ep["ctx_id"]}")' if ep.get('ctx_id') else ''
                ep_ts = float(ep.get('occurred_at') or ep.get('created_at') or 0.0)
                ept = fmt_compact_ts(ep_ts, include_time=False) if ep_ts > 0 else ''
                norm_eps.append({
                    'source_type': 'episode',
                    'key': f"ep:{ep.get('id')}",
                    'badge': f'情景:{ept}' if ept else '情景',
                    'title': f"{ep.get('title', '')}{ctx_n}",
                    'body': str(ep.get('summary') or '')[:340],
                    'score': float(ep.get('score') or 0.0),
                    'updated_at': ep_ts,
                })
            if norm_eps:
                sub_lists.append(norm_eps)
        except Exception:
            pass
        return sub_lists

    def _run_ltm() -> list[list[dict[str, Any]]]:
        if ltm is None:
            return []
        from vault_manager import fmt_compact_ts
        # SSOT rule: when `entity_facts` (`memory_tables`) is active, skip legacy `memories_v2` `fact` rows
        # so obsolete facts in the retired table never outrank canonical `entity_facts`.
        skip_legacy_facts = memory_tables is not None
        out_lists: list[list[dict[str, Any]]] = []
        try:
            ltm_hits = ltm.recall(expanded_q, bot_id=bot_id, limit=max(limit, 6), max_chars=max_chars)
            norm_ltm: list[dict[str, Any]] = []
            for it in ltm_hits:
                if skip_legacy_facts and str(it.get('kind') or '').lower() == 'fact':
                    continue
                ctx_note = f' (原文 ctx_id="{it["l2_ctx_id"]}")' if it.get('l2_ctx_id') else ''
                url_note = (' | URL: ' + ', '.join(it.get('source_urls', [])[:2])) if it.get('source_urls') else ''
                it_ts = float(it.get('updated_at') or it.get('created_at') or 0.0)
                it_day = fmt_compact_ts(it_ts, include_time=False) if it_ts > 0 else ''
                norm_ltm.append({
                    'source_type': 'ltm',
                    'key': f"ltm:{it.get('id')}",
                    'badge': f"{it.get('kind', 'experience')}:{it.get('outcome', 'success')} {it_day}".strip(),
                    'title': f"{it.get('l0_summary', '')}{ctx_note}{url_note}",
                    'body': str(it.get('l1_overview') or '')[:380],
                    'score': float(it.get('score') or 0.0),
                    'ctx_id': str(it.get('l2_ctx_id') or ''),
                    'updated_at': it_ts,
                })
            if norm_ltm:
                out_lists.append(norm_ltm)
            # Semantic vector recall over `memories_v2` reusing the single turn `shared_q_vec` (0 extra inference)
            if shared_q_vec and memory_tables is not None:
                from core.memory_vector_sync import search_typed_vectors
                vec_hits = search_typed_vectors(memory_tables, 'ltm', shared_q_vec, limit=max(limit, 8))
                if vec_hits:
                    ids = [iid for iid, _ in vec_hits]
                    sim_by_id = dict(vec_hits)
                    conn = ltm._connect()
                    try:
                        ph = ','.join('?' for _ in ids)
                        rows = conn.execute(
                            f'SELECT * FROM memories_v2 WHERE valid_until IS NULL AND id IN ({ph}) AND (bot_id=? OR bot_id="all" OR ?="")',
                            [*ids, bot_id, bot_id],
                        ).fetchall()
                    finally:
                        conn.close()
                    by_id = {str(r['id']): dict(r) for r in rows}
                    vec_ltm: list[dict[str, Any]] = []
                    for iid in ids:
                        r = by_id.get(iid)
                        if not r:
                            continue
                        if skip_legacy_facts and str(r.get('kind') or '').lower() == 'fact':
                            continue
                        ctx_note = f' (原文 ctx_id="{r["l2_ctx_id"]}")' if r.get('l2_ctx_id') else ''
                        r_ts = float(r.get('updated_at') or r.get('created_at') or 0.0)
                        r_day = fmt_compact_ts(r_ts, include_time=False) if r_ts > 0 else ''
                        vec_ltm.append({
                            'source_type': 'ltm',
                            'key': f"ltm:{iid}",
                            'badge': f"{r.get('kind', 'experience')}:{r.get('outcome', 'success')} {r_day}".strip(),
                            'title': f"{r.get('l0_summary', '')}{ctx_note}",
                            'body': str(r.get('l1_overview') or '')[:380],
                            'score': round(sim_by_id.get(iid, 0.0) * 10.0, 3),
                            'ctx_id': str(r.get('l2_ctx_id') or ''),
                            'updated_at': r_ts,
                        })
                    if vec_ltm:
                        out_lists.append(vec_ltm)
        except Exception:
            pass
        return out_lists

    def _run_vault_hybrid() -> list[list[dict[str, Any]]]:
        out_v: list[list[dict[str, Any]]] = []
        lex_v = _search_vault_notes(vault, raw_q, terms, entities, primary_terms=primary_terms, limit=4)
        if lex_v:
            out_v.append(lex_v)
        tl_v = _search_timeline_notes(
            vault, raw_q, primary_terms or terms, entities,
            active_window_min_ts=active_window_min_ts, recent_turns=recent_turns, limit=2,
        )
        if tl_v:
            out_v.append(tl_v)
        if shared_q_vec and memory_tables is not None and vault is not None:
            try:
                from core.memory_vector_sync import search_typed_vectors
                v_hits = search_typed_vectors(memory_tables, 'vault', shared_q_vec, limit=4)
                from vault_manager import fmt_compact_ts
                vec_v: list[dict[str, Any]] = []
                for rel, sim in v_hits:
                    content = vault.read(rel)
                    if not content:
                        continue
                    v_mtime = 0.0
                    try:
                        vp = getattr(vault, 'root', None)
                        if vp is not None and (vp / rel).exists():
                            v_mtime = float((vp / rel).stat().st_mtime)
                    except Exception:
                        v_mtime = 0.0
                    v_day = fmt_compact_ts(v_mtime, include_time=False) if v_mtime > 0 else ''
                    lines = [ln.strip() for ln in content.splitlines() if ln.strip() and not ln.strip().startswith('---')]
                    excerpt = ' | '.join(lines[:4])[:380]
                    vec_v.append({
                        'source_type': 'vault_note',
                        'key': f'vault:{rel}',
                        'badge': f'笔记:{rel} {v_day}'.strip(),
                        'title': rel,
                        'body': excerpt,
                        'score': round(sim * 10.0, 3),
                        'updated_at': v_mtime,
                    })
                if vec_v:
                    out_v.append(vec_v)
            except Exception:
                pass
        return out_v

    fut_mt = _RECALL_EXECUTOR.submit(_run_memory_tables) if memory_tables is not None else None
    fut_ltm = _RECALL_EXECUTOR.submit(_run_ltm) if ltm is not None else None
    fut_vault = _RECALL_EXECUTOR.submit(_run_vault_hybrid) if vault is not None else None
    arch_query = raw_q if (primary_terms or extract_entities(raw_q)) else expanded_q
    fut_arch = _RECALL_EXECUTOR.submit(
        _search_archived_messages, context_search, arch_query, terms, entities,
        primary_terms=primary_terms, bot_id=bot_id, exclude_msg_ids=exclude_msg_ids, active_window_min_ts=active_window_min_ts, limit=4,
    ) if context_search is not None else None

    if fut_mt is not None:
        try:
            lists_for_rrf.extend(fut_mt.result(timeout=3.0))
        except Exception:
            pass
    if fut_ltm is not None:
        try:
            res_ltm = fut_ltm.result(timeout=3.0)
            if res_ltm:
                lists_for_rrf.extend(res_ltm)
        except Exception:
            pass
    if fut_vault is not None:
        try:
            res_v = fut_vault.result(timeout=2.5)
            if res_v:
                lists_for_rrf.extend(res_v)
        except Exception:
            pass
    if fut_arch is not None:
        try:
            res_a = fut_arch.result(timeout=2.5)
            if res_a:
                lists_for_rrf.append(res_a)
        except Exception:
            pass

    if not lists_for_rrf:
        return []

    # RRF fusion with light source-priority weighting + primary-term lexical relevance boost
    k_rrf = 30.0
    src_weight = {
        'entity_fact': 1.45, 'entity_relation': 1.28, 'ltm': 1.25,
        'episode': 1.20, 'vault_note': 1.15, 'archived_msg': 1.05, 'timeline_note': 0.85,
    }
    p_low = [t.lower() for t in primary_terms if len(t.strip()) >= 2]
    e_low = [e.lower() for e in entities if len(e.strip()) >= 2]
    fused: dict[str, tuple[float, dict[str, Any]]] = {}
    now_ts = time.time()
    for rank_list in lists_for_rrf:
        for rank_idx, item in enumerate(rank_list, 1):
            w = src_weight.get(item['source_type'], 1.0)
            rrf_sc = w / (k_rrf + rank_idx) + min(0.05, float(item.get('score') or 0.0) * 0.002)
            # Mild recency bonus for fresh state/notes so newer decisions naturally win ties over stale entries
            it_ts = float(item.get('updated_at') or 0.0)
            if it_ts > 0 and str(item.get('ttl_type') or '') != 'permanent':
                age_days = max(0.0, (now_ts - it_ts) / 86400.0)
                if age_days <= 3.0:
                    rrf_sc += 0.014 * (1.0 - age_days / 3.0)
            # Strongly reward items that literally match the user's explicit primary terms/entities over vague semantic noise
            if p_low or e_low:
                hay_it = (str(item.get('title') or '') + ' ' + str(item.get('body') or '') + ' ' + str(item.get('search_cues') or '')).lower()
                p_hits = sum(1 for t in p_low if t in hay_it) + sum(2 for e in e_low if e in hay_it)
                if p_hits > 0:
                    rrf_sc += min(0.06, p_hits * 0.018)
                elif item['source_type'] in ('entity_fact', 'episode', 'ltm', 'vault_note'):
                    rrf_sc *= 0.65
            key = item['key']
            prev = fused.get(key)
            if prev is None:
                fused[key] = (rrf_sc, item)
            else:
                fused[key] = (prev[0] + rrf_sc, prev[1])

    ranked = sorted(fused.values(), key=lambda x: x[0], reverse=True)
    picked: list[dict[str, Any]] = []
    used = 0
    tl_picked = 0
    for rrf_sc, item in ranked:
        if len(picked) >= limit:
            break
        if item.get('source_type') == 'timeline_note':
            if tl_picked >= 2:
                continue
            tl_picked += 1
        est = len(item['title']) + len(item['body']) + 60
        if picked and used + est > max_chars:
            break
        used += est
        picked.append({**item, 'rrf_score': round(rrf_sc, 5)})
    return picked


def format_unified_recall_block(items: list[dict[str, Any]]) -> str:
    if not items:
        return ''
    live_facts = [it for it in items if it.get('source_type') in ('entity_fact', 'entity_relation')]
    hist_refs = [it for it in items if it.get('source_type') not in ('entity_fact', 'entity_relation')]
    lines = [
        '<recalled_memory hint="本轮分层召回（每条均标更新日期）：①「现行事实与状态」来自唯一真相表 entity_facts；②「历史经验与档案线索」仅供参考，涉及当前行程/配置/金额以最新日期或终局档案为准。若发现已过时旧事实，请调 memory(op=\'supersede\', id=\'...\', reason=\'...\') 非破坏性作废留档；纯垃圾噪音可调 memory(op=\'delete_vector\', id=\'...\') 永久删除。">'
    ]
    idx = 0
    if live_facts:
        lines.append('### 📌 现行事实与状态')
        for it in live_facts:
            idx += 1
            key_tag = f" (id={it['key']})" if it.get('key') and it.get('key') != 'er:graph' else ''
            lines.append(f"{idx}. [{it['badge']}]{key_tag} **{it['title']}**")
            if it.get('body'):
                lines.append(f"   {it['body']}")
    if hist_refs:
        lines.append('### 📚 历史经验与档案线索（请核对日期）')
        for it in hist_refs:
            idx += 1
            key_tag = f" (id={it['key']})" if it.get('key') and it.get('key') != 'er:graph' else ''
            lines.append(f"{idx}. [{it['badge']}]{key_tag} **{it['title']}**")
            if it.get('body'):
                lines.append(f"   {it['body']}")
    lines.append('</recalled_memory>')
    return '\n'.join(lines)
