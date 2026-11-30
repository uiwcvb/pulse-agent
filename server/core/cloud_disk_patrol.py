"""
[Module Responsibility]
0-Token Cloud Computer Disk Patrol & Daily Blackboard Cleanup Nudge
(`server/core/cloud_disk_patrol.py`).

Periodically polls the cloud computer's `/disk/report` with zero LLM tokens.
When disk usage stays >= threshold (default 75%), posts a concise disk health sheet
to the shared blackboard `@mentioning` the bot that most recently used the cloud
computer (falling back to the primary companion bot), repeating at most once every
24 hours until disk usage drops back below the safe threshold.
"""
from __future__ import annotations

import logging
import time
from typing import Any

logger = logging.getLogger(__name__)

DEFAULT_DISK_THRESHOLD_PCT = 75.0
DAILY_COOLDOWN_SEC = 24 * 3600.0


def record_cloud_computer_actor(store: Any, bot_id: str) -> None:
    """Remember which bot most recently worked inside the cloud computer."""
    bid = str(bot_id or '').strip()
    if not bid or store is None:
        return
    try:
        with store.lock:
            patrol = store.state.setdefault('cloud_disk_patrol', {})
            if patrol.get('last_actor_bot_id') != bid:
                patrol['last_actor_bot_id'] = bid
                patrol['last_actor_at'] = time.time()
                store.save()
    except Exception:
        pass


def resolve_patrol_target_bot(store: Any) -> tuple[str, str]:
    """Return `(bot_id, bot_name)` of the target keeper bot (never `@everyone`)."""
    patrol = store.state.get('cloud_disk_patrol') if isinstance(store.state.get('cloud_disk_patrol'), dict) else {}
    assistants = [a for a in (store.state.get('assistants') or []) if isinstance(a, dict)]
    by_id = {str(a.get('id') or ''): a for a in assistants}
    for cand in (
        str(patrol.get('keeper_bot_id') or '').strip(),
        str(patrol.get('last_actor_bot_id') or '').strip(),
        str(store.state.get('primary_bot_id') or 'companion').strip(),
        'companion',
    ):
        if cand and cand in by_id:
            return cand, str(by_id[cand].get('name') or cand)
    if assistants:
        first = assistants[0]
        return str(first.get('id') or 'companion'), str(first.get('name') or '主助理')
    return 'companion', '主助理'


async def run_cloud_disk_patrol_once(
    store: Any,
    coordinator: Any,
    brain: Any,
    *,
    threshold_pct: float = DEFAULT_DISK_THRESHOLD_PCT,
    cooldown_sec: float = DAILY_COOLDOWN_SEC,
    now_ts: float | None = None,
) -> dict[str, Any]:
    """Check cloud disk usage and post a daily `@bot` blackboard nudge if >= threshold."""
    if coordinator is None or getattr(coordinator, 'client', None) is None:
        return {'ok': True, 'skipped': True, 'reason': 'no_computer_client'}
    try:
        rep = await coordinator.client.call('GET', '/disk/report')
    except Exception as exc:
        return {'ok': False, 'skipped': True, 'reason': f'unreachable:{str(exc)[:80]}'}
    if not isinstance(rep, dict) or not rep.get('ok'):
        return {'ok': False, 'skipped': True, 'reason': 'bad_report'}

    used_pct = float(rep.get('disk_used_pct') or 0.0)
    now = float(now_ts if now_ts is not None else time.time())
    with store.lock:
        patrol = store.state.setdefault('cloud_disk_patrol', {})
        eff_thresh = float(patrol.get('threshold_pct') or threshold_pct)
        patrol['last_checked_at'] = now
        patrol['last_used_pct'] = used_pct

        if used_pct < eff_thresh:
            if patrol.get('alert_active'):
                patrol['alert_active'] = False
                patrol['resolved_at'] = now
            store.save()
            return {'ok': True, 'triggered': False, 'used_pct': used_pct, 'threshold_pct': eff_thresh}

        last_nudged = float(patrol.get('last_nudged_at') or 0.0)
        if (now - last_nudged) < cooldown_sec:
            store.save()
            return {
                'ok': True,
                'triggered': False,
                'cooldown': True,
                'used_pct': used_pct,
                'next_nudge_in_sec': int(cooldown_sec - (now - last_nudged)),
            }

    bot_id, bot_name = resolve_patrol_target_bot(store)
    top_lines = [
        f"  - `{it.get('path')}` ({it.get('mb')} MB)"
        for it in (rep.get('top_items') or [])[:5]
    ]
    nudge_text = (
        f"@{bot_name} [云电脑磁盘每日巡检]\n"
        f"当前云电脑磁盘占用已达 **{used_pct:.1f}%**（已用 {rep.get('disk_used_gb')} / {rep.get('disk_total_gb')} GB，"
        f"剩余 {rep.get('disk_free_gb')} GB；缓存约 {rep.get('cache_mb')} MB；回收站 {rep.get('trash_count')} 项）。\n"
        + ("占用最高的目录/文件：\n" + "\n".join(top_lines) + "\n" if top_lines else "")
        + "请你自行清理云电脑小窝：缓存与临时安装包可直接删，疑旧项目先移入 `~/.trash` 回收站保留 7 天（勿碰运行中的服务与 `memory_vault`）。未降回安全水位前每天会自动提醒一次。"
    )

    posted = False
    try:
        if brain is not None and hasattr(brain, '_tool_blackboard'):
            await brain._tool_blackboard({
                'action': 'post',
                'text': nudge_text,
                'mentions': [f'@{bot_name}'],
                'topic': 'cloud_disk_patrol',
            })
            posted = True
    except Exception as exc:
        logger.warning('Cloud disk patrol blackboard post failed: %s', exc)

    with store.lock:
        patrol = store.state.setdefault('cloud_disk_patrol', {})
        patrol['alert_active'] = True
        patrol['last_nudged_at'] = now
        patrol['last_nudged_bot_id'] = bot_id
        store.save()

    return {
        'ok': True,
        'triggered': True,
        'posted': posted,
        'target_bot_id': bot_id,
        'target_bot_name': bot_name,
        'used_pct': used_pct,
    }
