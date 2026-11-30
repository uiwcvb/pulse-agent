"""
[Module Responsibility]
FastAPI HTTP routes & ExtensionRegistry skill-tool hook for Bot Wardrobe,
`✦` Companion Currency & 0-Think Home Stage Micro-Reactions (`server/core/wardrobe_routes.py`).
"""
from __future__ import annotations

import asyncio
import base64
from typing import Any

from fastapi import Depends, HTTPException
from fastapi.responses import Response

from core.wardrobe_engine import (
    WardrobeToolPlugin,
    craft_custom_item,
    ensure_currency_state,
    get_wardrobe_snapshot,
    render_bot_mirror_preview_b64,
    trigger_home_react,
    wear_wardrobe_item,
)


def register_wardrobe_routes(app: Any, auth: Any, store: Any, brain: Any, harness: Any, sync_engine: Any = None) -> None:
    """Register `/api/bot/wardrobe*`, `/api/bot/home-react`, and the on-demand `wardrobe` skill tool."""
    if harness is not None and hasattr(harness, 'extension_registry'):
        harness.extension_registry.register_tool(WardrobeToolPlugin(brain))
    ensure_currency_state(store)

    @app.get('/api/bot/wardrobe', dependencies=[Depends(auth)])
    async def api_get_wardrobe(bot_id: str = 'companion'):
        return await asyncio.to_thread(get_wardrobe_snapshot, store, bot_id)

    @app.post('/api/bot/wardrobe/wear', dependencies=[Depends(auth)])
    async def api_wear_wardrobe(body: dict | None = None):
        b = body if isinstance(body, dict) else {}
        bot_id = str(b.get('bot_id') or 'companion').strip()
        def _do_wear():
            res = wear_wardrobe_item(
                store,
                bot_id,
                item_id=str(b.get('item_id') or '').strip(),
                slot=str(b.get('slot') or '').strip(),
                remove=bool(b.get('remove', False)),
            )
            if res.get('ok'):
                if sync_engine is not None:
                    sync_engine.record_event('bots_updated', source='all')
                res['snapshot'] = get_wardrobe_snapshot(store, bot_id)
            return res
        return await asyncio.to_thread(_do_wear)

    @app.post('/api/bot/wardrobe/craft', dependencies=[Depends(auth)])
    async def api_craft_wardrobe(body: dict | None = None):
        b = body if isinstance(body, dict) else {}
        bot_id = str(b.get('bot_id') or 'companion').strip()
        def _do_craft():
            res = craft_custom_item(
                store,
                bot_id,
                name=str(b.get('name') or ''),
                slot=str(b.get('slot') or 'hat'),
                layers=b.get('layers') if isinstance(b.get('layers'), list) else [],
                anchor=str(b.get('anchor') or 'top_crown'),
                inertia_weight=float(b.get('inertia_weight') or 0.68),
                follow_gaze=bool(b.get('follow_gaze', False)),
                idle_micro_anim=str(b.get('idle_micro_anim') or 'bob'),
                react_on_tap=str(b.get('react_on_tap') or 'bounce_wiggle'),
                auto_wear=bool(b.get('auto_wear', True)),
            )
            if res.get('ok'):
                if sync_engine is not None:
                    sync_engine.record_event('bots_updated', source='all')
                res['snapshot'] = get_wardrobe_snapshot(store, bot_id)
            return res
        return await asyncio.to_thread(_do_craft)

    @app.get('/api/bot/wardrobe/preview', dependencies=[Depends(auth)])
    async def api_wardrobe_preview(bot_id: str = 'companion', size: int = 320):
        try:
            eff_size = max(128, min(512, int(size or 320)))
            b64 = await asyncio.to_thread(render_bot_mirror_preview_b64, store, bot_id, size=eff_size)
            return Response(content=base64.b64decode(b64), media_type='image/png')
        except Exception as exc:
            raise HTTPException(500, f'预览渲染失败: {exc}')

    @app.post('/api/bot/home-react', dependencies=[Depends(auth)])
    async def api_bot_home_react(body: dict | None = None):
        b = body if isinstance(body, dict) else {}
        bot_id = str(b.get('bot_id') or 'companion').strip()
        gesture = str(b.get('gesture') or 'poke').strip()
        source = str(b.get('source') or 'phone').strip()
        detail = str(b.get('detail') or '').strip()
        return await trigger_home_react(brain, bot_id=bot_id, gesture=gesture, source=source, detail=detail)
