"""
[Module Responsibility]
Living Bot Wardrobe, Mirror Preview Rasterizer, `✦` Companion Currency & 0-Think Home Reaction Engine
(`server/core/wardrobe_engine.py`).

Implements:
1. 5-slot vector wardrobe (`finish`, `hat`, `eyewear`, `accessory`, `aura`) + open custom SVG Path crafting
   with skeletal motion bindings (`anchor`, `inertia_weight`, `follow_gaze`, `idle_micro_anim`, `react_on_tap`).
2. `✦` companion currency with historical veteran backfill and strict atomic `✦ 100` cost gate for custom crafting.
3. Server-side mirror preview renderer (`render_bot_mirror_preview_b64`) returning real PNG `image_url` to AI
   after every wear/craft action so the model can visually inspect and refine its own appearance.
4. 0-think real AI home-stage micro-reaction (`/api/bot/home-react`) with 7-day anti-repetition history
   and QQ-poke-style minimalist centered chat timeline trace (`kind="home_interaction"`).
"""
from __future__ import annotations

import base64
import io
import math
import re
import secrets
import time
from datetime import datetime
from typing import Any

from core.interfaces import ToolPlugin
from storage import normalize_node_source
from vault_manager import TZ, now_iso

CUSTOM_CRAFT_COST = 100
HOME_REACT_HISTORY_DAYS = 7
MILESTONE_DAYS = (7, 30, 100, 200, 365)
MILESTONE_REWARDS = {7: 80, 30: 150, 100: 300, 200: 400, 365: 600}

VALID_SLOTS = ('finish', 'hat', 'eyewear', 'accessory', 'aura')
VALID_ANCHORS = ('top_crown', 'ear_left', 'ear_right', 'eyes_bridge', 'cheek_side', 'side_hand', 'orbit_aura')
VALID_IDLE_ANIMS = ('none', 'ear_twitch', 'bob', 'steam', 'pulse', 'spin')
VALID_REACT_ANIMS = ('bounce_wiggle', 'glow', 'tilt', 'spin', 'twitch')

BOT_SHAPE_PATHS: dict[str, str] = {
    'flower': 'M50 4 C61 4 64 17 73 20 C82 23 93 16 97 25 C101 35 89 43 89 52 C89 61 100 68 95 78 C90 87 78 81 70 86 C62 91 61 98 50 98 C39 98 38 91 30 86 C22 81 10 87 5 78 C0 68 11 61 11 52 C11 43 -1 35 3 25 C7 16 18 23 27 20 C36 17 39 4 50 4 Z',
    'circle': 'M50 5 A45 45 0 1 0 50 95 A45 45 0 1 0 50 5 Z',
    'oval': 'M50 14 A44 36 0 1 0 50 86 A44 36 0 1 0 50 14 Z',
    'square': 'M22 8 H78 A14 14 0 0 1 92 22 V78 A14 14 0 0 1 78 92 H22 A14 14 0 0 1 8 78 V22 A14 14 0 0 1 22 8 Z',
    'pill': 'M34 6 H66 A28 28 0 0 1 94 34 V66 A28 28 0 0 1 66 94 H34 A28 28 0 0 1 6 66 V34 A28 28 0 0 1 34 6 Z',
    'triangle': 'M50 8 L92 84 A6 6 0 0 1 87 93 H13 A6 6 0 0 1 8 84 Z',
    'diamond': 'M50 5 L95 50 L50 95 L5 50 Z',
    'star': 'M50 6 L61 36 L93 38 L68 58 L76 90 L50 72 L24 90 L32 58 L7 38 L39 36 Z',
    'drop': 'M50 5 C71 29 88 47 88 67 A38 38 0 1 1 12 67 C12 47 29 29 50 5 Z',
    'whale': 'M14 58 C14 33 34 18 58 20 C76 22 88 35 90 52 C93 48 97 42 98 36 C99 47 95 59 86 64 C82 77 66 85 46 85 C26 85 14 74 14 58 Z',
    'whalechan': 'M50 6 C74 6 94 26 94 50 C94 74 74 94 50 94 C26 94 6 74 6 50 C6 26 26 6 50 6 Z',
}

PRESET_CATALOG: dict[str, dict[str, Any]] = {
    # 1. Body Finishes
    'finish_matte': {'id': 'finish_matte', 'name': '经典哑光', 'slot': 'finish', 'cost': 0, 'anchor': 'orbit_aura', 'inertia_weight': 0.0, 'idle_micro_anim': 'none', 'react_on_tap': 'glow', 'layers': []},
    'finish_glass': {'id': 'finish_glass', 'name': '液态果冻玻璃', 'slot': 'finish', 'cost': 60, 'anchor': 'orbit_aura', 'inertia_weight': 0.0, 'idle_micro_anim': 'pulse', 'react_on_tap': 'glow', 'layers': []},
    'finish_outline': {'id': 'finish_outline', 'name': '极简细线描边', 'slot': 'finish', 'cost': 40, 'anchor': 'orbit_aura', 'inertia_weight': 0.0, 'idle_micro_anim': 'none', 'react_on_tap': 'glow', 'layers': []},
    'finish_aurora': {'id': 'finish_aurora', 'name': '柔光双色渐变', 'slot': 'finish', 'cost': 80, 'anchor': 'orbit_aura', 'inertia_weight': 0.0, 'idle_micro_anim': 'pulse', 'react_on_tap': 'glow', 'layers': []},
    # 2. Hats / Headwear
    'hat_fox_ears': {
        'id': 'hat_fox_ears', 'name': '白狐耳发箍', 'slot': 'hat', 'cost': 0,
        'anchor': 'top_crown', 'inertia_weight': 0.72, 'follow_gaze': False,
        'idle_micro_anim': 'ear_twitch', 'react_on_tap': 'twitch',
        'layers': [
            {'path': 'M22 26 L16 -4 L40 16 Z', 'fill': '#F8FAFC', 'stroke': '#334155', 'strokeWidth': 1.8},
            {'path': 'M24 21 L20 3 L35 16 Z', 'fill': '#FDA4AF'},
            {'path': 'M78 26 L84 -4 L60 16 Z', 'fill': '#F8FAFC', 'stroke': '#334155', 'strokeWidth': 1.8},
            {'path': 'M76 21 L80 3 L65 16 Z', 'fill': '#FDA4AF'},
        ],
    },
    'hat_cat_ears': {
        'id': 'hat_cat_ears', 'name': '猫耳发箍', 'slot': 'hat', 'cost': 0,
        'anchor': 'top_crown', 'inertia_weight': 0.65, 'follow_gaze': False,
        'idle_micro_anim': 'ear_twitch', 'react_on_tap': 'twitch',
        'layers': [
            {'path': 'M24 24 L21 3 L41 16 Z', 'fill': '#1E293B'},
            {'path': 'M26 20 L24 9 L36 16 Z', 'fill': '#F9A8D4'},
            {'path': 'M76 24 L79 3 L59 16 Z', 'fill': '#1E293B'},
            {'path': 'M74 20 L76 9 L64 16 Z', 'fill': '#F9A8D4'},
        ],
    },
    'hat_beret': {
        'id': 'hat_beret', 'name': '极简贝雷帽', 'slot': 'hat', 'cost': 0,
        'anchor': 'top_crown', 'inertia_weight': 0.68, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M18 20 C24 2 76 0 82 18 C72 24 28 24 18 20 Z', 'fill': '#1F2937'},
            {'path': 'M48 4 L52 -3 L55 5 Z', 'fill': '#1F2937'},
        ],
    },
    'hat_crown': {
        'id': 'hat_crown', 'name': '精致小皇冠', 'slot': 'hat', 'cost': 50,
        'anchor': 'top_crown', 'inertia_weight': 0.78, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M32 18 L34 2 L44 11 L50 -2 L56 11 L66 2 L68 18 Z', 'fill': '#FACC15', 'stroke': '#CA8A04', 'strokeWidth': 1.4},
        ],
    },
    'hat_headphones': {
        'id': 'hat_headphones', 'name': '头戴式耳机', 'slot': 'hat', 'cost': 40,
        'anchor': 'top_crown', 'inertia_weight': 0.50, 'follow_gaze': False,
        'idle_micro_anim': 'pulse', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M10 46 C10 10 90 10 90 46', 'fill': 'none', 'stroke': '#1E293B', 'strokeWidth': 4.2},
            {'path': 'M4 38 H14 V58 H4 Z', 'fill': '#334155'},
            {'path': 'M86 38 H96 V58 H86 Z', 'fill': '#334155'},
        ],
    },
    'hat_sprout': {
        'id': 'hat_sprout', 'name': '嫩叶小芽', 'slot': 'hat', 'cost': 0,
        'anchor': 'top_crown', 'inertia_weight': 0.85, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M50 14 L50 -2', 'fill': 'none', 'stroke': '#22C55E', 'strokeWidth': 2.4},
            {'path': 'M50 2 C40 -6 32 -2 38 6 C43 10 48 6 50 2 Z', 'fill': '#4ADE80'},
            {'path': 'M50 0 C60 -8 68 -4 62 4 C57 8 52 4 50 0 Z', 'fill': '#22C55E'},
        ],
    },
    'hat_sleep_cap': {
        'id': 'hat_sleep_cap', 'name': '星夜睡帽', 'slot': 'hat', 'cost': 0,
        'anchor': 'top_crown', 'inertia_weight': 0.80, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M22 20 C34 -4 64 -2 82 14 L88 26 L68 18 C52 22 34 22 22 20 Z', 'fill': '#6366F1'},
            {'path': 'M84 23 A5 5 0 1 0 94 23 A5 5 0 1 0 84 23 Z', 'fill': '#F8FAFC'},
        ],
    },
    'hat_bow': {
        'id': 'hat_bow', 'name': '蝴蝶结', 'slot': 'hat', 'cost': 0,
        'anchor': 'top_crown', 'inertia_weight': 0.72, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M50 12 L34 3 L36 19 Z', 'fill': '#FB7185'},
            {'path': 'M50 12 L66 3 L64 19 Z', 'fill': '#FB7185'},
            {'path': 'M46 9 H54 V16 H46 Z', 'fill': '#E11D48'},
        ],
    },
    'hat_halo': {
        'id': 'hat_halo', 'name': '极细光环', 'slot': 'hat', 'cost': 80,
        'anchor': 'top_crown', 'inertia_weight': 0.88, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'glow',
        'layers': [
            {'path': 'M26 2 A24 5 0 1 0 74 2 A24 5 0 1 0 26 2 Z', 'fill': 'none', 'stroke': '#FDE047', 'strokeWidth': 2.6},
        ],
    },
    # 3. Eyewear
    'eye_round': {
        'id': 'eye_round', 'name': '复古圆框眼镜', 'slot': 'eyewear', 'cost': 0,
        'anchor': 'eyes_bridge', 'inertia_weight': 0.25, 'follow_gaze': True,
        'idle_micro_anim': 'none', 'react_on_tap': 'tilt',
        'layers': [
            {'path': 'M36 44 A9 9 0 1 0 54 44 A9 9 0 1 0 36 44 Z', 'fill': 'none', 'stroke': '#1E293B', 'strokeWidth': 2.2},
            {'path': 'M58 37 A9 9 0 1 0 76 37 A9 9 0 1 0 58 37 Z', 'fill': 'none', 'stroke': '#1E293B', 'strokeWidth': 2.2},
            {'path': 'M53 41 L59 39', 'fill': 'none', 'stroke': '#1E293B', 'strokeWidth': 2.0},
        ],
    },
    'eye_sunglasses': {
        'id': 'eye_sunglasses', 'name': '酷黑墨镜', 'slot': 'eyewear', 'cost': 30,
        'anchor': 'eyes_bridge', 'inertia_weight': 0.28, 'follow_gaze': True,
        'idle_micro_anim': 'none', 'react_on_tap': 'tilt',
        'layers': [
            {'path': 'M34 39 L53 33 L55 46 L37 51 Z', 'fill': '#0F172A'},
            {'path': 'M57 32 L76 26 L78 39 L60 44 Z', 'fill': '#0F172A'},
            {'path': 'M52 36 L58 34', 'fill': 'none', 'stroke': '#0F172A', 'strokeWidth': 2.4},
        ],
    },
    'eye_monocle': {
        'id': 'eye_monocle', 'name': '优雅单片镜', 'slot': 'eyewear', 'cost': 50,
        'anchor': 'eyes_bridge', 'inertia_weight': 0.32, 'follow_gaze': True,
        'idle_micro_anim': 'none', 'react_on_tap': 'tilt',
        'layers': [
            {'path': 'M57 37 A9.5 9.5 0 1 0 76 37 A9.5 9.5 0 1 0 57 37 Z', 'fill': 'none', 'stroke': '#EAB308', 'strokeWidth': 2.1},
            {'path': 'M75 42 C80 54 78 68 74 78', 'fill': 'none', 'stroke': '#EAB308', 'strokeWidth': 1.2},
        ],
    },
    'eye_bandaid': {
        'id': 'eye_bandaid', 'name': '元气创可贴', 'slot': 'eyewear', 'cost': 0,
        'anchor': 'cheek_side', 'inertia_weight': 0.22, 'follow_gaze': True,
        'idle_micro_anim': 'none', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M24 58 L38 52 L41 59 L27 65 Z', 'fill': '#FDE68A', 'stroke': '#D97706', 'strokeWidth': 1.1},
        ],
    },
    # 4. Accessories
    'acc_coffee': {
        'id': 'acc_coffee', 'name': '小咖啡杯', 'slot': 'accessory', 'cost': 0,
        'anchor': 'side_hand', 'inertia_weight': 0.60, 'follow_gaze': False,
        'idle_micro_anim': 'steam', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M78 66 H94 L92 84 H80 Z', 'fill': '#F8FAFC', 'stroke': '#334155', 'strokeWidth': 1.6},
            {'path': 'M93 70 C99 70 99 79 93 79', 'fill': 'none', 'stroke': '#334155', 'strokeWidth': 1.6},
        ],
    },
    'acc_bowtie': {
        'id': 'acc_bowtie', 'name': '绅士领结', 'slot': 'accessory', 'cost': 0,
        'anchor': 'cheek_side', 'inertia_weight': 0.55, 'follow_gaze': False,
        'idle_micro_anim': 'none', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M50 86 L36 79 L36 93 Z', 'fill': '#EF4444'},
            {'path': 'M50 86 L64 79 L64 93 Z', 'fill': '#EF4444'},
            {'path': 'M47 83 H53 V89 H47 Z', 'fill': '#B91C1C'},
        ],
    },
    'acc_scarf': {
        'id': 'acc_scarf', 'name': '暖冬围巾', 'slot': 'accessory', 'cost': 0,
        'anchor': 'cheek_side', 'inertia_weight': 0.65, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M20 76 C36 86 64 86 80 76 L78 86 C62 94 38 94 22 86 Z', 'fill': '#F97316'},
            {'path': 'M62 84 L72 82 L75 98 L65 98 Z', 'fill': '#EA580C'},
        ],
    },
    'acc_laptop': {
        'id': 'acc_laptop', 'name': '迷你代码屏', 'slot': 'accessory', 'cost': 30,
        'anchor': 'side_hand', 'inertia_weight': 0.45, 'follow_gaze': False,
        'idle_micro_anim': 'pulse', 'react_on_tap': 'glow',
        'layers': [
            {'path': 'M72 64 H96 V80 H72 Z', 'fill': '#0F172A', 'stroke': '#38BDF8', 'strokeWidth': 1.4},
            {'path': 'M68 81 H98 L96 85 H70 Z', 'fill': '#64748B'},
        ],
    },
    'acc_cloud': {
        'id': 'acc_cloud', 'name': '随身小云朵', 'slot': 'accessory', 'cost': 30,
        'anchor': 'side_hand', 'inertia_weight': 0.85, 'follow_gaze': False,
        'idle_micro_anim': 'bob', 'react_on_tap': 'bounce_wiggle',
        'layers': [
            {'path': 'M76 26 C76 20 84 18 88 22 C93 20 98 25 96 30 H76 Z', 'fill': '#E0F2FE', 'stroke': '#7DD3FC', 'strokeWidth': 1.2},
        ],
    },
    # 5. Aura
    'aura_soft_glow': {'id': 'aura_soft_glow', 'name': '极光柔晕', 'slot': 'aura', 'cost': 60, 'anchor': 'orbit_aura', 'inertia_weight': 0.3, 'idle_micro_anim': 'pulse', 'react_on_tap': 'glow', 'layers': []},
    'aura_star_orbit': {'id': 'aura_star_orbit', 'name': '细星轨微粒', 'slot': 'aura', 'cost': 80, 'anchor': 'orbit_aura', 'inertia_weight': 0.4, 'idle_micro_anim': 'spin', 'react_on_tap': 'spin', 'layers': []},
    'aura_sun_ripple': {'id': 'aura_sun_ripple', 'name': '暖阳波纹', 'slot': 'aura', 'cost': 60, 'anchor': 'orbit_aura', 'inertia_weight': 0.3, 'idle_micro_anim': 'pulse', 'react_on_tap': 'glow', 'layers': []},
    'aura_rain': {'id': 'aura_rain', 'name': '极简小雨丝', 'slot': 'aura', 'cost': 50, 'anchor': 'orbit_aura', 'inertia_weight': 0.4, 'idle_micro_anim': 'bob', 'react_on_tap': 'glow', 'layers': []},
}


def _today_key() -> str:
    return datetime.now(TZ).strftime('%Y-%m-%d')


def ensure_currency_state(store: Any) -> dict[str, Any]:
    """Ensure `store.state['companion_currency']` exists with one-time veteran backfill."""
    cur = store.state.get('companion_currency')
    now_ts = time.time()
    if isinstance(cur, dict) and cur.get('initialized'):
        first_ts = float(cur.get('first_seen_ts') or now_ts)
        days = max(1, int((now_ts - first_ts) // 86400) + 1)
        cur['companion_days'] = days
        claimed = set(int(x) for x in (cur.get('milestones_claimed') or []) if str(x).isdigit())
        added = 0
        for m in MILESTONE_DAYS:
            if days >= m and m not in claimed:
                claimed.add(m)
                added += MILESTONE_REWARDS[m]
        if added > 0:
            cur['balance'] = int(cur.get('balance') or 0) + added
            cur['total_earned'] = int(cur.get('total_earned') or 0) + added
            cur['milestones_claimed'] = sorted(claimed)
            store.save()
        return cur

    # First-time veteran backfill from existing message history
    msgs = store.state.get('messages') if isinstance(store.state.get('messages'), list) else []
    earliest_ts = now_ts
    for m in msgs:
        if isinstance(m, dict):
            ts = float(m.get('created_at') or m.get('created') or 0.0)
            if ts > 1_500_000_000 and ts < earliest_ts:
                earliest_ts = ts
    days = max(1, int((now_ts - earliest_ts) // 86400) + 1)
    claimed = [m for m in MILESTONE_DAYS if days >= m]
    milestone_bonus = sum(MILESTONE_REWARDS[m] for m in claimed)
    # Generous veteran backfill so existing long-time owners immediately feel their seniority
    chat_bonus = min(600, len(msgs) // 2)
    initial_balance = max(120, 100 + milestone_bonus + chat_bonus)
    cur = {
        'initialized': True,
        'symbol': '✦',
        'balance': int(initial_balance),
        'total_earned': int(initial_balance),
        'total_spent': 0,
        'first_seen_ts': earliest_ts,
        'companion_days': days,
        'milestones_claimed': claimed,
        'daily_earned': {},
        'unlocked_presets': [k for k, v in PRESET_CATALOG.items() if int(v.get('cost') or 0) == 0],
        'custom_items': [],
    }
    store.state['companion_currency'] = cur
    store.save()
    return cur


def award_companion_currency(store: Any, amount: int, reason: str = 'chat', *, daily_cap: int = 80) -> int:
    """Award natural companion `✦` with gentle daily cap (never noisy or grindy)."""
    amt = max(0, int(amount or 0))
    if amt <= 0:
        return 0
    cur = ensure_currency_state(store)
    dk = _today_key()
    daily_map = cur.setdefault('daily_earned', {})
    # Keep only last 14 days
    if len(daily_map) > 14:
        for old_k in sorted(daily_map.keys())[:-14]:
            daily_map.pop(old_k, None)
    so_far = int(daily_map.get(dk) or 0)
    grant = min(amt, max(0, daily_cap - so_far))
    if grant <= 0:
        return 0
    daily_map[dk] = so_far + grant
    cur['balance'] = int(cur.get('balance') or 0) + grant
    cur['total_earned'] = int(cur.get('total_earned') or 0) + grant
    store.save()
    return grant


def _find_bot(store: Any, bot_id: str) -> dict[str, Any] | None:
    bid = str(bot_id or '').strip()
    assistants = store.state.get('assistants') or []
    for b in assistants:
        if isinstance(b, dict) and str(b.get('id') or '') == bid:
            return b
    return assistants[0] if assistants and isinstance(assistants[0], dict) else None


def get_bot_wardrobe(bot: dict[str, Any]) -> dict[str, str]:
    raw = bot.get('wardrobe') if isinstance(bot.get('wardrobe'), dict) else {}
    return {slot: str(raw.get(slot) or '').strip() for slot in VALID_SLOTS if str(raw.get(slot) or '').strip()}


def get_item_definition(store: Any, item_id: str) -> dict[str, Any] | None:
    iid = str(item_id or '').strip()
    if not iid:
        return None
    if iid in PRESET_CATALOG:
        return PRESET_CATALOG[iid]
    cur = ensure_currency_state(store)
    for it in (cur.get('custom_items') or []):
        if isinstance(it, dict) and str(it.get('id') or '') == iid:
            return it
    return None


def get_wardrobe_snapshot(store: Any, bot_id: str) -> dict[str, Any]:
    cur = ensure_currency_state(store)
    bot = _find_bot(store, bot_id)
    equipped = get_bot_wardrobe(bot) if bot else {}
    unlocked = set(cur.get('unlocked_presets') or [])
    for k, v in PRESET_CATALOG.items():
        if int(v.get('cost') or 0) == 0:
            unlocked.add(k)
    presets = [
        {**v, 'unlocked': (k in unlocked), 'is_custom': False}
        for k, v in PRESET_CATALOG.items()
    ]
    customs = [{**it, 'unlocked': True, 'is_custom': True} for it in (cur.get('custom_items') or []) if isinstance(it, dict)]
    return {
        'ok': True,
        'bot_id': str(bot.get('id') or bot_id) if bot else bot_id,
        'bot_name': str(bot.get('name') or 'Bot') if bot else 'Bot',
        'equipped': equipped,
        'currency': {
            'symbol': '✦',
            'balance': int(cur.get('balance') or 0),
            'companion_days': int(cur.get('companion_days') or 1),
            'milestones_claimed': list(cur.get('milestones_claimed') or []),
            'custom_craft_cost': CUSTOM_CRAFT_COST,
            'custom_count': len(customs),
        },
        'presets': presets,
        'custom_items': customs,
    }


def wear_wardrobe_item(store: Any, bot_id: str, *, item_id: str = '', slot: str = '', remove: bool = False) -> dict[str, Any]:
    cur = ensure_currency_state(store)
    bot = _find_bot(store, bot_id)
    if bot is None:
        return {'ok': False, 'error': f'未找到 Bot: {bot_id}'}
    w = dict(get_bot_wardrobe(bot))
    if remove:
        target_slot = str(slot or '').strip().lower()
        if not target_slot and item_id:
            defn = get_item_definition(store, item_id)
            if defn:
                target_slot = str(defn.get('slot') or '')
        if target_slot not in VALID_SLOTS:
            return {'ok': False, 'error': f'无效槽位: {target_slot}（支持 {", ".join(VALID_SLOTS)}）'}
        removed_id = w.pop(target_slot, '')
        bot['wardrobe'] = w
        store.save()
        return {'ok': True, 'action': 'remove', 'slot': target_slot, 'removed_id': removed_id, 'equipped': w, 'balance': int(cur['balance'])}

    defn = get_item_definition(store, item_id)
    if defn is None:
        return {'ok': False, 'error': f'未找到装扮单品: {item_id}'}
    target_slot = str(defn.get('slot') or 'hat')
    unlocked = set(cur.get('unlocked_presets') or [])
    cost = int(defn.get('cost') or 0)
    if item_id in PRESET_CATALOG and cost > 0 and item_id not in unlocked:
        bal = int(cur.get('balance') or 0)
        if bal < cost:
            return {
                'ok': False,
                'error': 'insufficient_currency',
                'message': f'✦ 余额不足：解锁「{defn.get("name")}」需要 ✦ {cost}，当前仅有 ✦ {bal}',
                'balance': bal,
                'required': cost,
            }
        cur['balance'] = bal - cost
        cur['total_spent'] = int(cur.get('total_spent') or 0) + cost
        unlocked.add(item_id)
        cur['unlocked_presets'] = sorted(unlocked)

    w[target_slot] = item_id
    bot['wardrobe'] = w
    store.save()
    return {
        'ok': True,
        'action': 'wear',
        'item_id': item_id,
        'item_name': str(defn.get('name') or item_id),
        'slot': target_slot,
        'equipped': w,
        'balance': int(cur['balance']),
    }


def _sanitize_layers(raw_layers: Any) -> list[dict[str, Any]]:
    if not isinstance(raw_layers, list):
        return []
    out: list[dict[str, Any]] = []
    for ly in raw_layers[:12]:
        if not isinstance(ly, dict):
            continue
        path = str(ly.get('path') or '').strip()
        if not path or len(path) > 1200 or not re.match(r'^[Mm][0-9eE.,\s+\-AaCcHhLlMmQqSsTtVvZz]+$', path):
            continue
        fill = str(ly.get('fill') or 'none').strip()[:24]
        stroke = str(ly.get('stroke') or 'none').strip()[:24]
        sw = float(ly.get('strokeWidth') or ly.get('stroke_width') or 0.0)
        out.append({'path': path, 'fill': fill, 'stroke': stroke, 'strokeWidth': max(0.0, min(12.0, sw))})
    return out


def craft_custom_item(
    store: Any,
    bot_id: str,
    *,
    name: str,
    slot: str,
    layers: list[dict[str, Any]],
    anchor: str = 'top_crown',
    inertia_weight: float = 0.68,
    follow_gaze: bool = False,
    idle_micro_anim: str = 'bob',
    react_on_tap: str = 'bounce_wiggle',
    auto_wear: bool = True,
) -> dict[str, Any]:
    """Create a custom SVG wardrobe item with strict atomic `✦ 100` currency gate."""
    cur = ensure_currency_state(store)
    bal = int(cur.get('balance') or 0)
    if bal < CUSTOM_CRAFT_COST:
        return {
            'ok': False,
            'error': 'insufficient_currency',
            'message': f'✦ 余额不足：创建自定义小衣服需要 ✦ {CUSTOM_CRAFT_COST}，当前仅有 ✦ {bal}（还差 ✦ {CUSTOM_CRAFT_COST - bal}）',
            'balance': bal,
            'required': CUSTOM_CRAFT_COST,
        }
    clean_slot = str(slot or 'hat').strip().lower()
    if clean_slot not in ('hat', 'eyewear', 'accessory', 'aura'):
        return {'ok': False, 'error': f'自定义单品槽位仅支持 hat/eyewear/accessory/aura，收到: {slot}'}
    clean_name = str(name or '').strip()[:28]
    if not clean_name:
        return {'ok': False, 'error': '自定义小衣服必须提供名称 name'}
    clean_layers = _sanitize_layers(layers)
    if not clean_layers:
        return {'ok': False, 'error': '必须提供至少一条合法的 100×100 SVG path 图层 (layers=[{"path":"M...", "fill":"#..."}])'}

    eff_anchor = str(anchor or '').strip().lower()
    if eff_anchor not in VALID_ANCHORS:
        eff_anchor = {'hat': 'top_crown', 'eyewear': 'eyes_bridge', 'accessory': 'side_hand', 'aura': 'orbit_aura'}[clean_slot]
    eff_idle = str(idle_micro_anim or 'bob').strip().lower()
    if eff_idle not in VALID_IDLE_ANIMS:
        eff_idle = 'bob'
    eff_react = str(react_on_tap or 'bounce_wiggle').strip().lower()
    if eff_react not in VALID_REACT_ANIMS:
        eff_react = 'bounce_wiggle'
    eff_inertia = max(0.2, min(1.0, float(inertia_weight or 0.68)))

    # Atomic deduction & persistence
    cur['balance'] = bal - CUSTOM_CRAFT_COST
    cur['total_spent'] = int(cur.get('total_spent') or 0) + CUSTOM_CRAFT_COST
    item_id = 'custom_' + secrets.token_hex(4)
    item = {
        'id': item_id,
        'name': clean_name,
        'slot': clean_slot,
        'cost': CUSTOM_CRAFT_COST,
        'crafted_at': _today_key(),
        'day_milestone': int(cur.get('companion_days') or 1),
        'anchor': eff_anchor,
        'inertia_weight': round(eff_inertia, 2),
        'follow_gaze': bool(follow_gaze or clean_slot == 'eyewear'),
        'idle_micro_anim': eff_idle,
        'react_on_tap': eff_react,
        'layers': clean_layers,
        'crafted_by': str(bot_id or 'companion'),
    }
    cur.setdefault('custom_items', []).append(item)
    equipped = {}
    bot = _find_bot(store, bot_id)
    if bot is not None:
        w = dict(get_bot_wardrobe(bot))
        if auto_wear:
            w[clean_slot] = item_id
            bot['wardrobe'] = w
        equipped = w
    store.save()
    return {
        'ok': True,
        'action': 'craft',
        'item': item,
        'cost_paid': CUSTOM_CRAFT_COST,
        'balance': int(cur['balance']),
        'equipped': equipped,
    }


# ── Minimal SVG Path -> Polygon Rasterizer for Mirror Preview ─────────────

_TOKEN_RE = re.compile(r'[AaCcHhLlMmQqSsTtVvZz]|[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?')


def _parse_hex_rgba(raw: str, default: tuple[int, int, int, int] = (181, 104, 247, 255)) -> tuple[int, int, int, int] | None:
    s = str(raw or '').strip()
    if not s or s.lower() == 'none':
        return None
    if s.startswith('#') and len(s) == 4:
        s = '#' + ''.join(ch * 2 for ch in s[1:])
    if s.startswith('#') and len(s) == 7:
        try:
            return (int(s[1:3], 16), int(s[3:5], 16), int(s[5:7], 16), 255)
        except ValueError:
            return default
    if s.startswith('#') and len(s) == 9:
        try:
            return (int(s[3:5], 16), int(s[5:7], 16), int(s[7:9], 16), int(s[1:3], 16))
        except ValueError:
            return default
    return default


def _sample_svg_path(d: str) -> list[tuple[list[tuple[float, float]], bool]]:
    """Sample an SVG path into subpaths `[(points, closed)]` in 100x100 space."""
    tokens = _TOKEN_RE.findall(d or '')
    i = 0
    cmd = ''
    cx, cy = 0.0, 0.0
    sx, sy = 0.0, 0.0
    subpaths: list[tuple[list[tuple[float, float]], bool]] = []
    pts: list[tuple[float, float]] = []

    def _next_f() -> float:
        nonlocal i
        v = float(tokens[i])
        i += 1
        return v

    def _is_num() -> bool:
        return i < len(tokens) and not tokens[i].isalpha()

    while i < len(tokens):
        if tokens[i].isalpha():
            cmd = tokens[i]
            i += 1
        if cmd in ('M', 'm'):
            if pts:
                subpaths.append((pts, False))
                pts = []
            x, y = _next_f(), _next_f()
            if cmd == 'm':
                x, y = cx + x, cy + y
            cx, cy, sx, sy = x, y, x, y
            pts.append((cx, cy))
            cmd = 'L' if cmd == 'M' else 'l'
        elif cmd in ('L', 'l'):
            while _is_num():
                x, y = _next_f(), _next_f()
                if cmd == 'l':
                    x, y = cx + x, cy + y
                cx, cy = x, y
                pts.append((cx, cy))
        elif cmd in ('H', 'h'):
            while _is_num():
                x = _next_f()
                cx = cx + x if cmd == 'h' else x
                pts.append((cx, cy))
        elif cmd in ('V', 'v'):
            while _is_num():
                y = _next_f()
                cy = cy + y if cmd == 'v' else y
                pts.append((cx, cy))
        elif cmd in ('C', 'c'):
            while _is_num():
                x1, y1, x2, y2, x, y = _next_f(), _next_f(), _next_f(), _next_f(), _next_f(), _next_f()
                if cmd == 'c':
                    x1, y1, x2, y2, x, y = cx + x1, cy + y1, cx + x2, cy + y2, cx + x, cy + y
                x0, y0 = cx, cy
                for step in range(1, 13):
                    t = step / 12.0
                    mt = 1.0 - t
                    px = mt**3 * x0 + 3 * mt**2 * t * x1 + 3 * mt * t**2 * x2 + t**3 * x
                    py = mt**3 * y0 + 3 * mt**2 * t * y1 + 3 * mt * t**2 * y2 + t**3 * y
                    pts.append((px, py))
                cx, cy = x, y
        elif cmd in ('Q', 'q'):
            while _is_num():
                x1, y1, x, y = _next_f(), _next_f(), _next_f(), _next_f()
                if cmd == 'q':
                    x1, y1, x, y = cx + x1, cy + y1, cx + x, cy + y
                x0, y0 = cx, cy
                for step in range(1, 11):
                    t = step / 10.0
                    mt = 1.0 - t
                    pts.append((mt**2 * x0 + 2 * mt * t * x1 + t**2 * x, mt**2 * y0 + 2 * mt * t * y1 + t**2 * y))
                cx, cy = x, y
        elif cmd in ('A', 'a'):
            while _is_num():
                rx, ry, _rot, large, sweep, x, y = _next_f(), _next_f(), _next_f(), int(_next_f()), int(_next_f()), _next_f(), _next_f()
                if cmd == 'a':
                    x, y = cx + x, cy + y
                rx, ry = abs(rx) or 1.0, abs(ry) or 1.0
                mx, my = (cx + x) / 2.0, (cy + y) / 2.0
                dx, dy = (cx - x) / 2.0, (cy - y) / 2.0
                lam = (dx * dx) / (rx * rx) + (dy * dy) / (ry * ry)
                if lam > 1.0:
                    s_l = math.sqrt(lam)
                    rx *= s_l
                    ry *= s_l
                num = max(0.0, rx * rx * ry * ry - rx * rx * dy * dy - ry * ry * dx * dx)
                den = max(1e-9, rx * rx * dy * dy + ry * ry * dx * dx)
                coef = math.sqrt(num / den) * (-1.0 if large == sweep else 1.0)
                acx = mx + coef * (rx * dy / ry)
                acy = my + coef * (-ry * dx / rx)
                a0 = math.atan2((cy - acy) / ry, (cx - acx) / rx)
                a1 = math.atan2((y - acy) / ry, (x - acx) / rx)
                da = a1 - a0
                if sweep and da < 0:
                    da += 2 * math.pi
                elif not sweep and da > 0:
                    da -= 2 * math.pi
                for step in range(1, 17):
                    ang = a0 + da * (step / 16.0)
                    pts.append((acx + rx * math.cos(ang), acy + ry * math.sin(ang)))
                cx, cy = x, y
        elif cmd in ('Z', 'z'):
            if pts:
                subpaths.append((pts, True))
                pts = []
            cx, cy = sx, sy
            cmd = ''
        else:
            break
    if pts:
        subpaths.append((pts, False))
    return subpaths


def render_bot_mirror_preview_b64(store: Any, bot_id: str, *, size: int = 320) -> str:
    """Render current Bot silhouette + finish + eyes + equipped presets/custom SVG into PNG base64 for AI mirror inspection."""
    from PIL import Image, ImageDraw  # type: ignore

    bot = _find_bot(store, bot_id) or {'id': bot_id, 'shape': 'flower', 'color': '#B568F7', 'wardrobe': {}}
    shape_key = str(bot.get('shape') or 'flower').strip().lower()
    if shape_key not in BOT_SHAPE_PATHS:
        shape_key = 'flower'
    base_rgba = _parse_hex_rgba(str(bot.get('color') or '#B568F7')) or (181, 104, 247, 255)
    equipped = get_bot_wardrobe(bot)

    hi = max(256, size * 2)
    img = Image.new('RGBA', (hi, hi), (246, 247, 251, 255))
    draw = ImageDraw.Draw(img, 'RGBA')

    # Margin mapping so headpieces extending slightly above y=0 (e.g. y=-8..108) stay fully visible in mirror
    pad = hi * 0.16
    scale = (hi - pad * 2) / 100.0

    def _tx(pt: tuple[float, float]) -> tuple[float, float]:
        return (pad + pt[0] * scale, pad + pt[1] * scale)

    # 1. Aura layer
    aura_id = equipped.get('aura', '')
    if aura_id == 'aura_soft_glow':
        for r_mul, a in ((0.62, 26), (0.52, 40), (0.44, 52)):
            rad = hi * r_mul * 0.65
            draw.ellipse((hi / 2 - rad, hi / 2 - rad, hi / 2 + rad, hi / 2 + rad), fill=(base_rgba[0], base_rgba[1], base_rgba[2], a))
    elif aura_id == 'aura_star_orbit':
        draw.ellipse((pad - 24, pad - 24, hi - pad + 24, hi - pad + 24), outline=(base_rgba[0], base_rgba[1], base_rgba[2], 120), width=3)
        for deg in (25, 145, 255, 320):
            rad = math.radians(deg)
            sx = hi / 2 + math.cos(rad) * (hi * 0.40)
            sy = hi / 2 + math.sin(rad) * (hi * 0.40)
            draw.ellipse((sx - 6, sy - 6, sx + 6, sy + 6), fill=(250, 204, 21, 220))
    elif aura_id == 'aura_sun_ripple':
        for r_off in (18, 36):
            draw.ellipse((pad - r_off, pad - r_off, hi - pad + r_off, hi - pad + r_off), outline=(251, 191, 36, 110), width=3)

    # 2. Bot Body Silhouette + Finish
    finish_id = equipped.get('finish', 'finish_matte')
    body_subs = _sample_svg_path(BOT_SHAPE_PATHS[shape_key])
    for pts, _closed in body_subs:
        if len(pts) < 3:
            continue
        tpts = [_tx(p) for p in pts]
        if finish_id == 'finish_outline':
            draw.polygon(tpts, fill=(base_rgba[0], base_rgba[1], base_rgba[2], 32), outline=base_rgba)
            draw.line([*tpts, tpts[0]], fill=base_rgba, width=max(4, int(scale * 2.4)))
        else:
            draw.polygon(tpts, fill=base_rgba)
            if finish_id == 'finish_glass':
                draw.ellipse((pad + 18 * scale, pad + 14 * scale, pad + 56 * scale, pad + 36 * scale), fill=(255, 255, 255, 88))
            elif finish_id == 'finish_aurora':
                draw.ellipse((pad + 26 * scale, pad + 42 * scale, pad + 88 * scale, pad + 92 * scale), fill=(56, 189, 248, 86))

    # 3. Signature -26 deg white capsule eyes
    pivot = (58.0, 44.0)
    ang = math.radians(-26.0)
    ca, sa = math.cos(ang), math.sin(ang)

    def _rot_rect(x: float, y: float, w: float, h: float) -> list[tuple[float, float]]:
        corners = [(x, y), (x + w, y), (x + w, y + h), (x, y + h)]
        out_c = []
        for px, py in corners:
            dx, dy = px - pivot[0], py - pivot[1]
            rx = pivot[0] + dx * ca - dy * sa
            ry = pivot[1] + dx * sa + dy * ca
            out_c.append(_tx((rx, ry)))
        return out_c

    draw.polygon(_rot_rect(44.5, 32.5, 8.6, 23.0), fill=(255, 255, 255, 255))
    draw.polygon(_rot_rect(59.5, 32.5, 8.6, 23.0), fill=(255, 255, 255, 255))

    # 4. Equipped Vector Layers (accessory -> eyewear -> hat)
    for slot in ('accessory', 'eyewear', 'hat', 'aura'):
        iid = equipped.get(slot, '')
        if not iid:
            continue
        defn = get_item_definition(store, iid)
        if not defn:
            continue
        for ly in (defn.get('layers') or []):
            fill_c = _parse_hex_rgba(str(ly.get('fill') or 'none'))
            stroke_c = _parse_hex_rgba(str(ly.get('stroke') or 'none'))
            sw = max(2, int(round(float(ly.get('strokeWidth') or 1.6) * scale)))
            for pts, closed in _sample_svg_path(str(ly.get('path') or '')):
                if len(pts) < 2:
                    continue
                tpts = [_tx(p) for p in pts]
                if fill_c and len(tpts) >= 3:
                    draw.polygon(tpts, fill=fill_c)
                if stroke_c:
                    draw.line([*tpts, tpts[0]] if closed else tpts, fill=stroke_c, width=sw)

    out_img = img.resize((size, size), Image.Resampling.LANCZOS)
    buf = io.BytesIO()
    out_img.save(buf, format='PNG', optimize=True)
    return base64.b64encode(buf.getvalue()).decode('ascii')


# ── 0-Think Real AI Home Reaction + 7-Day Anti-Repetition + QQ-Poke Trace ─

_GESTURE_LABELS = {
    'pet': '轻揉了{name}的头',
    'pat': '轻轻拍了拍{name}',
    'poke': '戳了戳{name}',
    'poke_multi': '连戳了{name}好几下',
    'pinch': '捏了捏{name}的脸',
    'shake': '摇晃了一下{name}',
    'spin_dizzy': '把{name}转得有点晕',
    'chin_lift': '轻轻托了托{name}的下巴',
    'wear': '帮{name}换上了新装扮',
    'wink_eye': '点了一下{name}的眼睛',
}


def _prune_home_react_history(store: Any, bot_id: str, now_ts: float) -> list[dict[str, Any]]:
    hist_map = store.state.setdefault('home_react_history', {})
    if not isinstance(hist_map, dict):
        hist_map = {}
        store.state['home_react_history'] = hist_map
    cutoff = now_ts - HOME_REACT_HISTORY_DAYS * 86400.0
    items = [it for it in (hist_map.get(bot_id) or []) if isinstance(it, dict) and float(it.get('ts') or 0) >= cutoff]
    hist_map[bot_id] = items[-40:]
    return hist_map[bot_id]


async def trigger_home_react(
    brain: Any,
    *,
    bot_id: str,
    gesture: str,
    source: str = 'phone',
    detail: str = '',
) -> dict[str, Any]:
    """Generate a 0-think persona-faithful short reaction with 7-day anti-repeat & centered chat trace."""
    store = brain.store
    bot = _find_bot(store, bot_id)
    if bot is None:
        return {'ok': False, 'error': f'未找到 Bot: {bot_id}'}
    bid = str(bot.get('id') or bot_id)
    bname = str(bot.get('name') or '助手')
    req_src = normalize_node_source(source)
    g_key = str(gesture or 'poke').strip().lower()
    action_label = '你' + _GESTURE_LABELS.get(g_key, '互动了一下{name}').format(name=bname)
    if detail:
        action_label = f'{action_label}（{str(detail).strip()[:28]}）'

    enabled = bool(getattr(store.config, 'home_react_enabled', False))
    now_ts = time.time()
    recent_hist = _prune_home_react_history(store, bid, now_ts)
    reply_text = ''

    if enabled:
        use_big = str(getattr(store.config, 'home_react_model_mode', 'worker') or 'worker').strip().lower() == 'main'
        persona = str(bot.get('instructions') or bot.get('system_prompt') or f'你是 {bname}。').strip()[:650]
        equipped = get_bot_wardrobe(bot)
        outfit_names = [str((get_item_definition(store, iid) or {}).get('name') or iid) for iid in equipped.values()]
        outfit_hint = f'当前穿搭：{"、".join(outfit_names)}' if outfit_names else '当前未戴额外配饰'
        avoid_lines = [str(it.get('text') or '').strip() for it in recent_hist[-18:] if str(it.get('text') or '').strip()]
        avoid_block = ('\n近7天你说过的短句（绝对禁止重复或雷同）：\n- ' + '\n- '.join(avoid_lines)) if avoid_lines else ''
        sys_prompt = (
            f'{persona}\n\n'
            f'【主页轻量微互动任务】\n'
            f'- {outfit_hint}\n'
            f'- 只需用符合自己人设的口吻，自然回应 1 句极短的话（8~24 字，不要解释、不要多句、不要加引号或动作旁白前缀）。'
            f'{avoid_block}'
        )
        user_prompt = f'主人在 App 主页刚刚：{action_label}。给出你的即时 1 句短反应：'
        try:
            res = await brain.llm.complete_silent(
                messages=[{'role': 'system', 'content': sys_prompt}, {'role': 'user', 'content': user_prompt}],
                tools=None,
                big=use_big,
                bot_id=bid,
                bot_model=str(bot.get('model') or '') if use_big else '',
                max_tokens=64,
                source=req_src,
                disable_thinking=True,
            )
            raw = str((res or {}).get('content') or '').strip()
            raw = re.sub(r'^["「『“]+|["」』”]+$', '', raw).strip()
            reply_text = raw.splitlines()[0].strip()[:42] if raw else ''
        except Exception:
            reply_text = ''

    if reply_text:
        recent_hist.append({'ts': now_ts, 'gesture': g_key, 'text': reply_text})
        store.state.setdefault('home_react_history', {})[bid] = recent_hist[-40:]

    # Record QQ-poke-style minimalist centered trace into chat timeline
    trace_msg = {
        'id': 'hint-' + secrets.token_hex(5),
        'bot_id': bid,
        'role': 'system',
        'kind': 'home_interaction',
        'source': req_src,
        'action_label': action_label,
        'text': reply_text,
        'gesture': g_key,
        'created_at': now_ts,
        'time': now_iso(),
    }
    if hasattr(store, 'append_message'):
        trace_msg = store.append_message(trace_msg)
    else:
        store.state.setdefault('messages', []).append(trace_msg)
        store.save()

    if callable(getattr(brain, 'publish', None)):
        await brain.publish({'type': 'message', 'message': trace_msg, 'bot_id': bid, 'source': req_src})

    return {
        'ok': True,
        'bot_id': bid,
        'enabled': enabled,
        'action_label': action_label,
        'reply_text': reply_text,
        'message': trace_msg,
    }


# ── On-Demand Skill Tool (`wardrobe`) ─────────────────────────────────────

class WardrobeToolPlugin(ToolPlugin):
    name = 'wardrobe'
    description = (
        '查看/穿脱 Bot 衣柜装扮、查询 ✦ 陪伴货币与天数，或消耗 ✦ 100 现场创作自定义 SVG 小衣服。'
        '每次操作都会返回当前形象的照镜子预览图供你直接检视效果。'
    )
    parameters = {
        'type': 'object',
        'properties': {
            'action': {
                'type': 'string',
                'enum': ['inspect', 'wear', 'remove', 'craft'],
                'description': 'inspect 查衣柜与余额；wear 穿戴单品；remove 脱下槽位；craft 花费 ✦ 100 创作自定义 SVG 单品',
            },
            'item_id': {'type': 'string', 'description': '要穿戴的单品 ID（wear 时必填）'},
            'slot': {'type': 'string', 'enum': ['finish', 'hat', 'eyewear', 'accessory', 'aura'], 'description': '装扮槽位'},
            'name': {'type': 'string', 'description': '自定义小衣服名称（craft 时必填）'},
            'anchor': {'type': 'string', 'enum': list(VALID_ANCHORS), 'description': '骨骼挂点（决定配饰如何随动作联动）'},
            'inertia_weight': {'type': 'number', 'description': '二级弹簧滞后权重 0.2~1.0'},
            'follow_gaze': {'type': 'boolean', 'description': '是否随视线同步移动（眼镜类为 true）'},
            'idle_micro_anim': {'type': 'string', 'enum': list(VALID_IDLE_ANIMS), 'description': '待机联动微动作'},
            'react_on_tap': {'type': 'string', 'enum': list(VALID_REACT_ANIMS), 'description': '被戳/摸头时配饰联动反应'},
            'layers': {
                'type': 'array',
                'description': '100x100 坐标系极简 SVG 图层列表 [{path, fill, stroke, strokeWidth}]（craft 时必填）',
                'items': {'type': 'object'},
            },
        },
        'required': ['action'],
    }

    def __init__(self, brain: Any) -> None:
        self.brain = brain

    async def execute(self, args: dict[str, Any], ctx: dict[str, Any] | None = None) -> dict[str, Any]:
        eff = dict(args or {})
        act = str(eff.get('action') or 'inspect').strip().lower()
        bid = str(eff.get('bot_id') or getattr(self.brain.bot_context, 'get', lambda: 'companion')() or 'companion')
        store = self.brain.store

        if act == 'inspect':
            res = get_wardrobe_snapshot(store, bid)
        elif act == 'wear':
            res = wear_wardrobe_item(store, bid, item_id=str(eff.get('item_id') or ''), slot=str(eff.get('slot') or ''))
        elif act == 'remove':
            res = wear_wardrobe_item(store, bid, item_id=str(eff.get('item_id') or ''), slot=str(eff.get('slot') or ''), remove=True)
        elif act == 'craft':
            res = craft_custom_item(
                store, bid,
                name=str(eff.get('name') or ''),
                slot=str(eff.get('slot') or 'hat'),
                layers=eff.get('layers') if isinstance(eff.get('layers'), list) else [],
                anchor=str(eff.get('anchor') or 'top_crown'),
                inertia_weight=float(eff.get('inertia_weight') or 0.68),
                follow_gaze=bool(eff.get('follow_gaze', False)),
                idle_micro_anim=str(eff.get('idle_micro_anim') or 'bob'),
                react_on_tap=str(eff.get('react_on_tap') or 'bounce_wiggle'),
            )
        else:
            return {'ok': False, 'error': f'未知 wardrobe action: {act}'}

        # Notify clients & append real mirror preview image so AI directly sees itself!
        if res.get('ok'):
            if act in ('wear', 'remove', 'craft') and hasattr(self.brain, 'sync_engine') and self.brain.sync_engine:
                try:
                    self.brain.sync_engine.record_event('bots_updated', source='all')
                except Exception:
                    pass
            try:
                b64 = render_bot_mirror_preview_b64(store, bid, size=320)
                res['_multimodal_b64'] = b64
                res['_multimodal_mime'] = 'image/png'
                res['_multimodal_caption'] = (
                    f'【衣柜照镜子预览 ({act})】这是你换装/创作后的真实视觉效果。'
                    '请仔细检查配饰位置、大小比例与是否遮挡眼睛；如画歪可调整后重新 wear/craft。'
                )
            except Exception:
                pass
        return res
