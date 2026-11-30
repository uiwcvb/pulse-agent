"""
[Module Responsibility]
Visible Subtask Pipeline for Embedding Model Download & 4-Source Vector Synchronization
(`server/core/vector_sync_subtask.py`).

Wires vector model downloads and full/incremental 4-source vector indexing (`facts`,
`episodes`, `memories_v2`/`ltm`, `vault_notes`) into the shared `subtask_runner`
lifecycle so Android & PC subtask drawers display real-time progress bars, stages,
cancel/resume controls, and completion notifications.
"""
from __future__ import annotations

import asyncio
import logging
import secrets
import time
from typing import Any

logger = logging.getLogger(__name__)


async def _run_vector_sync_worker(
    brain: Any,
    *,
    task_id: str,
    title: str,
    parent_bot_id: str,
    parent_source: str,
    tier: str | None = None,
    activate: bool = False,
    batch_size: int = 8,
    notify_parent: bool = False,
) -> dict[str, Any]:
    from core.memory_vector_sync import compute_memory_attention, reindex_all_vectors
    from core.subtask_runner import (
        _ACTIVE_TASKS,
        _CANCEL_FLAGS,
        _broadcast_subtask,
        _notify_parent_bot_only,
        get_subtask_store,
    )

    store = get_subtask_store(brain)
    loop = asyncio.get_running_loop()
    last_emit = [0.0]

    async def _push(
        *,
        stage_idx: int,
        stage_label: str,
        sub_done: int,
        sub_total: int,
        progress_pct: int,
        step_msg: str = '',
        tool_name: str = 'vector_sync',
    ) -> None:
        if step_msg:
            store.append_step(task_id, tool=tool_name, stage=stage_label, ok=True, result=step_msg)
        updated = store.update_progress(
            task_id,
            stage_idx=stage_idx,
            stage_total=4,
            stage_label=stage_label,
            sub_done=sub_done,
            sub_total=sub_total,
            progress_pct=max(0, min(100, int(progress_pct))),
            steps_executed=stage_idx,
            last_output=step_msg or stage_label,
        )
        if updated:
            await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': updated})

    try:
        eng = brain.memory_engine.get_embedding_engine()
        target_tier = str(tier or '').strip() or eng.active_tier()

        # Stage 1: Model readiness / download
        await _push(
            stage_idx=1,
            stage_label=f'检查/准备向量模型 ({target_tier})',
            sub_done=0,
            sub_total=1,
            progress_pct=5,
            step_msg=f'开始检查向量模型：{target_tier}',
            tool_name='embedding_download',
        )
        if target_tier not in ('off', 'api') and not eng.is_local_model_installed(target_tier):
            dl = await asyncio.to_thread(eng.download_tier_model, target_tier)
            if not dl.get('ok'):
                err = str(dl.get('error') or '向量模型下载失败')[:300]
                store.append_step(task_id, tool='embedding_download', stage='模型下载失败', ok=False, error=err)
                fin = store.finish_run(task_id, status='failed', last_error=err)
                if fin:
                    await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': fin})
                return {'ok': False, 'task_id': task_id, 'error': err}
        if tier and activate and getattr(brain, 'store', None) is not None:
            brain.store.update_config({'embedding_tier': target_tier}, source_tag='subtask:vector_sync')

        if _CANCEL_FLAGS.get(task_id):
            fin = store.finish_run(task_id, status='cancelled', result_summary='用户已取消向量同步')
            if fin:
                await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': fin})
            return {'ok': False, 'cancelled': True, 'task_id': task_id}

        await _push(
            stage_idx=1,
            stage_label=f'模型就绪 ({eng.active_model_id()})',
            sub_done=1,
            sub_total=1,
            progress_pct=12,
            step_msg=f'向量模型已就绪：{eng.active_model_id()}',
            tool_name='embedding_download',
        )

        # Stages 2..4: Core (facts+episodes), LTM (memories_v2), Vault (notes)
        phase_meta = {
            'core': (2, '同步核心事实与情景', 12, 34),
            'ltm': (3, '同步长期经验 (memories_v2)', 34, 72),
            'vault': (4, '同步记忆笔记库 (vault)', 72, 98),
        }
        seen_phase: set[str] = set()

        def _sync_progress_cb(phase: str, done: int, total: int) -> None:
            st_idx, label_base, p_start, p_end = phase_meta.get(phase, (4, '同步向量', 75, 98))
            now = time.monotonic()
            first_hit = phase not in seen_phase
            finished_hit = total == 0 or done >= total
            if not first_hit and not finished_hit and (now - last_emit[0]) < 1.2:
                return
            seen_phase.add(phase)
            last_emit[0] = now
            ratio = 1.0 if total <= 0 else min(1.0, max(0.0, done / float(total)))
            pct = int(p_start + (p_end - p_start) * ratio)
            stage_lbl = f'{label_base} ({done}/{total})' if total > 0 else f'{label_base} (已是最新)'
            step_msg = f'{stage_lbl}' if (first_hit or finished_hit) else ''
            try:
                fut = asyncio.run_coroutine_threadsafe(
                    _push(
                        stage_idx=st_idx,
                        stage_label=stage_lbl,
                        sub_done=done,
                        sub_total=max(1, total),
                        progress_pct=pct,
                        step_msg=step_msg,
                    ),
                    loop,
                )
                fut.result(timeout=5.0)
            except Exception:
                pass

        res = await asyncio.to_thread(
            reindex_all_vectors,
            brain.memory_engine,
            batch_size=max(1, int(batch_size or 8)),
            progress_cb=_sync_progress_cb,
            cancel_check=lambda: bool(_CANCEL_FLAGS.get(task_id)),
        )

        if res.get('cancelled') or _CANCEL_FLAGS.get(task_id):
            att = compute_memory_attention(brain.memory_engine, force=True)
            msg = (
                f"向量同步已暂停（已落盘 {res.get('indexed_total', 0)} 条，剩余待同步 {att.get('unvectorized_count', 0)} 条，可随时点恢复续传）"
            )
            fin = store.finish_run(task_id, status='cancelled', result_summary=msg, last_error='')
            if fin:
                await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': fin})
            return {'ok': False, 'cancelled': True, 'task_id': task_id, 'attention': att}

        if not res.get('ok'):
            err = str(res.get('error') or '向量同步失败')[:300]
            store.append_step(task_id, tool='vector_sync', stage='向量同步失败', ok=False, error=err)
            fin = store.finish_run(task_id, status='failed', last_error=err)
            if fin:
                await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': fin})
            return {'ok': False, 'task_id': task_id, 'error': err}

        att = res.get('attention') or compute_memory_attention(brain.memory_engine, force=True)
        summary = (
            f"模型 {res.get('model_id') or eng.active_model_id()} 向量同步完成："
            f"本次新增/更新 {res.get('indexed_total', 0)} 条"
            f"（事实/情景 {res.get('indexed_core', 0)} · 长期经验 {res.get('indexed_ltm', 0)} · 笔记 {res.get('indexed_vault', 0)}），"
            f"当前总覆盖 {att.get('vectorized_count', 0)}/{att.get('total_items', 0)}，待同步 {att.get('unvectorized_count', 0)} 条。"
        )
        store.append_step(task_id, tool='vector_sync', stage='向量同步完成', ok=True, result=summary)
        fin = store.finish_run(
            task_id,
            status='completed',
            result_summary=summary,
            metrics={
                'model_id': res.get('model_id') or eng.active_model_id(),
                'indexed_core': int(res.get('indexed_core') or 0),
                'indexed_ltm': int(res.get('indexed_ltm') or 0),
                'indexed_vault': int(res.get('indexed_vault') or 0),
                'indexed_total': int(res.get('indexed_total') or 0),
                'unvectorized_count': int(att.get('unvectorized_count') or 0),
                'vectorized_count': int(att.get('vectorized_count') or 0),
                'total_items': int(att.get('total_items') or 0),
            },
        )
        if fin:
            await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': fin})
        if notify_parent:
            await _notify_parent_bot_only(
                brain,
                task_id=task_id,
                title=title,
                parent_bot_id=parent_bot_id,
                parent_source=parent_source,
                status='completed',
                summary=summary,
            )
        return {**res, 'ok': True, 'task_id': task_id, 'title': title, 'result_summary': summary, 'subtask': fin}
    except Exception as exc:
        err_s = str(exc)[:300] or type(exc).__name__
        logger.warning('Vector sync subtask %s failed: %s', task_id, exc, exc_info=True)
        store.append_step(task_id, tool='vector_sync', stage='异常中断', ok=False, error=err_s)
        fin = store.finish_run(task_id, status='failed', last_error=err_s)
        if fin:
            await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': fin})
        return {'ok': False, 'task_id': task_id, 'error': err_s}
    finally:
        _ACTIVE_TASKS.pop(task_id, None)
        _CANCEL_FLAGS.pop(task_id, None)


async def spawn_vector_sync_subtask(
    brain: Any,
    *,
    parent_bot_id: str = 'companion',
    parent_source: str = 'phone',
    tier: str | None = None,
    activate: bool = False,
    batch_size: int = 8,
    resume_from_task_id: str = '',
    title: str = '',
) -> dict[str, Any]:
    from core.subtask_runner import (
        _ACTIVE_TASKS,
        _CANCEL_FLAGS,
        _broadcast_subtask,
        get_subtask_store,
    )

    store = get_subtask_store(brain)
    # Deduplicate: if a vector_sync subtask is already running, return it directly
    for r in store.list_runs(limit=20):
        if r.get('preset') == 'vector_sync' and r.get('status') == 'running':
            tid = str(r.get('task_id') or '')
            if tid in _ACTIVE_TASKS and not _ACTIVE_TASKS[tid].done():
                return {
                    'ok': True,
                    'async': True,
                    'already_running': True,
                    'task_id': tid,
                    'title': r.get('title') or '向量记忆同步',
                    'preset': 'vector_sync',
                    'status': 'running',
                    'subtask': r,
                }

    eng = brain.memory_engine.get_embedding_engine()
    eff_tier = str(tier or '').strip() or eng.active_tier()
    eff_title = title or f'向量同步整理 ({eff_tier})'
    task_id = resume_from_task_id if (resume_from_task_id and store.get_run(resume_from_task_id)) else ('sub-' + secrets.token_hex(5))
    if resume_from_task_id and store.get_run(resume_from_task_id):
        run_obj = store.update_progress(task_id, status='running', last_error='', stage_label='恢复增量向量同步中')
    else:
        run_obj = store.create_run(
            task_id=task_id,
            title=eff_title,
            preset='vector_sync',
            goal=f'全量/增量同步 4 源向量索引（facts/episodes/memories_v2/vault）至 {eff_tier}',
            parent_bot_id=parent_bot_id,
            parent_source=parent_source,
            model=eff_tier,
            stage_total=4,
            max_steps=4,
        )
    _CANCEL_FLAGS[task_id] = False
    if run_obj:
        await _broadcast_subtask(brain, {'type': 'subtask_update', 'subtask': run_obj})
    bg = asyncio.create_task(
        _run_vector_sync_worker(
            brain,
            task_id=task_id,
            title=eff_title,
            parent_bot_id=parent_bot_id,
            parent_source=parent_source,
            tier=tier,
            activate=activate,
            batch_size=batch_size,
            notify_parent=False,
        ),
        name=f'subtask:{task_id}',
    )
    _ACTIVE_TASKS[task_id] = bg
    return {
        'ok': True,
        'async': True,
        'task_id': task_id,
        'title': eff_title,
        'preset': 'vector_sync',
        'status': 'running',
        'parent_bot_id': parent_bot_id,
        'parent_source': parent_source,
        'subtask': run_obj,
    }
