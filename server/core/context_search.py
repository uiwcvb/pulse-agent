"""SQLite FTS5 Context & Recall Search Engine (Letta Recall + mksglu/context-mode Architecture).

Provides:
1. `conversation_search`: Cross-room & in-room historical message + tool-trace search (FTS5 BM25 + CJK hybrid).
2. `ctx_search` & `maybe_offload_tool_output`: Automatically indexes bulky tool outputs (>12K chars) and 200K compaction
   archives into SQLite FTS5 chunks so the active 200K context window stays high-signal and 100% prefix-cacheable.
3. `blackboard`: Persistent multi-agent shared key-value blackboard for zero-truncation data handoff between agents.
"""
from __future__ import annotations

import json
import math
import re
import secrets
import sqlite3
import threading
import time
from pathlib import Path
from typing import Any


class ContextSearchEngine:
    OFFLOAD_THRESHOLD_CHARS = 12_000
    UI_WORKSPACE_OFFLOAD_THRESHOLD_CHARS = 8_000
    CHUNK_SIZE_CHARS = 1_200
    MAX_TRANSIENT_TOOL_CONTEXTS = 50
    TRANSIENT_TOOL_TTL_SECONDS = 48 * 3600
    MAX_ARCHIVE_CONTEXTS = 100
    ARCHIVE_TTL_SECONDS = 90 * 86400
    MAX_MESSAGES_STORE = 1500
    BLACKBOARD_TTL_SECONDS = 14 * 86400

    def __init__(self, db_path: Path):
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._indexed_msg_ids: set[str] = set()
        self._fts5_available = False
        self._write_ops_since_prune = 0
        self._last_prune_ts = 0.0
        self._init_db()
        try:
            self.prune_and_optimize(force_vacuum=False)
        except Exception:
            pass

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), timeout=10.0, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        conn.execute('PRAGMA journal_mode=WAL;')
        conn.execute('PRAGMA synchronous=NORMAL;')
        conn.execute('PRAGMA busy_timeout=10000;')
        return conn

    def close(self) -> None:
        return None

    def __del__(self) -> None:
        return None

    def _init_db(self) -> None:
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS messages_store (
                        msg_id TEXT PRIMARY KEY,
                        bot_id TEXT NOT NULL,
                        speaker TEXT NOT NULL,
                        role TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        text TEXT NOT NULL,
                        trace_text TEXT NOT NULL,
                        created_at REAL NOT NULL
                    )
                    """
                )
                conn.execute('CREATE INDEX IF NOT EXISTS idx_messages_bot_time ON messages_store(bot_id, created_at DESC)')
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS tool_contexts (
                        ctx_id TEXT PRIMARY KEY,
                        bot_id TEXT NOT NULL,
                        tool_name TEXT NOT NULL,
                        args_json TEXT NOT NULL,
                        full_text TEXT NOT NULL,
                        total_chars INTEGER NOT NULL,
                        created_at REAL NOT NULL
                    )
                    """
                )
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS tool_chunks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        ctx_id TEXT NOT NULL,
                        chunk_idx INTEGER NOT NULL,
                        tool_name TEXT NOT NULL,
                        header TEXT NOT NULL,
                        content TEXT NOT NULL,
                        created_at REAL NOT NULL
                    )
                    """
                )
                conn.execute('CREATE INDEX IF NOT EXISTS idx_chunks_ctx ON tool_chunks(ctx_id, chunk_idx)')
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS blackboard (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL,
                        author_bot TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        updated_at REAL NOT NULL
                    )
                    """
                )
                try:
                    conn.execute(
                        """
                        CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING fts5(
                            msg_id UNINDEXED,
                            bot_id,
                            speaker,
                            text,
                            trace_text,
                            tokenize='unicode61'
                        )
                        """
                    )
                    conn.execute(
                        """
                        CREATE VIRTUAL TABLE IF NOT EXISTS tool_chunks_fts USING fts5(
                            ctx_id UNINDEXED,
                            chunk_idx UNINDEXED,
                            tool_name,
                            header,
                            content,
                            tokenize='unicode61'
                        )
                        """
                    )
                    self._fts5_available = True
                except sqlite3.OperationalError:
                    self._fts5_available = False

                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS suppressed_messages (
                        msg_id TEXT PRIMARY KEY,
                        deleted_at REAL NOT NULL
                    )
                    """
                )
                cur = conn.execute('SELECT msg_id FROM messages_store')
                sup = conn.execute('SELECT msg_id FROM suppressed_messages')
                self._indexed_msg_ids = {str(r['msg_id']) for r in cur.fetchall()} | {str(r['msg_id']) for r in sup.fetchall()}
                conn.commit()
            finally:
                conn.close()

    @staticmethod
    def _summarize_trace(trace: list[dict] | None) -> str:
        if not trace or not isinstance(trace, list):
            return ''
        parts: list[str] = []
        for step in trace[:16]:
            if not isinstance(step, dict):
                continue
            t_name = str(step.get('tool') or '')
            args = step.get('arguments') or {}
            res = step.get('result')
            args_s = json.dumps(args, ensure_ascii=False)[:240]
            res_s = json.dumps(res, ensure_ascii=False)[:600] if res is not None else ''
            parts.append(f"[{t_name}({args_s})] -> {res_s}")
        return '\n'.join(parts)

    def sync_store_messages(self, messages: list[dict]) -> int:
        new_items = [m for m in messages if isinstance(m, dict) and m.get('id') and str(m['id']) not in self._indexed_msg_ids]
        if not new_items:
            return 0
        with self._lock:
            conn = self._connect()
            try:
                for m in new_items:
                    mid = str(m['id'])
                    bot_id = str(m.get('bot_id') or 'companion')
                    speaker = str(m.get('from_bot_name') or ('用户' if m.get('role') == 'user' else bot_id))
                    role = str(m.get('role') or 'assistant')
                    kind = str(m.get('kind') or 'chat')
                    text = str(m.get('text') or '')
                    trace_text = self._summarize_trace(m.get('trace'))
                    created_at = float(m.get('created_at') or time.time())
                    conn.execute(
                        """
                        INSERT OR REPLACE INTO messages_store(msg_id, bot_id, speaker, role, kind, text, trace_text, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        (mid, bot_id, speaker, role, kind, text, trace_text, created_at),
                    )
                    if self._fts5_available:
                        conn.execute('DELETE FROM messages_fts WHERE msg_id = ?', (mid,))
                        conn.execute(
                            'INSERT INTO messages_fts(msg_id, bot_id, speaker, text, trace_text) VALUES (?, ?, ?, ?, ?)',
                            (mid, bot_id, speaker, text, trace_text),
                        )
                    self._indexed_msg_ids.add(mid)
                conn.commit()
                return len(new_items)
            finally:
                conn.close()

    def index_message(self, m: dict) -> None:
        if not isinstance(m, dict) or not m.get('id'):
            return
        self.sync_store_messages([m])

    def upsert_message_force(self, m: dict) -> None:
        """Force-update an existing message in `messages_store` / `messages_fts` (e.g. after edit, variant switch, or /redo)."""
        if not isinstance(m, dict) or not m.get('id'):
            return
        mid = str(m['id'])
        bot_id = str(m.get('bot_id') or 'companion')
        speaker = str(m.get('from_bot_name') or ('用户' if m.get('role') == 'user' else bot_id))
        role = str(m.get('role') or 'assistant')
        kind = str(m.get('kind') or 'chat')
        text = str(m.get('text') or '')
        trace_text = self._summarize_trace(m.get('trace'))
        created_at = float(m.get('created_at') or time.time())
        with self._lock:
            conn = self._connect()
            try:
                conn.execute('DELETE FROM suppressed_messages WHERE msg_id = ?', (mid,))
                conn.execute(
                    """
                    INSERT OR REPLACE INTO messages_store(msg_id, bot_id, speaker, role, kind, text, trace_text, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (mid, bot_id, speaker, role, kind, text, trace_text, created_at),
                )
                if self._fts5_available:
                    conn.execute('DELETE FROM messages_fts WHERE msg_id = ?', (mid,))
                    conn.execute(
                        'INSERT INTO messages_fts(msg_id, bot_id, speaker, text, trace_text) VALUES (?, ?, ?, ?, ?)',
                        (mid, bot_id, speaker, text, trace_text),
                    )
                self._indexed_msg_ids.add(mid)
                conn.commit()
            finally:
                conn.close()

    def delete_archived_message(
        self,
        msg_id: str = '',
        *,
        msg_ids: list[str] | tuple[str, ...] | set[str] | None = None,
        keyword: str = '',
        limit: int = 10,
    ) -> dict[str, Any]:
        """Remove deleted/noisy archived message(s) from recall index & suppress automatic re-indexing."""
        target_ids: list[str] = []
        if msg_id:
            s = str(msg_id).strip()
            if s.startswith('msg:'):
                s = s[4:].strip()
            if s:
                target_ids.append(s)
        for raw_i in (msg_ids or ()):
            s = str(raw_i or '').strip()
            if s.startswith('msg:'):
                s = s[4:].strip()
            if s and s not in target_ids:
                target_ids.append(s)
        kw = str(keyword or '').strip()
        if not target_ids and not kw:
            return {'ok': False, 'deleted': 0, 'deleted_ids': [], 'error': '需要提供 msg_id 或 keyword'}
        cap = max(1, min(50, int(limit or 10)))
        now = time.time()
        deleted_ids: list[str] = []
        deleted_previews: list[str] = []
        with self._lock:
            conn = self._connect()
            try:
                if target_ids:
                    placeholders = ','.join('?' for _ in target_ids)
                    rows = conn.execute(
                        f'SELECT msg_id, text FROM messages_store WHERE msg_id IN ({placeholders})',
                        target_ids,
                    ).fetchall()
                    # Always suppress requested IDs even if not yet flushed to messages_store
                    for tid in target_ids:
                        conn.execute(
                            'INSERT OR REPLACE INTO suppressed_messages(msg_id, deleted_at) VALUES (?, ?)',
                            (tid, now),
                        )
                        self._indexed_msg_ids.add(tid)
                else:
                    pat = f'%{kw}%'
                    rows = conn.execute(
                        'SELECT msg_id, text FROM messages_store WHERE text LIKE ? OR trace_text LIKE ? ORDER BY created_at DESC LIMIT ?',
                        (pat, pat, cap),
                    ).fetchall()
                for r in rows:
                    rid = str(r['msg_id'])
                    conn.execute('DELETE FROM messages_store WHERE msg_id = ?', (rid,))
                    if self._fts5_available:
                        conn.execute('DELETE FROM messages_fts WHERE msg_id = ?', (rid,))
                    conn.execute(
                        'INSERT OR REPLACE INTO suppressed_messages(msg_id, deleted_at) VALUES (?, ?)',
                        (rid, now),
                    )
                    self._indexed_msg_ids.add(rid)
                    deleted_ids.append(rid)
                    deleted_previews.append(str(r['text'] or '')[:100])
                if deleted_ids or target_ids:
                    conn.commit()
            finally:
                conn.close()
        return {
            'ok': len(deleted_ids) > 0,
            'deleted': len(deleted_ids),
            'deleted_ids': deleted_ids,
            'deleted_previews': deleted_previews,
        }

    @staticmethod
    def _extract_query_terms(query: str) -> list[str]:
        q = (query or '').strip()
        if not q:
            return []
        terms = [t.strip() for t in re.split(r'[\s,，。；;、|？！?!：:]+', q) if t.strip()]
        # Split mixed CJK / English tokens and extract CJK sliding bigrams/trigrams for high Chinese recall
        extra: list[str] = []
        stop_chars = set('的了是在有和与或把被让给向从到对为着过吗呢吧啊呀哦哈嘛什么怎么哪里哪个多少')
        for t in terms:
            for sub in re.findall(r'[a-zA-Z0-9_.-]{2,}|[\u4e00-\u9fff]{2,8}', t):
                if sub not in terms and sub not in extra:
                    extra.append(sub)
                if '\u4e00' <= sub[0] <= '\u9fff' and len(sub) > 2:
                    cleaned_cjk = ''.join(ch for ch in sub if ch not in stop_chars)
                    if len(cleaned_cjk) >= 2 and cleaned_cjk not in terms and cleaned_cjk not in extra:
                        extra.append(cleaned_cjk)
                    for i in range(len(sub) - 1):
                        bg = sub[i:i + 2]
                        if not any(ch in stop_chars for ch in bg) and bg not in terms and bg not in extra:
                            extra.append(bg)
        return (terms + extra)[:12]

    def conversation_search(
        self,
        query: str,
        bot_id: str = 'all',
        limit: int = 10,
        exclude_msg_ids: set[str] | None = None,
        vault=None,
    ) -> dict:
        """
        Searches historical/archived conversations (pre-200K compacted messages, past summaries,
        memory_vault timeline/notes, and cross-room bot records).
        Automatically excludes messages already in the current bot's active 200K context (`exclude_msg_ids`)
        unless searching other bots' rooms or `compact_summary` items.
        """
        terms = self._extract_query_terms(query)
        limit = max(1, min(30, int(limit or 10)))
        bot_filter = (bot_id or 'all').strip()
        excl = exclude_msg_ids or set()
        scored: dict[str, tuple[float, dict]] = {}
        if not terms:
            return {
                'ok': False,
                'query': query,
                'bot_id': bot_filter,
                'count': 0,
                'results': [],
                'error': '检索词 query 不能为空（请提供具体的搜索关键词）',
            }

        with self._lock:
            conn = self._connect()
            try:

                # 1. FTS5 search if available
                if self._fts5_available:
                    safe_fts_terms = [re.sub(r'["\'()*^:\-+]', ' ', t).strip() for t in terms if re.sub(r'["\'()*^:\-+]', ' ', t).strip()]
                    if safe_fts_terms:
                        fts_expr = ' OR '.join(f'"{t}"' for t in safe_fts_terms[:6])
                        try:
                            sql = """
                                SELECT m.*, bm25(messages_fts) AS rank_score
                                FROM messages_fts f
                                JOIN messages_store m ON m.msg_id = f.msg_id
                                WHERE messages_fts MATCH ?
                            """
                            params = [fts_expr]
                            if bot_filter and bot_filter != 'all':
                                sql += ' AND m.bot_id = ?'
                                params.append(bot_filter)
                            sql += ' ORDER BY rank_score ASC, m.created_at DESC LIMIT ?'
                            params.append(limit * 4)
                            for r in conn.execute(sql, params).fetchall():
                                mid = str(r['msg_id'])
                                if mid in excl and str(r['kind']) != 'compact_summary':
                                    continue
                                base_score = 10.0 - float(r['rank_score'] or 0.0)
                                if str(r['kind']) == 'compact_summary':
                                    base_score += 5.0
                                scored[mid] = (base_score, dict(r))
                        except sqlite3.Error:
                            pass

                # 2. Per-term bounded CJK/substring scan with IDF rarity weighting so common terms never starve rare exact keywords (BUG-2026-11-28-03)
                per_term_lim = max(12, limit * 2)
                seen_scan: dict[str, dict] = {}
                term_df: dict[str, int] = {}
                for t in terms[:6]:
                    pat = f'%{t}%'
                    if bot_filter and bot_filter != 'all':
                        sql = 'SELECT * FROM messages_store WHERE bot_id = ? AND (text LIKE ? OR trace_text LIKE ? OR speaker LIKE ?) ORDER BY created_at DESC LIMIT ?'
                        t_params: list[Any] = [bot_filter, pat, pat, pat, per_term_lim]
                    else:
                        sql = 'SELECT * FROM messages_store WHERE (text LIKE ? OR trace_text LIKE ? OR speaker LIKE ?) ORDER BY created_at DESC LIMIT ?'
                        t_params = [pat, pat, pat, per_term_lim]
                    t_rows = conn.execute(sql, t_params).fetchall()
                    term_df[t.lower()] = len(t_rows)
                    for r in t_rows:
                        mid = str(r['msg_id'])
                        if mid in excl and str(r['kind']) != 'compact_summary':
                            continue
                        if mid not in seen_scan:
                            seen_scan[mid] = dict(r)
                for mid, row_d in seen_scan.items():
                    hay = (row_d.get('text', '') + '\n' + row_d.get('trace_text', '')).lower()
                    hit_score = 0.0
                    for t in terms:
                        tl = t.lower()
                        if tl in hay:
                            df = max(1, int(term_df.get(tl, 1)))
                            hit_score += 4.0 + (6.0 / (1.0 + math.log1p(df)))
                    if query.strip().lower() in hay:
                        hit_score += 8.0
                    if str(row_d.get('kind')) == 'compact_summary':
                        hit_score += 5.0
                    prev_score = scored[mid][0] if mid in scored else 0.0
                    scored[mid] = (prev_score + hit_score, row_d)
            finally:
                conn.close()

        ranked = sorted(scored.values(), key=lambda x: (x[0], x[1].get('created_at', 0.0)), reverse=True)[:limit]
        results = [self._format_msg_row(item[1], score=round(item[0], 2)) for item in ranked]

        # 3. Also search archived memory_vault summaries/notes if vault is provided
        vault_hits = []
        if vault is not None and query.strip():
            try:
                v_matches = vault.search(query.strip(), limit=6)
                for vm in (v_matches or []):
                    vault_hits.append(vm)
            except Exception:
                pass

        return {
            'query': query,
            'bot_id': bot_filter,
            'count': len(results),
            'results': results,
            'archived_vault_summaries': vault_hits,
            'note': '已自动过滤当前 200K 活跃窗口内已知对话，重点返回 200K 以前归档总结、早期历史对话与跨 Bot 记录。',
        }

    @staticmethod
    def _format_msg_row(r: dict | sqlite3.Row, score: float | None = None) -> dict:
        d = dict(r)
        ts = float(d.get('created_at') or 0)
        time_str = time.strftime('%Y-%m-%d %H:%M:%S', time.localtime(ts)) if ts > 0 else ''
        text = str(d.get('text') or '')
        trace_t = str(d.get('trace_text') or '')
        out = {
            'msg_id': d.get('msg_id'),
            'bot_id': d.get('bot_id'),
            'speaker': d.get('speaker'),
            'role': d.get('role'),
            'kind': d.get('kind') or 'chat',
            'created_at': ts,
            'time': time_str,
            'text': text[:1200] + (f'...(共{len(text)}字)' if len(text) > 1200 else ''),
        }
        if trace_t:
            out['tool_trace_excerpt'] = trace_t[:600]
        if score is not None:
            out['score'] = score
        return out

    def store_tool_context(self, tool_name: str, args: dict, full_text: str, bot_id: str = 'companion', custom_ctx_id: str | None = None) -> str:
        ctx_id = custom_ctx_id or ('ctx-' + secrets.token_hex(4))
        now = time.time()
        args_json = json.dumps(args or {}, ensure_ascii=False)[:1000]
        # Store only a short preview in tool_contexts.full_text because full verbatim lines are stored in tool_chunks.
        preview_text = full_text[:1200]
        chunks: list[tuple[int, str, str]] = []
        lines = full_text.splitlines()
        cur_lines: list[str] = []
        cur_len = 0
        start_line = 1
        chunk_idx = 0

        for idx, raw_ln in enumerate(lines, start=1):
            # Split single ultra-long lines (e.g. 100KB JSON dumps) into <= CHUNK_SIZE_CHARS segments (P1-12 / B-1)
            segments = [raw_ln[i:i + self.CHUNK_SIZE_CHARS] for i in range(0, max(1, len(raw_ln)), self.CHUNK_SIZE_CHARS)]
            for seg in segments:
                cur_lines.append(seg)
                cur_len += len(seg) + 1
                if cur_len >= self.CHUNK_SIZE_CHARS:
                    header = f'{tool_name} lines {start_line}-{idx}'
                    chunks.append((chunk_idx, header, '\n'.join(cur_lines)[:self.CHUNK_SIZE_CHARS + 200]))
                    chunk_idx += 1
                    cur_lines = []
                    cur_len = 0
                    start_line = idx + 1
        if cur_lines or not chunks:
            header = f'{tool_name} lines {start_line}-{len(lines)}'
            chunks.append((chunk_idx, header, ('\n'.join(cur_lines) if cur_lines else full_text)[:self.CHUNK_SIZE_CHARS + 200]))

        with self._lock:
            conn = self._connect()
            try:
                # Deduplicate identical transient tool invocations so repeated read_file / ui_tree calls don't pile up
                if not custom_ctx_id and tool_name != 'compaction_archive':
                    dup_rows = conn.execute(
                        'SELECT ctx_id FROM tool_contexts WHERE bot_id = ? AND tool_name = ? AND args_json = ?',
                        (bot_id, tool_name, args_json),
                    ).fetchall()
                    for dr in dup_rows:
                        old_cid = str(dr['ctx_id'])
                        conn.execute('DELETE FROM tool_contexts WHERE ctx_id = ?', (old_cid,))
                        conn.execute('DELETE FROM tool_chunks WHERE ctx_id = ?', (old_cid,))
                        if self._fts5_available:
                            conn.execute('DELETE FROM tool_chunks_fts WHERE ctx_id = ?', (old_cid,))

                conn.execute(
                    """
                    INSERT OR REPLACE INTO tool_contexts(ctx_id, bot_id, tool_name, args_json, full_text, total_chars, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (ctx_id, bot_id, tool_name, args_json, preview_text, len(full_text), now),
                )
                conn.execute('DELETE FROM tool_chunks WHERE ctx_id = ?', (ctx_id,))
                if self._fts5_available:
                    conn.execute('DELETE FROM tool_chunks_fts WHERE ctx_id = ?', (ctx_id,))
                for c_idx, hdr, body in chunks:
                    conn.execute(
                        'INSERT INTO tool_chunks(ctx_id, chunk_idx, tool_name, header, content, created_at) VALUES (?, ?, ?, ?, ?, ?)',
                        (ctx_id, c_idx, tool_name, hdr, body, now),
                    )
                    if self._fts5_available:
                        conn.execute(
                            'INSERT INTO tool_chunks_fts(ctx_id, chunk_idx, tool_name, header, content) VALUES (?, ?, ?, ?, ?)',
                            (ctx_id, str(c_idx), tool_name, hdr, body),
                        )
                conn.commit()
                self._write_ops_since_prune += 1
            finally:
                conn.close()

        if self._write_ops_since_prune >= 25 or (now - self._last_prune_ts) >= 1800:
            try:
                self.prune_and_optimize(force_vacuum=False)
            except Exception:
                pass
        return ctx_id

    def maybe_offload_tool_output(self, tool_name: str, args: dict, result: Any, bot_id: str = 'companion', turn_id: str = '', **kwargs) -> str:
        """
        Implements mksglu/context-mode offloading:
        Strips any raw base64 screenshot payloads (`_image_b64`, `_multimodal_b64`, `image`) BEFORE serialization
        so 100KB+ images NEVER pollute `role="tool"` JSON or `ctx-*` FTS5 chunks (fixes 17-1 / 18-4).
        """
        if isinstance(result, dict):
            result = dict(result)
            stripped_chars = 0
            for img_k in ('_image_b64', '_multimodal_b64', 'image'):
                val = result.get(img_k)
                if isinstance(val, str) and len(val) > 256:
                    stripped_chars = max(stripped_chars, len(val))
                    result.pop(img_k, None)
            if stripped_chars > 0:
                result['_image_attached'] = True
                result['_image_chars_stripped'] = stripped_chars
        try:
            serialized = result if isinstance(result, str) else json.dumps(result, ensure_ascii=False)
        except Exception:
            serialized = str(result)
        threshold = (
            self.UI_WORKSPACE_OFFLOAD_THRESHOLD_CHARS
            if tool_name in ('phone_workspace', 'cloud_desktop', 'dsh_workspace', 'phone_macro')
            else self.OFFLOAD_THRESHOLD_CHARS
        )
        if tool_name in ('conversation_search', 'ctx_search', 'stay_silent') or len(serialized) <= threshold:
            return serialized

        ctx_id = self.store_tool_context(tool_name, args, serialized, bot_id=bot_id)
        key_lines: list[str] = []
        for ln in serialized.splitlines():
            s_ln = ln.strip()
            if s_ln and re.search(r'(?:error|exception|traceback|failed|warning|http|title|summary|结论|报错|失败|成功)', s_ln, re.IGNORECASE):
                if len(s_ln) <= 300:
                    key_lines.append(s_ln)
                if len(key_lines) >= 15:
                    break
        digest = {
            'ctx_offloaded': True,
            'ctx_id': ctx_id,
            'tool': tool_name,
            'total_chars': len(serialized),
            'head_preview': serialized[:750],
            'key_highlights': key_lines[:8],
            'tail_preview': serialized[-350:],
            'ctx_search_hint': f'完整输出共 {len(serialized)} 字符，已入 FTS5 索引 (ctx_id="{ctx_id}")；可用 ctx_search(query="关键词", ctx_id="{ctx_id}") 精准检索细节。',
        }
        return json.dumps(digest, ensure_ascii=False)

    def ctx_search(self, query: str, ctx_id: str = '', limit: int = 8, bot_id: str = '') -> dict:
        terms = self._extract_query_terms(query)
        limit = max(1, min(20, int(limit or 8)))
        cid = (ctx_id or '').strip()
        b_filter = (bot_id or '').strip()
        if b_filter == 'all':
            b_filter = ''
        scored: dict[tuple[str, int], tuple[float, dict]] = {}

        with self._lock:
            conn = self._connect()
            try:
                if cid:
                    exists_row = conn.execute('SELECT 1 FROM tool_contexts WHERE ctx_id = ? LIMIT 1', (cid,)).fetchone()
                    if not exists_row:
                        exists_chunk = conn.execute('SELECT 1 FROM tool_chunks WHERE ctx_id = ? LIMIT 1', (cid,)).fetchone()
                        if not exists_chunk:
                            return {
                                'ok': False,
                                'query': query,
                                'ctx_id': cid,
                                'count': 0,
                                'chunks': [],
                                'error': f'未找到指定的上下文块 ctx_id="{cid}"（该 ID 不存在或已被清理，请省略 ctx_id 参数全局搜索）',
                            }
                if not terms:
                    if not cid:
                        return {
                            'ok': False,
                            'query': query,
                            'ctx_id': 'all',
                            'count': 0,
                            'chunks': [],
                            'error': '检索词 query 不能为空（请提供具体的搜索关键词或指定 ctx_id）',
                        }
                    sql = 'SELECT * FROM tool_chunks WHERE ctx_id = ? ORDER BY created_at DESC, chunk_idx ASC LIMIT ?'
                    params: list[Any] = [cid, limit]
                    rows = []
                    for r in conn.execute(sql, params).fetchall():
                        rd = dict(r)
                        if len(str(rd.get('content') or '')) > 800:
                            rd['content'] = str(rd['content'])[:800] + '...(truncated)'
                        rows.append(rd)
                    return {'ok': True, 'query': query, 'ctx_id': cid, 'count': len(rows), 'chunks': rows}

                if self._fts5_available:
                    safe_fts = [re.sub(r'["\'()*^:\-+]', ' ', t).strip() for t in terms if re.sub(r'["\'()*^:\-+]', ' ', t).strip()]
                    if safe_fts:
                        fts_expr = ' OR '.join(f'"{t}"' for t in safe_fts[:6])
                        try:
                            sql = """
                                SELECT c.*, bm25(tool_chunks_fts) AS rank_score
                                FROM tool_chunks_fts f
                                JOIN tool_chunks c ON c.ctx_id = f.ctx_id AND c.chunk_idx = CAST(f.chunk_idx AS INTEGER)
                                LEFT JOIN tool_contexts tc ON tc.ctx_id = c.ctx_id
                                WHERE tool_chunks_fts MATCH ?
                            """
                            params = [fts_expr]
                            if cid:
                                sql += ' AND c.ctx_id = ?'
                                params.append(cid)
                            elif b_filter:
                                sql += ' AND (tc.bot_id = ? OR tc.bot_id IS NULL)'
                                params.append(b_filter)
                            sql += ' ORDER BY rank_score ASC LIMIT ?'
                            params.append(limit * 2)
                            for r in conn.execute(sql, params).fetchall():
                                key = (str(r['ctx_id']), int(r['chunk_idx']))
                                scored[key] = (10.0 - float(r['rank_score'] or 0.0), dict(r))
                        except sqlite3.Error:
                            pass

                like_clauses = []
                like_params: list[Any] = []
                for t in terms[:6]:
                    like_clauses.append('(c.content LIKE ? OR c.header LIKE ?)')
                    pat = f'%{t}%'
                    like_params.extend([pat, pat])
                where_sql = ' OR '.join(like_clauses)
                sql = f'SELECT c.* FROM tool_chunks c LEFT JOIN tool_contexts tc ON tc.ctx_id = c.ctx_id WHERE ({where_sql})'
                if cid:
                    sql = f'SELECT c.* FROM tool_chunks c WHERE c.ctx_id = ? AND ({where_sql})'
                    like_params = [cid] + like_params
                elif b_filter:
                    sql += ' AND (tc.bot_id = ? OR tc.bot_id IS NULL)'
                    like_params.append(b_filter)
                sql += ' ORDER BY c.created_at DESC, c.chunk_idx ASC LIMIT ?'
                like_params.append(limit * 3)
                for r in conn.execute(sql, like_params).fetchall():
                    row_d = dict(r)
                    key = (str(row_d['ctx_id']), int(row_d['chunk_idx']))
                    hay = (row_d.get('content', '') + '\n' + row_d.get('header', '')).lower()
                    hit_score = sum(4.0 if t.lower() in hay else 0.0 for t in terms)
                    if query.strip().lower() in hay:
                        hit_score += 8.0
                    prev_score = scored[key][0] if key in scored else 0.0
                    scored[key] = (prev_score + hit_score, row_d)
            finally:
                conn.close()

        ranked = sorted(scored.values(), key=lambda x: x[0], reverse=True)[:limit]
        return {
            'ok': True,
            'query': query,
            'ctx_id': cid or 'all',
            'count': len(ranked),
            'chunks': [
                {
                    'ctx_id': item[1]['ctx_id'],
                    'chunk_idx': item[1]['chunk_idx'],
                    'tool_name': item[1]['tool_name'],
                    'header': item[1]['header'],
                    'content': (str(item[1]['content'])[:800] + '...(truncated)') if len(str(item[1].get('content') or '')) > 800 else item[1]['content'],
                    'score': round(item[0], 2),
                }
                for item in ranked
            ],
        }

    # --- Shared Multi-Agent Blackboard ---
    def blackboard_write(self, key: str, value: str, author_bot: str = 'companion', summary: str = '') -> dict:
        k = (key or '').strip()[:120]
        if not k:
            return {'error': 'key 不能为空'}
        val = str(value or '')
        summ = (summary or val[:200]).strip()[:300]
        now = time.time()
        with self._lock:
            conn = self._connect()
            try:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO blackboard(key, value, author_bot, summary, updated_at)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    (k, val, author_bot, summ, now),
                )
                conn.commit()
            finally:
                conn.close()
        return {'ok': True, 'key': k, 'chars': len(val), 'author_bot': author_bot, 'summary': summ}

    def blackboard_read(self, key: str) -> dict:
        k = (key or '').strip()
        with self._lock:
            conn = self._connect()
            try:
                row = conn.execute('SELECT * FROM blackboard WHERE key = ?', (k,)).fetchone()
                if not row:
                    return {'error': f'共享黑板中未找到 key="{k}"'}
                return dict(row)
            finally:
                conn.close()

    def blackboard_list(self) -> dict:
        with self._lock:
            conn = self._connect()
            try:
                rows = conn.execute('SELECT key, author_bot, summary, length(value) AS chars, updated_at FROM blackboard ORDER BY updated_at DESC LIMIT 50').fetchall()
                return {'items': [dict(r) for r in rows]}
            finally:
                conn.close()

    def blackboard_delete(self, key: str) -> dict:
        k = (key or '').strip()
        with self._lock:
            conn = self._connect()
            try:
                cur = conn.execute('DELETE FROM blackboard WHERE key = ?', (k,))
                conn.commit()
                existed = int(cur.rowcount or 0) > 0
                return {'ok': existed, 'deleted': existed, 'existed': existed, 'key': k, **({'error': f'共享黑板中未找到 key="{k}"'} if not existed else {})}
            finally:
                conn.close()

    def prune_and_optimize(self, force_vacuum: bool = False) -> dict:
        """
        Automatic TTL & capacity pruning for SQLite FTS5 ContextSearchEngine:
        1. Deduplicates identical transient `(bot_id, tool_name, args_json)` tool_contexts and shrinks legacy oversized `full_text` blobs.
        2. Prunes transient tool outputs older than `TRANSIENT_TOOL_TTL_SECONDS` (48h) or beyond `MAX_TRANSIENT_TOOL_CONTEXTS` (50).
        3. Preserves `compaction_archive` records up to `ARCHIVE_TTL_SECONDS` (90d) / `MAX_ARCHIVE_CONTEXTS` (100).
        4. Prunes stale error messages (>3d) and bounds non-summary `messages_store` to `MAX_MESSAGES_STORE` (1500).
        5. Runs FTS5 `optimize`, `PRAGMA optimize`, WAL checkpoint, and controlled `VACUUM`.
        """
        now = time.time()
        self._last_prune_ts = now
        self._write_ops_since_prune = 0
        before_bytes = self.db_path.stat().st_size if self.db_path.exists() else 0
        deleted_contexts = 0
        deleted_messages = 0
        shrunk_blobs = 0
        need_vacuum = bool(force_vacuum)

        with self._lock:
            conn = self._connect()
            try:
                tables = {str(r[0]) for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
                if 'tool_contexts' not in tables or 'messages_store' not in tables:
                    conn.close()
                    self._init_db()
                    conn = self._connect()
                    tables = {str(r[0]) for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
                # 1. Shrink legacy full_text column in tool_contexts (chunks already hold verbatim text)
                cur = conn.execute(
                    'UPDATE tool_contexts SET full_text = substr(full_text, 1, 1200) WHERE length(full_text) > 1200'
                )
                shrunk_blobs = int(cur.rowcount or 0)
                if shrunk_blobs > 0:
                    need_vacuum = True

                # 2. Deduplicate transient tool_contexts with identical (bot_id, tool_name, args_json), keeping newest
                cur = conn.execute(
                    """
                    DELETE FROM tool_contexts
                    WHERE tool_name != 'compaction_archive'
                      AND ctx_id NOT IN (
                          SELECT ctx_id FROM (
                              SELECT ctx_id,
                                     ROW_NUMBER() OVER (PARTITION BY bot_id, tool_name, args_json ORDER BY created_at DESC) AS rn
                              FROM tool_contexts
                              WHERE tool_name != 'compaction_archive'
                          ) WHERE rn = 1
                      )
                    """
                )
                deleted_contexts += int(cur.rowcount or 0)

                # 3. Prune expired or excess transient tool_contexts
                transient_cutoff = now - self.TRANSIENT_TOOL_TTL_SECONDS
                cur = conn.execute(
                    """
                    DELETE FROM tool_contexts
                    WHERE tool_name != 'compaction_archive'
                      AND (
                          created_at < ?
                          OR ctx_id NOT IN (
                              SELECT ctx_id FROM tool_contexts
                              WHERE tool_name != 'compaction_archive'
                              ORDER BY created_at DESC
                              LIMIT ?
                          )
                      )
                    """,
                    (transient_cutoff, self.MAX_TRANSIENT_TOOL_CONTEXTS),
                )
                deleted_contexts += int(cur.rowcount or 0)

                # 4. Bound compaction_archive records to 90 days / 100 entries
                archive_cutoff = now - self.ARCHIVE_TTL_SECONDS
                cur = conn.execute(
                    """
                    DELETE FROM tool_contexts
                    WHERE tool_name = 'compaction_archive'
                      AND (
                          created_at < ?
                          OR ctx_id NOT IN (
                              SELECT ctx_id FROM tool_contexts
                              WHERE tool_name = 'compaction_archive'
                              ORDER BY created_at DESC
                              LIMIT ?
                          )
                      )
                    """,
                    (archive_cutoff, self.MAX_ARCHIVE_CONTEXTS),
                )
                deleted_contexts += int(cur.rowcount or 0)

                # 5. Clean orphaned tool_chunks and tool_chunks_fts
                cur_ch = conn.execute('DELETE FROM tool_chunks WHERE ctx_id NOT IN (SELECT ctx_id FROM tool_contexts)')
                if int(cur_ch.rowcount or 0) > 0:
                    need_vacuum = True
                if self._fts5_available and 'tool_chunks_fts' in tables:
                    try: conn.execute('DELETE FROM tool_chunks_fts WHERE ctx_id NOT IN (SELECT ctx_id FROM tool_contexts)')
                    except sqlite3.Error: pass

                # 6. Prune stale error messages (>3d) & bound non-summary messages_store
                err_cutoff = now - 3 * 86400
                cur_m1 = conn.execute("DELETE FROM messages_store WHERE kind = 'error' AND created_at < ?", (err_cutoff,))
                deleted_messages += int(cur_m1.rowcount or 0)

                cur_m2 = conn.execute(
                    'DELETE FROM messages_store WHERE kind != \'compact_summary\' AND msg_id NOT IN (SELECT msg_id FROM messages_store WHERE kind != \'compact_summary\' ORDER BY created_at DESC LIMIT ?)',
                    (self.MAX_MESSAGES_STORE,),
                )
                deleted_messages += int(cur_m2.rowcount or 0)

                if deleted_messages > 0:
                    need_vacuum = True
                    if self._fts5_available and 'messages_fts' in tables:
                        try: conn.execute('DELETE FROM messages_fts WHERE msg_id NOT IN (SELECT msg_id FROM messages_store)')
                        except sqlite3.Error: pass
                    sup_ids = {str(r['msg_id']) for r in conn.execute('SELECT msg_id FROM suppressed_messages').fetchall()} if 'suppressed_messages' in tables else set()
                    self._indexed_msg_ids = {str(r['msg_id']) for r in conn.execute('SELECT msg_id FROM messages_store').fetchall()} | sup_ids

                # 7. Prune expired blackboard entries (>14d) or excess (>50)
                bb_cutoff = now - self.BLACKBOARD_TTL_SECONDS
                conn.execute(
                    """
                    DELETE FROM blackboard
                    WHERE updated_at < ?
                       OR key NOT IN (
                           SELECT key FROM blackboard ORDER BY updated_at DESC LIMIT 50
                       )
                    """,
                    (bb_cutoff,),
                )

                # 8. Optimize FTS5 indexes
                if self._fts5_available:
                    if 'messages_fts' in tables:
                        try: conn.execute("INSERT INTO messages_fts(messages_fts) VALUES('optimize')")
                        except sqlite3.Error: pass
                    if 'tool_chunks_fts' in tables:
                        try: conn.execute("INSERT INTO tool_chunks_fts(tool_chunks_fts) VALUES('optimize')")
                        except sqlite3.Error: pass
                try:
                    conn.execute('PRAGMA optimize;')
                except sqlite3.Error:
                    pass
                conn.commit()

                freelist = int((conn.execute('PRAGMA freelist_count;').fetchone() or [0])[0])
                if deleted_contexts > 0 or freelist > 48 or before_bytes > 4_500_000:
                    need_vacuum = True
            finally:
                conn.close()

            if need_vacuum:
                vconn = sqlite3.connect(str(self.db_path), timeout=15.0, isolation_level=None)
                try:
                    vconn.execute('VACUUM;')
                    vconn.execute('PRAGMA wal_checkpoint(TRUNCATE);')
                except sqlite3.Error:
                    pass
                finally:
                    vconn.close()

        after_bytes = self.db_path.stat().st_size if self.db_path.exists() else 0
        return {
            'before_bytes': before_bytes,
            'after_bytes': after_bytes,
            'freed_bytes': max(0, before_bytes - after_bytes),
            'deleted_contexts': deleted_contexts,
            'deleted_messages': deleted_messages,
            'shrunk_blobs': shrunk_blobs,
            'vacuumed': need_vacuum,
        }
