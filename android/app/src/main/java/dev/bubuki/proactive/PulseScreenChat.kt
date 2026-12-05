package dev.bubuki.proactive

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.abs

@Composable
internal fun NativeChat(
    model: NativePulseModel,
    bot: PulseBot,
    modifier: Modifier,
    isDualPane: Boolean = false,
    hideSharedHeader: Boolean = false,
    onAvatarBounds: (Rect) -> Unit = {},
    onNameBounds: (Rect) -> Unit = {},
    onComposerHeight: (Int) -> Unit
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val chatReduceMotion = rememberReducedMotion()
    val otherUnreadCount = remember(s.unread, s.messages, bot.id) {
        s.messages.count { it.botId != bot.id && it.kind != "compact_summary" && it.id in s.unread }
    }
    var chatScrolled by remember(bot.id) { mutableStateOf(false) }
    val phoneSt by RootPhoneHarness.changes.collectAsState()

    Column(modifier.background(c.chatBg)) {
        // 1. Minimalist Apple-HIG Navigation Bar (Zero clutter, seamless color with chat canvas)
        Surface(
            color = c.chatBg,
            tonalElevation = 0.dp,
            modifier = Modifier.pointerInput(bot.id) {
                val horizThresh = 38.dp.toPx()
                val vertThresh = 32.dp.toPx()
                var dx = 0f
                var dy = 0f
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    dx = 0f
                    dy = 0f
                    var childConsumed = false
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (change.isConsumed) {
                            childConsumed = true
                            break
                        }
                        dx += change.position.x - change.previousPosition.x
                        dy += change.position.y - change.previousPosition.y
                    } while (event.changes.any { it.pressed })
                    if (!childConsumed) {
                        if (abs(dx) > abs(dy) && abs(dx) > horizThresh) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (dx < 0) model.switchAdjacentBot(1) else model.switchAdjacentBot(-1)
                        } else if (dy > vertThresh && abs(dy) > abs(dx)) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            focus.clearFocus()
                            model.openBotEditor(bot.id)
                        }
                    }
                }
            }
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left: Pure minimal back chevron (hidden on tablet split-view where sidebar is always visible)
                    if (!isDualPane) {
                        Row(
                            Modifier.heightIn(min = 40.dp)
                                .clip(CircleShape)
                                .iosPressScale(0.92f) {
                                    focus.clearFocus()
                                    model.back()
                                }
                                .semantics { contentDescription = "返回主页" }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PulseIcon("back", c.ink, Modifier.size(21.dp))
                            if (otherUnreadCount > 0) {
                                Box(
                                    Modifier.padding(start = 3.dp)
                                        .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                        .clip(CircleShape)
                                        .background(c.accent)
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        otherUnreadCount.toString(),
                                        color = c.userInk,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(Modifier.width(6.dp))
                    }

                    // Center: Compact Avatar + Name (Tap to open Bot Secondary Page; coordinates shared with Home Hero flight)
                    val isLiveHere = s.streamBotId == bot.id || s.workingBot == bot.id || s.busyBot == bot.id
                    Row(
                        Modifier.padding(start = 2.dp)
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .iosPressScale(0.97f) {
                                focus.clearFocus()
                                model.openBotEditor(bot.id)
                            }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.onGloballyPositioned { coords ->
                                val r = coords.boundsInRoot()
                                if (r.width > 1f && r.height > 1f) onAvatarBounds(r)
                            }.graphicsLayer { alpha = if (hideSharedHeader) 0f else 1f }
                        ) {
                            PulseAvatar(bot, s, diameter = 34.dp, showStatusDot = true, ringColor = c.chatBg)
                        }
                        Column(Modifier.padding(start = 10.dp).weight(1f)) {
                            Text(
                                bot.name,
                                Modifier.onGloballyPositioned { coords ->
                                    val r = coords.boundsInRoot()
                                    if (r.width > 1f && r.height > 1f) onNameBounds(r)
                                }.graphicsLayer { alpha = if (hideSharedHeader) 0f else 1f },
                                color = c.ink,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                letterSpacing = (-0.2).sp
                            )
                            val isLocalDirect = !s.paired && model.canRunLocalBootstrap()
                            val liveHint = when {
                                isLiveHere -> s.streamTool.takeIf { it.isNotBlank() }?.let { "正在${humanizeToolName(it, null)}…" }
                                    ?: "正在思考…"
                                isLocalDirect -> "直连自举模式 · 直接发 SSH 给 AI"
                                !s.online -> "离线"
                                else -> ""
                            }
                            if (liveHint.isNotEmpty()) {
                                Text(
                                    liveHint,
                                    color = when {
                                        isLiveHere -> c.muted
                                        isLocalDirect -> c.green
                                        else -> c.warn
                                    },
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Right: Running Subtask Pill (only when active) + Single Minimal Overflow Menu
                    val botRunningSubtasks = remember(s.subtasks, bot.id) {
                        s.subtasks.filter { it.parentBotId == bot.id && it.status == "running" }
                    }
                    if (botRunningSubtasks.isNotEmpty()) {
                        val leadSub = botRunningSubtasks.first()
                        Row(
                            Modifier.padding(end = 4.dp)
                                .heightIn(min = 28.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.surface)
                                .iosPressScale(0.94f) {
                                    focus.clearFocus()
                                    model.openSubtaskPanel(leadSub.taskId)
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(c.green))
                            Text(
                                if (botRunningSubtasks.size == 1) leadSub.title.take(8) else "子任务 ${botRunningSubtasks.size}",
                                color = c.ink,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    PulseRoundButton("more", "选项", { focus.clearFocus(); model.botMenu(bot.id) }, background = false)
                }

                // Subtle scroll shadow line only when scrolled (0 alpha at rest -> seamless Apple header)
                val hdrDivAlpha by animateFloatAsState(
                    targetValue = if (chatScrolled) 0.45f else 0f,
                    animationSpec = if (chatReduceMotion) snap() else tween(160),
                    label = "chat_hdr_div"
                )
                if (hdrDivAlpha > 0.01f) {
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.line.copy(alpha = hdrDivAlpha)))
                }

                AppleLiveActivityPill(
                    visible = phoneSt.displayCreated,
                    displayId = phoneSt.displayId,
                    onExpand = { model.launchFloatingVirtualDisplay() },
                    onDestroy = { model.destroyVirtualDisplay() }
                )
            }
        }

        // 2. Directional AnimatedContent for Bot Switching
        AnimatedContent(
            targetState = bot,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                if (chatReduceMotion) {
                    fadeIn(tween(110)) togetherWith fadeOut(tween(90))
                } else {
                    val dir = s.lastSwitchDir
                    (slideInHorizontally(spring(dampingRatio = 0.84f, stiffness = 400f)) { fullWidth -> dir * (fullWidth / 3) } +
                        fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(spring(dampingRatio = 0.86f, stiffness = 420f)) { fullWidth -> -dir * (fullWidth / 3) } +
                            fadeOut(tween(110)))
                }
            },
            contentKey = { it.id },
            label = "bot_room_switch"
        ) { activeBot ->
            NativeChatRoomViewport(model, activeBot) { chatScrolled = it }
        }

        // 3. Borderless Solid Floating Oval Composer (centered max-width on tablet/wide panes)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                NativeComposer(model, bot, onComposerHeight)
            }
        }
    }
}
