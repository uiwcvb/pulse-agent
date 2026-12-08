"""
Notification Convergence Hub (`server/core/notification_hub.py`).

Capabilities:
1. **Session-Normalized Persistent Inbox (`NotificationHub`)**:
   - Normalizes dynamic unread count suffixes in QQ/WeChat titles (e.g. `(24条新消息)`, `[4条]`, trailing colons)
     so a single active group chat never fragments into dozens of entries and evicts older important groups.
   - Expands full `MessagingStyle` (`messages`) and `InboxStyle` (`lines`) payloads so every folded sender & line
     is preserved chronologically in `history` (up to 30 lines/session, 160 sessions total, 7-day TTL).
   - Tracks folded-message hints (`folded_count` / `has_unexpanded_fold`) so the AI explicitly knows when Android
     collapsed earlier messages into a `[N条]` summary.
2. **Audit-Safe Notification Filter Engine (`notification_filters`)**:
   - Blocks noisy ongoing VPN/speed/system banners while strictly exempting IM/SMS/email packages from generic
     VPN/speed keyword false positives (e.g. a group chat mentioning "VPN" or "流量" is never dropped).
3. **Deterministic AI Delivery & Pipeline Accounting**:
   - `build_turn_delta_hint()`: lightweight per-turn delta appended to user message tail (zero system-prompt / KV-cache churn)
     so the AI immediately sees newly arrived notifications even during active daytime chats (`BUG-2026-12-08-01`).
   - `build_curiosity_digest()`: session-deduplicated digest for autonomous curiosity cycles.
   - `notification_pipeline_metrics`: end-to-end hop accounting (`received_items`, `ingested_new`, `filtered`, `delivered_to_chat`, `delivered_to_curiosity`, `last_ack_seq`, `phone_metrics`).
"""

from __future__ import annotations

import hashlib
import json
import re
import time
from datetime import datetime
from typing import Any

from vault_manager import TZ

MAX_INBOX_SESSIONS = 160
MAX_SESSION_HISTORY = 30
MAX_SESSION_FPS = 40

_PROTECTED_IM_PACKAGES = frozenset({
    'com.tencent.mm',
    'com.tencent.mobileqq',
    'com.tencent.wework',
    'com.alibaba.android.rimet',
    'com.ss.android.lark',
    'com.discord',
    'com.whatsapp',
    'com.android.mms',
    'com.google.android.apps.messaging',
    'com.google.android.gm',
    'com.microsoft.office.outlook',
    'com.netease.mobimail',
    'com.xingin.xhs',
    'com.ss.android.ugc.aweme',
})

_TITLE_UNREAD_SUFFIX_RE = re.compile(
    r'(?:\s*[\(（]\s*\d+\s*(?:条新消息|条消息|条未读|条|new messages?|messages?)\s*[\)）]'
    r'|\s*\[\s*\d+\s*条(?:新消息|未读)?\s*\]'
    r'|\s*[\(（]\s*\d+\s*[\)）])+$',
    flags=re.IGNORECASE,
)
_TEXT_FOLDED_PREFIX_RE = re.compile(r'^\[\s*(\d+)\s*条(?:新消息|未读)?\s*\]\s*')
_TITLE_FOLDED_COUNT_RE = re.compile(r'[\(（\[]\s*(\d+)\s*条(?:新消息|消息|未读)?\s*[\)）\]]')

DEFAULT_NOTIFICATION_FILTERS: list[dict[str, Any]] = [
    {
        'id': 'builtin-vpn-proxy',
        'package': 'clash|flclash|v2ray|nekobox|sing-box|singbox|hiddify|shadowrocket|surfboard|wireguard|openvpn|tailscale|zerotier|proxifier|tun2socks|karing|matsuri|anxray|sager|ssr|trojan|mihomo|metacube',
        'app': 'Clash|FlClash|v2ray|NekoBox|sing-box|Hiddify|WireGuard|OpenVPN|VPN|代理|加速器',
        'keyword': r'(?:VPN\s*已连接|代理已开启|正在通过.*代理|Clash\s*for\s*Android|FlClash|v2rayNG|NekoBox|sing-box|规则模式|全局模式|节点选择|tun2socks)',
        'reason': '默认过滤 VPN 与代理工具常驻状态通知',
        'created_by': 'system',
    },
    {
        'id': 'builtin-speed-traffic',
        'package': '',
        'app': '',
        'keyword': r'(?:(?:↑|↓|▲|▼|上传|下载|上行|下行)\s*[:：]?\s*\d+(?:\.\d+)?\s*(?:B|kB|KB|MB|GB|K|M)/s|\d+(?:\.\d+)?\s*(?:B|kB|KB|MB|GB)/s\s*[↑↓]|已用流量|今日流量|本月已用|实时网速)',
        'reason': '默认过滤实时网速跳动与流量统计常驻通知',
        'created_by': 'system',
    },
    {
        'id': 'builtin-system-ongoing',
        'package': 'com.android.systemui|com.miui.securitycenter|com.coloros.safecenter|com.huawei.systemmanager|com.vivo.abe|com.oplus.battery',
        'app': '系统界面|手机管家|安全中心|电池',
        'keyword': r'(?:正在后台运行|应用正在后台运行|手机工作区正在执行|点击查看执行记录|USB\s*调试已连接|正在通过\s*USB\s*充电|选择输入法|切换输入法|今日步数|正在运行的服务|正在进行智能充电保护|点按即可了解详情或停止应用)',
        'reason': '默认过滤系统后台服务、充电保护、USB 调试、输入法与计步器常驻通知',
        'created_by': 'system',
    },
]


def is_protected_im_package(pkg: str) -> bool:
    p = (pkg or '').strip().lower()
    return p in _PROTECTED_IM_PACKAGES or p.startswith('org.telegram.')


def normalize_conversation_title(title: str) -> str:
    """Strip dynamic unread counters like `(24条新消息)` or trailing colons so sessions stay unified."""
    t = str(title or '').strip()
    if not t:
        return ''
    t = _TITLE_UNREAD_SUFFIX_RE.sub('', t).strip()
    t = t.rstrip('：:').strip()
    t = re.sub(r'\s+', ' ', t)
    return t


def extract_folded_count(raw_title: str, raw_text: str) -> int:
    m_txt = _TEXT_FOLDED_PREFIX_RE.match(str(raw_text or '').strip())
    if m_txt:
        try:
            return max(0, int(m_txt.group(1)))
        except ValueError:
            pass
    m_title = _TITLE_FOLDED_COUNT_RE.search(str(raw_title or ''))
    if m_title:
        try:
            return max(0, int(m_title.group(1)))
        except ValueError:
            pass
    return 0


class NotificationHub:
    def __init__(self, store, vault):
        self.store = store
        self.vault = vault
        self._ensure_initialized()

    def _ensure_initialized(self) -> None:
        s = self.store.state
        if not isinstance(s.get('notification_filters'), list) or not s['notification_filters']:
            loaded = None
            try:
                raw_cfg = self.vault.read('config/notification_filters.json')
                if raw_cfg:
                    parsed = json.loads(raw_cfg)
                    if isinstance(parsed, list) and parsed:
                        loaded = parsed
            except Exception:
                loaded = None
            s['notification_filters'] = loaded or [dict(f) for f in DEFAULT_NOTIFICATION_FILTERS]
            self._sync_filters_to_vault()
        if not isinstance(s.get('notification_inbox'), list):
            s['notification_inbox'] = []
        if not isinstance(s.get('notification_filtered_stats'), dict):
            s['notification_filtered_stats'] = {'total_filtered': 0, 'recent_blocked': []}
        if not isinstance(s.get('notification_pipeline_metrics'), dict):
            s['notification_pipeline_metrics'] = {
                'received_batches': 0,
                'received_items': 0,
                'ingested_new': 0,
                'ingested_updated': 0,
                'deduped': 0,
                'filtered': 0,
                'delivered_to_chat': 0,
                'delivered_to_curiosity': 0,
                'last_ack_seq': 0,
                'next_hub_seq': 1,
                'last_ingest_at': 0.0,
                'last_push_at': 0.0,
                'phone_metrics': {},
            }
        if not isinstance(s.get('notif_session_cursors'), dict):
            s['notif_session_cursors'] = {}
        self._migrate_fragmented_conversations()
        self._ensure_hub_seqs()

    def _ensure_hub_seqs(self) -> None:
        """Ensure every inbox item has a monotonic `hub_seq` for unified per-session cursor reads."""
        metrics = self.store.state['notification_pipeline_metrics']
        next_seq = max(1, int(metrics.get('next_hub_seq') or 1))
        inbox = self.store.state.get('notification_inbox') or []
        changed = False
        for it in inbox:
            if not isinstance(it, dict):
                continue
            cur = int(it.get('hub_seq') or 0)
            if cur <= 0:
                it['hub_seq'] = next_seq
                next_seq += 1
                changed = True
            elif cur >= next_seq:
                next_seq = cur + 1
        if changed or int(metrics.get('next_hub_seq') or 0) != next_seq:
            metrics['next_hub_seq'] = next_seq

    def _alloc_hub_seq(self) -> int:
        metrics = self.store.state['notification_pipeline_metrics']
        seq = max(1, int(metrics.get('next_hub_seq') or 1))
        metrics['next_hub_seq'] = seq + 1
        return seq

    def _migrate_fragmented_conversations(self) -> None:
        """One-time lossless merge for existing inbox entries fragmented by `(N条新消息)` suffixes."""
        inbox = self.store.state.get('notification_inbox')
        if not isinstance(inbox, list) or len(inbox) < 2:
            return
        merged_by_key: dict[str, dict[str, Any]] = {}
        changed = False
        for it in inbox:
            if not isinstance(it, dict):
                changed = True
                continue
            pkg = str(it.get('package') or '').strip()
            raw_title = str(it.get('title') or '').strip()
            norm_title = normalize_conversation_title(raw_title) or raw_title
            norm_key = f'{pkg}::{norm_title}'
            if it.get('conv_key') != norm_key or it.get('title') != norm_title:
                changed = True
            existing = merged_by_key.get(norm_key)
            if existing is None:
                item_copy = dict(it)
                item_copy['title'] = norm_title
                item_copy['conv_key'] = norm_key
                merged_by_key[norm_key] = item_copy
                continue
            changed = True
            # Merge history & fingerprints chronologically without duplicates
            ex_fps = list(existing.get('fingerprints') or [])
            for fp in (it.get('fingerprints') or []):
                if fp not in ex_fps:
                    ex_fps.append(fp)
            existing['fingerprints'] = ex_fps[-MAX_SESSION_FPS:]

            ex_hist = list(existing.get('history') or [])
            for h in (it.get('history') or []):
                if h not in ex_hist:
                    ex_hist.append(h)
            existing['history'] = ex_hist[-MAX_SESSION_HISTORY:]

            if float(it.get('timestamp') or 0) >= float(existing.get('timestamp') or 0):
                existing['text'] = it.get('text') or existing.get('text', '')
                existing['timestamp'] = it.get('timestamp') or existing.get('timestamp', 0)
                existing['time_bj'] = it.get('time_bj') or existing.get('time_bj', '')
                if it.get('sbn_key'):
                    existing['sbn_key'] = it['sbn_key']
                if it.get('can_reply'):
                    existing['can_reply'] = True
            existing['seen_by_curiosity'] = bool(existing.get('seen_by_curiosity') and it.get('seen_by_curiosity'))
            existing['seen_by_ai'] = bool(existing.get('seen_by_ai') and it.get('seen_by_ai'))
            existing['delivered_to_chat'] = bool(existing.get('delivered_to_chat') and it.get('delivered_to_chat'))
            existing['unread_count'] = int(existing.get('unread_count') or 0) + int(it.get('unread_count') or 0)

        if changed:
            merged_list = sorted(merged_by_key.values(), key=lambda x: float(x.get('timestamp') or 0))
            self.store.state['notification_inbox'] = merged_list[-MAX_INBOX_SESSIONS:]
            self.store.save()

    def _sync_filters_to_vault(self) -> None:
        try:
            filters = self.store.state.get('notification_filters', [])
            self.vault.write('config/notification_filters.json', json.dumps(filters, ensure_ascii=False, indent=2))
        except Exception:
            pass

    def get_filters(self) -> list[dict[str, Any]]:
        self._ensure_initialized()
        return list(self.store.state.get('notification_filters', []))

    def get_pipeline_metrics(self) -> dict[str, Any]:
        self._ensure_initialized()
        m = dict(self.store.state.get('notification_pipeline_metrics') or {})
        inbox = self.store.state.get('notification_inbox') or []
        m['inbox_sessions'] = len(inbox)
        m['unseen_by_curiosity'] = sum(1 for x in inbox if isinstance(x, dict) and not x.get('seen_by_curiosity'))
        m['undelivered_to_chat'] = sum(1 for x in inbox if isinstance(x, dict) and not x.get('delivered_to_chat') and not x.get('seen_by_ai'))
        return m

    def has_pending_unseen_notifications(self, min_age_sec: float = 0.0, max_age_sec: float = 12 * 3600.0) -> bool:
        self._ensure_initialized()
        now_ts = time.time()
        for item in self.store.state.get('notification_inbox', []):
            if not isinstance(item, dict) or self.match_filter(item) is not None:
                continue
            if item.get('seen_by_curiosity') or item.get('seen_by_ai') or item.get('delivered_to_chat'):
                continue
            age = now_ts - float(item.get('timestamp') or 0.0)
            if min_age_sec <= age <= max_age_sec:
                return True
        return False

    def match_filter(self, item: dict[str, Any]) -> dict[str, Any] | None:
        """Return the matching filter rule dict if `item` should be ignored, else None."""
        pkg = str(item.get('package') or '').strip().lower()
        app_name = str(item.get('app') or '').strip()
        title = str(item.get('title') or '').strip()
        text = str(item.get('text') or '').strip()
        ongoing = bool(item.get('ongoing', False))
        combined_text = f'{app_name}\n{title}\n{text}'

        if not title and not text:
            return {'id': 'empty', 'reason': '空通知'}
        if pkg == 'dev.bubuki.proactive' or '手机工作区正在执行' in combined_text:
            return {'id': 'self-service', 'reason': '自身前台服务通知'}

        protected_im = is_protected_im_package(pkg) and not ongoing

        for rule in self.get_filters():
            if not isinstance(rule, dict) or rule.get('enabled', True) is False:
                continue
            rid = str(rule.get('id') or '')
            # Protect real IM/SMS/email chats from false-positive generic VPN/speed keyword drops
            if protected_im and rid in ('builtin-vpn-proxy', 'builtin-speed-traffic'):
                continue

            r_pkg = str(rule.get('package') or '').strip()
            r_app = str(rule.get('app') or '').strip()
            r_kw = str(rule.get('keyword') or '').strip()

            pkg_matched = False
            if r_pkg:
                try:
                    pkg_matched = bool(re.search(r_pkg, pkg, flags=re.IGNORECASE))
                except re.error:
                    pkg_matched = r_pkg.lower() in pkg

            app_matched = False
            if r_app:
                try:
                    app_matched = bool(re.search(r_app, app_name, flags=re.IGNORECASE))
                except re.error:
                    app_matched = r_app.lower() in app_name.lower()

            kw_matched = False
            if r_kw:
                try:
                    kw_matched = bool(re.search(r_kw, combined_text, flags=re.IGNORECASE))
                except re.error:
                    kw_matched = r_kw.lower() in combined_text.lower()

            if rid == 'builtin-vpn-proxy':
                if pkg_matched or app_matched or kw_matched:
                    return rule
                continue

            if rid.startswith('builtin-'):
                scope_ok = True if not (r_pkg or r_app) else (pkg_matched or app_matched)
                kw_ok = True if not r_kw else kw_matched
                if scope_ok and kw_ok:
                    return rule
                continue

            checks = []
            if r_pkg:
                checks.append(pkg_matched)
            if r_app:
                checks.append(app_matched)
            if r_kw:
                checks.append(kw_matched)
            if checks and all(checks):
                return rule
        return None

    def add_filter(
        self,
        package: str = '',
        app: str = '',
        keyword: str = '',
        reason: str = '',
        created_by: str = 'ai',
    ) -> dict[str, Any]:
        self._ensure_initialized()
        package = (package or '').strip()
        app = (app or '').strip()
        keyword = (keyword or '').strip()
        if not package and not app and not keyword:
            return {'ok': False, 'error': 'add_filter 需要至少提供 filter_package、filter_app 或 filter_keyword 之一'}

        raw_sig = f'{package.lower()}|{app.lower()}|{keyword.lower()}'
        rule_id = 'filter-' + hashlib.sha1(raw_sig.encode('utf-8')).hexdigest()[:8]
        filters = self.store.state['notification_filters']
        existing = next((f for f in filters if f.get('id') == rule_id), None)
        new_rule = {
            'id': rule_id,
            'package': package,
            'app': app,
            'keyword': keyword,
            'reason': (reason or f'自动忽略 {app or package or keyword} 垃圾/常驻通知').strip(),
            'created_by': created_by,
            'created_at': time.time(),
            'enabled': True,
        }
        if existing:
            existing.update(new_rule)
        else:
            filters.append(new_rule)

        inbox = self.store.state.get('notification_inbox', [])
        kept = []
        removed_count = 0
        for item in inbox:
            if self.match_filter(item) is not None:
                removed_count += 1
            else:
                kept.append(item)
        self.store.state['notification_inbox'] = kept
        self.store.save()
        self._sync_filters_to_vault()
        return {
            'ok': True,
            'action': 'add_filter',
            'rule': new_rule,
            'removed_from_inbox': removed_count,
            'total_filters': len(filters),
        }

    def remove_filter(self, filter_id_or_kw: str) -> dict[str, Any]:
        self._ensure_initialized()
        q = (filter_id_or_kw or '').strip().lower()
        if not q:
            return {'ok': False, 'error': '请提供要移除的 filter_id 或关键词'}
        filters = self.store.state['notification_filters']
        before = len(filters)
        kept = [
            f for f in filters
            if str(f.get('id') or '').lower() != q
            and q not in str(f.get('package') or '').lower()
            and q not in str(f.get('app') or '').lower()
            and q not in str(f.get('keyword') or '').lower()
        ]
        self.store.state['notification_filters'] = kept
        self.store.save()
        self._sync_filters_to_vault()
        return {
            'ok': True,
            'action': 'remove_filter',
            'removed_count': before - len(kept),
            'remaining_filters': kept,
        }

    @staticmethod
    def _expand_raw_lines(raw: dict[str, Any], default_ts: float) -> list[tuple[str, float]]:
        """Expand MessagingStyle `messages` and InboxStyle `lines` into ordered `(text, ts)` entries."""
        out: list[tuple[str, float]] = []
        msgs = raw.get('messages')
        if isinstance(msgs, list) and msgs:
            for m in msgs:
                if not isinstance(m, dict):
                    continue
                m_txt = str(m.get('text') or '').strip()
                if not m_txt:
                    continue
                sender = str(m.get('sender') or '').strip()
                line = f'{sender}: {m_txt}' if sender else m_txt
                raw_mts = m.get('timestamp_ms') or 0
                try:
                    mts = float(raw_mts) / 1000.0 if float(raw_mts) > 1e11 else (float(raw_mts) if float(raw_mts) > 1e9 else default_ts)
                except (ValueError, TypeError):
                    mts = default_ts
                out.append((line[:500], mts))
        if not out:
            lines = raw.get('lines')
            if isinstance(lines, list) and lines:
                for ln in lines:
                    s = str(ln or '').strip()
                    if s:
                        out.append((s[:500], default_ts))
        primary_text = str(raw.get('text') or '').strip()
        if primary_text:
            clean_primary = _TEXT_FOLDED_PREFIX_RE.sub('', primary_text).strip() or primary_text
            if not out:
                out.append((primary_text[:500], default_ts))
            elif not any(clean_primary in existing or existing in clean_primary for existing, _ in out):
                out.append((primary_text[:500], default_ts))
        return out

    def ingest_raw_notifications(
        self,
        raw_items: list[dict[str, Any]],
        *,
        from_push: bool = False,
        max_seq: int = 0,
        phone_metrics: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        """
        Filter, normalize, expand MessagingStyle/InboxStyle payloads, deduplicate, and converge
        incoming phone notifications into `notification_inbox` and `logs/notifications_inbox.md`.
        """
        self._ensure_initialized()
        metrics = self.store.state['notification_pipeline_metrics']
        if not isinstance(raw_items, list):
            return {'added': 0, 'updated': 0, 'filtered': 0, 'deduped': 0, 'inbox_total': len(self.store.state['notification_inbox'])}

        now_ts = time.time()
        metrics['received_batches'] = int(metrics.get('received_batches') or 0) + 1
        metrics['received_items'] = int(metrics.get('received_items') or 0) + len(raw_items)
        if from_push:
            metrics['last_push_at'] = now_ts
        if max_seq and max_seq > int(metrics.get('last_ack_seq') or 0):
            metrics['last_ack_seq'] = int(max_seq)
        if isinstance(phone_metrics, dict) and phone_metrics:
            metrics['phone_metrics'] = dict(phone_metrics)

        inbox: list[dict[str, Any]] = self.store.state['notification_inbox']
        stats: dict[str, Any] = self.store.state['notification_filtered_stats']
        added_count = 0
        updated_count = 0
        filtered_count = 0
        deduped_count = 0
        new_vault_lines: list[str] = []

        for raw in raw_items:
            if not isinstance(raw, dict):
                continue
            pkg = str(raw.get('package') or '').strip()
            app_name = str(raw.get('app') or pkg).strip()
            raw_title = str(raw.get('conversation_title') or raw.get('title') or '').strip()
            norm_title = normalize_conversation_title(raw_title) or raw_title
            raw_text = str(raw.get('text') or '').strip()
            ongoing = bool(raw.get('ongoing', False))
            post_ms = raw.get('timestamp_ms') or raw.get('postTime') or raw.get('timestamp') or raw.get('time') or 0
            try:
                ts = float(post_ms) / 1000.0 if float(post_ms) > 1e11 else (float(post_ms) if float(post_ms) > 1e9 else now_ts)
            except (ValueError, TypeError):
                ts = now_ts

            expanded = self._expand_raw_lines(raw, ts)
            if not expanded and not norm_title:
                continue

            folded_cnt = extract_folded_count(raw_title, raw_text)
            has_unexpanded_fold = bool(folded_cnt > len(expanded) and folded_cnt >= 2)
            latest_text_preview = expanded[-1][0] if expanded else raw_text

            candidate = {
                'package': pkg,
                'app': app_name,
                'title': norm_title,
                'text': latest_text_preview,
                'ongoing': ongoing,
                'timestamp': ts,
            }
            matched_rule = self.match_filter(candidate)
            if matched_rule is not None:
                filtered_count += 1
                stats['total_filtered'] = int(stats.get('total_filtered') or 0) + 1
                recent_b = stats.setdefault('recent_blocked', [])
                summary_b = f"[{app_name or pkg}] {norm_title}: {latest_text_preview[:40]} (规则: {matched_rule.get('id')})"
                if summary_b not in recent_b:
                    recent_b.append(summary_b)
                    if len(recent_b) > 15:
                        del recent_b[:-15]
                continue

            conv_key = f'{pkg}::{norm_title}'
            sbn_key = str(raw.get('sbn_key') or '').strip()
            can_reply = bool(raw.get('can_reply', False))
            seq_val = int(raw.get('seq') or 0)
            existing_conv = next((it for it in reversed(inbox) if it.get('conv_key') == conv_key), None)

            if not expanded:
                expanded = [(raw_text[:500], ts)]

            for line_text, line_ts in expanded:
                clean_fp_text = _TEXT_FOLDED_PREFIX_RE.sub('', line_text).strip() or line_text
                msg_fp = hashlib.sha1(f'{pkg}|{norm_title}|{clean_fp_text}'.encode('utf-8')).hexdigest()[:12]
                time_bj = datetime.fromtimestamp(line_ts, TZ).strftime('%Y-%m-%d %H:%M:%S')
                short_time = datetime.fromtimestamp(line_ts, TZ).strftime('%H:%M')
                hist_line = f'[{short_time}] {line_text[:400]}'

                if existing_conv is not None:
                    if sbn_key:
                        existing_conv['sbn_key'] = sbn_key
                    if can_reply:
                        existing_conv['can_reply'] = True
                    if seq_val > int(existing_conv.get('last_seq') or 0):
                        existing_conv['last_seq'] = seq_val
                    fps = existing_conv.setdefault('fingerprints', [])
                    if msg_fp in fps:
                        deduped_count += 1
                        continue
                    fps.append(msg_fp)
                    if len(fps) > MAX_SESSION_FPS:
                        del fps[:-MAX_SESSION_FPS]
                    hist = existing_conv.setdefault('history', [])
                    if not hist or hist[-1] != hist_line:
                        hist.append(hist_line)
                        if len(hist) > MAX_SESSION_HISTORY:
                            del hist[:-MAX_SESSION_HISTORY]
                    existing_conv['text'] = line_text[:500]
                    existing_conv['timestamp'] = max(float(existing_conv.get('timestamp') or 0), line_ts)
                    existing_conv['time_bj'] = time_bj
                    if has_unexpanded_fold:
                        existing_conv['folded_count'] = max(int(existing_conv.get('folded_count') or 0), folded_cnt)
                        existing_conv['has_unexpanded_fold'] = True
                    existing_conv['seen_by_curiosity'] = False
                    existing_conv['seen_by_ai'] = False
                    existing_conv['delivered_to_chat'] = False
                    existing_conv['hub_seq'] = self._alloc_hub_seq()
                    existing_conv['unread_count'] = int(existing_conv.get('unread_count') or 0) + 1
                    updated_count += 1
                    new_vault_lines.append(f'- `{time_bj}` **[{app_name}] {norm_title}**：{line_text[:400]}')
                else:
                    entry = {
                        'id': 'ntf-' + msg_fp,
                        'conv_key': conv_key,
                        'sbn_key': sbn_key,
                        'can_reply': can_reply,
                        'last_seq': seq_val,
                        'hub_seq': self._alloc_hub_seq(),
                        'package': pkg,
                        'app': app_name,
                        'title': norm_title,
                        'text': line_text[:500],
                        'history': [hist_line],
                        'fingerprints': [msg_fp],
                        'folded_count': folded_cnt if has_unexpanded_fold else 0,
                        'has_unexpanded_fold': has_unexpanded_fold,
                        'timestamp': line_ts,
                        'time_bj': time_bj,
                        'seen_by_curiosity': False,
                        'seen_by_ai': False,
                        'delivered_to_chat': False,
                        'unread_count': 1,
                    }
                    inbox.append(entry)
                    existing_conv = entry
                    added_count += 1
                    new_vault_lines.append(f'- `{time_bj}` **[{app_name}] {norm_title}**：{line_text[:400]}')

        metrics['ingested_new'] = int(metrics.get('ingested_new') or 0) + added_count
        metrics['ingested_updated'] = int(metrics.get('ingested_updated') or 0) + updated_count
        metrics['deduped'] = int(metrics.get('deduped') or 0) + deduped_count
        metrics['filtered'] = int(metrics.get('filtered') or 0) + filtered_count
        if added_count or updated_count:
            metrics['last_ingest_at'] = now_ts
            cutoff_ts = now_ts - 7 * 86400.0
            inbox[:] = [it for it in inbox if float(it.get('timestamp') or 0) >= cutoff_ts]
            inbox.sort(key=lambda x: float(x.get('timestamp') or 0))
            if len(inbox) > MAX_INBOX_SESSIONS:
                del inbox[:-MAX_INBOX_SESSIONS]
            self.store.save()
            if new_vault_lines:
                try:
                    self.vault.append('logs/notifications_inbox.md', '\n'.join(new_vault_lines))
                except Exception:
                    pass
        elif filtered_count or from_push:
            self.store.save()

        return {
            'added': added_count,
            'updated': updated_count,
            'filtered': filtered_count,
            'deduped': deduped_count,
            'inbox_total': len(inbox),
            'ack_seq': int(metrics.get('last_ack_seq') or 0),
        }

    def query_inbox(self, app_query: str = '', limit: int = 30, mark_seen: bool = True) -> dict[str, Any]:
        self._ensure_initialized()
        inbox: list[dict[str, Any]] = self.store.state.get('notification_inbox', [])
        q = (app_query or '').strip().lower()
        matched = []
        for item in reversed(inbox):
            if self.match_filter(item) is not None:
                continue
            hay = f"{item.get('app', '')} {item.get('package', '')} {item.get('title', '')} {item.get('text', '')} {' '.join(item.get('history') or [])}".lower()
            if not q or q in hay:
                if mark_seen:
                    item['seen_by_ai'] = True
                    item['delivered_to_chat'] = True
                    item['unread_count'] = 0
                matched.append({
                    'id': item.get('id'),
                    'sbn_key': item.get('sbn_key', ''),
                    'can_reply': bool(item.get('can_reply', False)),
                    'app': item.get('app'),
                    'package': item.get('package'),
                    'title': item.get('title'),
                    'latest_text': item.get('text'),
                    'history': item.get('history', [])[-12:],
                    'folded_count': int(item.get('folded_count') or 0),
                    'has_unexpanded_fold': bool(item.get('has_unexpanded_fold', False)),
                    'time_bj': item.get('time_bj'),
                    'timestamp': item.get('timestamp'),
                })
                if len(matched) >= max(1, min(100, limit)):
                    break
        if mark_seen and matched:
            self.store.save()
        stats = self.store.state.get('notification_filtered_stats', {})
        return {
            'count': len(matched),
            'notifications': matched,
            'filtered_out_total': stats.get('total_filtered', 0),
            'recent_blocked_samples': stats.get('recent_blocked', [])[-5:],
            'pipeline_metrics': self.get_pipeline_metrics(),
            'filter_management_hint': (
                '若发现某款 VPN/加速器/常驻服务仍在产生噪音通知，可随时调用 '
                '`phone_workspace(op="notifications", action="add_filter", filter_app="应用名", filter_keyword="关键词", reason="原因")` 永久自动屏蔽。'
            ),
        }

    def clear_inbox(self, app_query: str = '') -> dict[str, Any]:
        self._ensure_initialized()
        q = (app_query or '').strip().lower()
        inbox = self.store.state.get('notification_inbox', [])
        before = len(inbox)
        if not q:
            self.store.state['notification_inbox'] = []
        else:
            self.store.state['notification_inbox'] = [
                it for it in inbox
                if q not in f"{it.get('app', '')} {it.get('package', '')} {it.get('title', '')}".lower()
            ]
        self.store.save()
        return {'ok': True, 'cleared': before - len(self.store.state['notification_inbox']), 'remaining': len(self.store.state['notification_inbox'])}

    def peek_unread_for_session(self, session_key: str, max_items: int = 15, max_age_hours: float = 12.0) -> tuple[list[dict[str, Any]], int]:
        """Return `(items, max_hub_seq)` newer than `session_key`'s cursor (unified, zero boolean-flag clash)."""
        self._ensure_initialized()
        cursors: dict[str, int] = self.store.state.setdefault('notif_session_cursors', {})
        cursor = int(cursors.get(session_key) or 0)
        inbox: list[dict[str, Any]] = self.store.state.get('notification_inbox', [])
        now_ts = time.time()
        cutoff = now_ts - max_age_hours * 3600.0
        fresh: list[dict[str, Any]] = []
        max_seq = cursor
        for item in reversed(inbox):
            if not isinstance(item, dict) or self.match_filter(item) is not None:
                continue
            hseq = int(item.get('hub_seq') or 0)
            if hseq <= cursor:
                continue
            if float(item.get('timestamp') or 0.0) < cutoff:
                continue
            if hseq > max_seq:
                max_seq = hseq
            fresh.append(item)
            if len(fresh) >= max(1, min(25, max_items)):
                break
        fresh.reverse()
        return fresh, max_seq

    def advance_session_cursor(self, session_key: str, target_seq: int | None = None, *, channel: str = 'chat') -> int:
        """Advance `session_key`'s notification cursor cleanly after delivery/consumption."""
        self._ensure_initialized()
        cursors: dict[str, int] = self.store.state.setdefault('notif_session_cursors', {})
        if target_seq is None:
            inbox = self.store.state.get('notification_inbox') or []
            target_seq = max((int(it.get('hub_seq') or 0) for it in inbox if isinstance(it, dict)), default=0)
        prev = int(cursors.get(session_key) or 0)
        if target_seq > prev:
            cursors[session_key] = int(target_seq)
            self.store.save()
        return int(cursors.get(session_key) or 0)

    def format_compact_unread(
        self,
        session_key: str,
        *,
        max_items: int = 15,
        max_age_hours: float = 12.0,
        advance: bool = True,
    ) -> tuple[str, int]:
        """
        Minimal-token notification block appended to user/scheduled turns:
        zero verbose boilerplate, zero XML clutter, unified per-session cursor,
        plus one short line reminding AI it can add filters for recurring junk.
        """
        fresh, max_seq = self.peek_unread_for_session(session_key, max_items=max_items, max_age_hours=max_age_hours)
        if not fresh:
            return '', 0
        lines = ['[新通知]']
        for it in fresh:
            app_lbl = str(it.get('app') or it.get('package') or '应用').strip()
            title_lbl = str(it.get('title') or '').strip()
            head = f'{app_lbl}·{title_lbl}' if title_lbl and title_lbl != app_lbl else app_lbl
            hhmm = str(it.get('time_bj') or '')[11:16]
            hist = it.get('history') or []
            if len(hist) > 1:
                body = ' / '.join(re.sub(r'^\[\d{2}:\d{2}\]\s*', '', str(h))[:90] for h in hist[-3:])
                lines.append(f'{head} {hhmm}({len(hist)}条): {body}')
            else:
                lines.append(f'{head} {hhmm}: {str(it.get("text") or "")[:140]}')
        lines.append('(若判断某类以后都是垃圾通知，可用 phone(op="notifications", action="add_filter") 屏蔽)')

        if advance:
            self.advance_session_cursor(session_key, max_seq)
            for it in fresh:
                it['delivered_to_chat'] = True
            metrics = self.store.state['notification_pipeline_metrics']
            metrics['delivered_to_chat'] = int(metrics.get('delivered_to_chat') or 0) + len(fresh)
            self.store.save()
        return '\n'.join(lines), len(fresh)

    def build_turn_delta_hint(self, max_items: int = 15, max_age_hours: float = 12.0, mark_delivered: bool = True, session_key: str = 'phone:companion') -> str:
        """Backward-compatible wrapper returning the minimal-token `[新通知]` block."""
        txt, _ = self.format_compact_unread(
            session_key,
            max_items=max_items,
            max_age_hours=max_age_hours,
            advance=mark_delivered,
        )
        return txt

    def build_curiosity_digest(self, mark_seen: bool = True) -> str:
        """
        Build a session-deduplicated notification digest for `curiosity()` so the AI sees all
        distinct conversations (never crowded out by a single noisy chat's unread counter).
        """
        self._ensure_initialized()
        inbox: list[dict[str, Any]] = self.store.state.get('notification_inbox', [])
        now_ts = time.time()
        unseen: list[dict[str, Any]] = []
        recent_context: list[dict[str, Any]] = []

        for item in inbox:
            if not isinstance(item, dict) or self.match_filter(item) is not None:
                continue
            age_hours = (now_ts - float(item.get('timestamp') or 0)) / 3600.0
            if not item.get('seen_by_curiosity'):
                unseen.append(item)
                if mark_seen:
                    item['seen_by_curiosity'] = True
            elif age_hours <= 6.0:
                recent_context.append(item)

        if mark_seen and unseen:
            metrics = self.store.state['notification_pipeline_metrics']
            metrics['delivered_to_curiosity'] = int(metrics.get('delivered_to_curiosity') or 0) + len(unseen)
            self.store.save()

        stats = self.store.state.get('notification_filtered_stats', {})
        total_filtered = int(stats.get('total_filtered') or 0)

        if not unseen and not recent_context:
            return f'（最近暂无新的有效手机通知；通知收敛器已自动静默拦截 {total_filtered} 条 VPN/常驻噪音通知）'

        lines = [
            f'（通知栏收敛器已自动静默过滤 {total_filtered} 条 VPN/网速/系统常驻噪音；若你在下方看到新的垃圾常驻通知，可顺手调用 `phone_workspace(op="notifications", action="add_filter", ...)` 将其永久加入黑名单）'
        ]
        if unseen:
            lines.append('### 🆕 新积攒的未读手机通知（已按会话归一，即使划走也已完整保留）：')
            for it in unseen[-20:]:
                app_lbl = it.get('app') or it.get('package') or '应用'
                title_lbl = it.get('title') or '通知'
                hist = it.get('history') or [it.get('text') or '']
                fold_note = f'，⚠️系统折叠{it.get("folded_count")}条未全展开' if it.get('has_unexpanded_fold') else ''
                if len(hist) > 1:
                    joined_h = ' ； '.join(hist[-6:])
                    lines.append(f'- **[{app_lbl}] {title_lbl}**（共积攒 {len(hist)} 条{fold_note}）：{joined_h}')
                else:
                    lines.append(f'- **[{app_lbl}] {title_lbl}** ({it.get("time_bj", "")[-8:]}{fold_note})：{it.get("text", "")}')
        if recent_context and len(unseen) < 6:
            lines.append('### 🕒 最近 6 小时内已读通知留档：')
            for it in recent_context[-6:]:
                app_lbl = it.get('app') or it.get('package') or '应用'
                title_lbl = it.get('title') or '通知'
                lines.append(f'- [{app_lbl}] {title_lbl}：{it.get("text", "")[:100]}')
        return '\n'.join(lines)

    def mark_curiosity_digest_seen(self) -> int:
        """Mark currently visible unseen notifications as seen by curiosity after an explicit outcome."""
        self._ensure_initialized()
        inbox: list[dict[str, Any]] = self.store.state.get('notification_inbox', [])
        marked = 0
        for item in inbox:
            if not isinstance(item, dict) or self.match_filter(item) is not None:
                continue
            if not item.get('seen_by_curiosity'):
                item['seen_by_curiosity'] = True
                marked += 1
        if marked > 0:
            metrics = self.store.state['notification_pipeline_metrics']
            metrics['delivered_to_curiosity'] = int(metrics.get('delivered_to_curiosity') or 0) + marked
            self.store.save()
        return marked
