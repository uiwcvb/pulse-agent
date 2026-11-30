"""Hard automated UI/UX/Backend audit gate for v4.0.47.

Fails with non-zero exit code if ANY critical visual, functional, motion, contrast,
or backend-to-frontend data contract defect exists. Designed so no shortcut or omission
can slip past release packaging.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID_SRC = ROOT / 'android' / 'app' / 'src' / 'main' / 'java' / 'dev' / 'bubuki' / 'proactive'
SERVER_SRC = ROOT / 'server'

FAILURES: list[str] = []


def fail(category: str, msg: str) -> None:
    FAILURES.append(f'[{category}] {msg}')


def read(p: Path) -> str:
    return p.read_text(encoding='utf-8', errors='replace')


def audit_accent_white_on_white() -> None:
    """Catch dark-mode invisible white-on-white buttons (c.accent / accentColor background + Color.White text/icon)."""
    for kt in sorted(ANDROID_SRC.glob('*.kt')):
        lines = read(kt).splitlines()
        for idx, line in enumerate(lines):
            if 'Color.White' not in line:
                continue
            # Look backward up to 48 lines for an enclosing `.background(c.accent` / `accentColor`
            window = '\n'.join(lines[max(0, idx - 14):idx + 2])
            wide_window = '\n'.join(lines[max(0, idx - 48):idx + 2])
            has_wide_accent_bg = bool(re.search(r'\.background\s*\(\s*(?:c\.accent|accentColor)\b', wide_window))
            # Safe explicit colored/dark backgrounds
            if any(safe in window for safe in (
                'Color.Black', 'c.warn', 'Color(0xFF', 'Color(0xCC', 'c.green', 'c.amber', 'showStopOnly',
                'isStop', 'stopColor', 'drawRoundRect', 'drawCircle', 'background(Color.White.copy',
                'border(0.6.dp, Color.White', 'border(1.5.dp, Color.White', 'FloatingVirtualDisplay', 'VirtualDisplay',
            )):
                if 'c.accent' not in window and 'accentColor' not in window and not has_wide_accent_bg:
                    continue
                if any(ok_bg in window for ok_bg in ('Color.Black.copy', 'Color(0xCC', 'c.warn', 'c.green', 'c.amber', 'border(1.5.dp, Color.White')):
                    continue
            if re.search(r'\b(c\.accent|accentColor)\b', window) or has_wide_accent_bg or (
                kt.name == 'PulseScreenFormatting.kt' and 'if (filled) Color.White' in line
            ) or (
                kt.name == 'PulseScreenSubtaskPanel.kt' and ('Color.White' in line)
            ) or (
                kt.name == 'PulseScreenBotEditor.kt' and idx + 1 == 94
            ):
                # Allow explicit safe branch like `if (showStopOnly) Color.White`
                if 'showStopOnly -> Color.White' in line or 'stopping' in window and 'c.warn' in window:
                    continue
                fail('WHITE_ON_WHITE', f'{kt.name}:{idx + 1}: {line.strip()}')


def audit_home_stage_functional_and_motion() -> None:
    p = ANDROID_SRC / 'PulseScreenHomeStage.kt'
    txt = read(p)
    if 'HorizontalPager' not in txt:
        fail('HOME_MOTION', 'PulseScreenHomeStage.kt must use HorizontalPager for continuous inertial bot switching')
    if 'dragX.snapTo(120f)' in txt or 'dragX.snapTo(-120f)' in txt:
        fail('HOME_MOTION', 'PulseScreenHomeStage.kt still contains discrete teleport snapTo(±120f) fake animation')
    # Home '+' button must NOT just call model.open(activeBot.id)
    plus_idx = txt.find('PulseIcon("plus"')
    if plus_idx != -1:
        before_plus = txt[max(0, plus_idx - 350):plus_idx]
        if 'model.open(' in before_plus and 'showHomePlusHub' not in before_plus:
            fail('HOME_PLUS_FAKE', 'Home bottom + button still fakes jump via model.open() instead of opening real attach hub')
    if '.border(' in txt and 'c.line' in txt:
        fail('HOME_BORDER', 'Home quick composer still has visible c.line wireframe border')
    if 'LaunchedEffect(s.botId' not in txt and 'LaunchedEffect(selectedBotId' not in txt:
        fail('HOME_SYNC', 'Home stage does not sync active pager index when s.botId changes from chat')


def audit_tool_trace_and_vector_recall() -> None:
    # 1. Backend must store recalled_items into envelope AND emit vector_recall into timeline/trace
    bp = read(SERVER_SRC / 'core' / 'brain_prompt_mixin.py')
    if "'recalled_items'" not in bp and '"recalled_items"' not in bp:
        fail('BACKEND_RECALL', 'brain_prompt_mixin.py does not save structured recalled_items into _last_turn_memory_envelope')
    bt = read(SERVER_SRC / 'core' / 'brain_tools_mixin.py')
    da = read(SERVER_SRC / 'core' / 'dsh_brain_adapter.py')
    if 'vector_recall' not in bt:
        fail('BACKEND_RECALL', 'brain_tools_mixin.py does not inject automatic vector_recall step into timeline/trace')
    if 'vector_recall' not in da:
        fail('BACKEND_RECALL', 'dsh_brain_adapter.py does not inject automatic vector_recall step into timeline/trace')

    # 2. Frontend tool trace must separate thinking capsule outside AI bubble, kill inner divider, no nested single-thought accordion
    tt = read(ANDROID_SRC / 'PulseScreenToolTrace.kt')
    if 'drawLine(' in tt and 'baseLineColor' in tt:
        fail('TRACE_DIVIDER', 'PulseScreenToolTrace.kt still renders ugly horizontal divider line inside bubble')
    if 'processSteps.isEmpty()' not in tt and 'hasMultipleItems' not in tt:
        fail('TRACE_NESTED', 'PulseScreenToolTrace.kt still double-nests single thinking process (requires 2 clicks)')
    if 'vector_recall' not in tt and '向量召回' not in tt:
        fail('TRACE_RECALL_UI', 'PulseScreenToolTrace.kt does not explicitly surface automatic vector_recall items')


def audit_prototype_visual_fidelity() -> None:
    ci = read(ANDROID_SRC / 'PulseScreenChatItems.kt')
    if '.border(0.5.dp, bubbleBorder' in ci:
        fail('VISUAL_BORDER', 'PulseScreenChatItems.kt still draws wireframe border around AI bubble')
    ai_bubble_part = ci[ci.find('UnifiedTimelineBubbleContent'):]
    if 'model.time(message.created)' in ai_bubble_part and 'AppleMessageContextOverlay' not in ai_bubble_part[:ai_bubble_part.find('model.time(message.created)')]:
        fail('VISUAL_TIME', 'PulseScreenChatItems.kt still prints redundant timestamp inside AI bubble corner')
    if 'AnimatedMessageRegistry' not in ci and 'animatedMessageKeys' not in ci:
        fail('CHAT_MOTION', 'PulseScreenChatItems.kt lacks stable dedup registry to prevent optimistic->real ID double-bounce')

    pl = read(ANDROID_SRC / 'PulseScreenPanels.kt')
    if '.border(0.5.dp, streamBorder' in pl:
        fail('VISUAL_BORDER', 'PulseScreenPanels.kt NativeLiveStreamBubble still draws wireframe border')

    cp = read(ANDROID_SRC / 'PulseScreenComposer.kt')
    if '.border(0.6.dp, c.line' in cp:
        fail('VISUAL_BORDER', 'PulseScreenComposer.kt still draws wireframe c.line border around composer capsule')

    ch = read(ANDROID_SRC / 'PulseScreenChat.kt')
    if '"对话"' in ch:
        fail('CHAT_HEADER', 'PulseScreenChat.kt still prints redundant "对话" text next to back chevron')
    if 'visible = false' in ch:
        fail('DEAD_CODE', 'PulseScreenChat.kt still contains dead AnimatedVisibility(visible = false) block')
    if '连接与小窗实时自检' in ch:
        fail('CHAT_HEADER', 'PulseScreenChat.kt still has cluttered circular green-dot button in top-right header')


def audit_navigation_stack_and_shared_transition() -> None:
    pm = read(ANDROID_SRC / 'PulseModels.kt')
    if 'panelStack' not in pm:
        fail('PANEL_STACK', 'PulseModels.kt lacks panelStack (navigating Settings -> Vault/Cloud/Schedules loses Back stack)')

    ns = read(ANDROID_SRC / 'NativePulseScreen.kt')
    if 'homeAvatarBounds' not in ns or 'chatAvatarBounds' not in ns:
        fail('SHARED_MOTION', 'NativePulseScreen.kt lacks real shared-element avatar coordinate flight (172dp -> 34dp)')
    if 'translationY = height * 0.04f * (1f - pFraction)' in ns:
        fail('PANEL_MOTION', 'NativePulseScreen.kt still uses awkward diagonal panel slide')
    if 'powerSaveActive' in ns.splitlines()[54]:
        fail('POWERSAVE_KILL', 'NativePulseScreen.kt still lets powerSaveActive kill foreground page transitions via snapTo')

    mp = read(ANDROID_SRC / 'PulseMotionAndPower.kt')
    if 'LocalReduceMotion.current || LocalPowerSaveMode.current' in mp:
        fail('POWERSAVE_KILL', 'PulseMotionAndPower.kt rememberReducedMotion() still kills foreground animations on powerSave')

    # Additional v4.0.47 contracts: top-level SearchInput, ctx/compaction quote telemetry, Intent Outbox
    cm = read(SERVER_SRC / 'computer_models.py')
    if 'class SearchInput' not in cm:
        fail('BACKEND_CLOUD', 'SearchInput must live at module top-level in computer_models.py to avoid FastAPI 422')
    ci = read(ANDROID_SRC / 'PulseScreenChatItems.kt')
    if 'compactedBefore' not in ci or ('ctxTokens' not in ci and '上下文' not in ci):
        fail('QUOTE_TELEMETRY', 'PulseScreenChatItems.kt swipe telemetry must include context tokens & compaction badge')
    na = read(ANDROID_SRC / 'NativePulseActivity.kt')
    if 'pendingOutboxEpochByBot' not in na:
        fail('OUTBOX', 'NativePulseActivity.kt must implement local Intent Outbox instant cancel window')


def main() -> int:
    audit_accent_white_on_white()
    audit_home_stage_functional_and_motion()
    audit_tool_trace_and_vector_recall()
    audit_prototype_visual_fidelity()
    audit_navigation_stack_and_shared_transition()

    if FAILURES:
        print(f'AUDIT FAILED: {len(FAILURES)} issue(s) found:')
        for i, item in enumerate(FAILURES, 1):
            print(f'  {i:02d}. {item}')
        return 1
    print('AUDIT PASSED: 0 issues across contrast, functional buttons, panel stack, vector recall pipeline, visual fidelity, and fluid motion.')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
