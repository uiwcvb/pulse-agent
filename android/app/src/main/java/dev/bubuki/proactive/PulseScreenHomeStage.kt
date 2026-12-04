package dev.bubuki.proactive

import dev.bubuki.proactive.markdown.MarkdownModel
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import java.util.Calendar
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * [Module] PulseScreenHomeStage
 * [Responsibility]
 * Minimalist Apple-HIG Hero Bot Stage (`NativeHome`):
 * - Continuous inertial `HorizontalPager` with multi-layer parallax (slower silhouette, faster gaze tracking)
 * - Jelly living customizable avatar (shape/color/blinking/squash-stretch) with IME keyboard adaptation
 * - Real functional bottom `+` attach drawer (camera/gallery/files) & shared borderless oval quick composer
 * - 1:1 vertical drag-up open gesture feeding parent shared-element transition progress
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NativeHome(
    model: NativePulseModel,
    modifier: Modifier,
    phoneState: RootPhoneState,
    selectedBotId: String? = null,
    hideSharedHero: Boolean = false,
    onAvatarBounds: (Rect) -> Unit = {},
    onNameBounds: (Rect) -> Unit = {},
    onDragOpenProgress: (Float?) -> Unit = {},
    onCommitDragOpen: (Boolean, Float) -> Unit = { _, _ -> }
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val haptics = LocalHapticFeedback.current
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val reduceMotion = rememberReducedMotion()
    val homeScope = rememberCoroutineScope()
    val allBots = remember(s.bots, s.messages, s.workingBot, s.streamBotId, s.busyBot) {
        model.visibleBots()
    }
    val targetSyncId = selectedBotId ?: s.botId
    val syncedIdx = remember(allBots, targetSyncId) {
        allBots.indexOfFirst { it.id == targetSyncId }.takeIf { it >= 0 } ?: 0
    }
    val pagerState = rememberPagerState(
        initialPage = syncedIdx.coerceIn(0, (allBots.size - 1).coerceAtLeast(0)),
        pageCount = { allBots.size.coerceAtLeast(1) }
    )
    LaunchedEffect(s.botId, selectedBotId, allBots.size) {
        if (allBots.isNotEmpty() && !s.chatOpen) {
            val idx = allBots.indexOfFirst { it.id == (selectedBotId ?: s.botId) }
            if (idx >= 0 && idx != pagerState.currentPage && !pagerState.isScrollInProgress) {
                pagerState.scrollToPage(idx)
            }
        }
    }
    val safeIdx = pagerState.currentPage.coerceIn(0, (allBots.size - 1).coerceAtLeast(0))
    val activeBot = allBots.getOrNull(safeIdx)
    var quickInput by rememberSaveable { mutableStateOf("") }
    var showHomePlusHub by remember { mutableStateOf(false) }
    val apiReady = s.hasApiKey && s.defaultModel.isNotBlank()
    val dateHeader = remember {
        java.text.SimpleDateFormat("M月d日 E", java.util.Locale.CHINA).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        }.format(java.util.Date())
    }
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val imeVisible = imeBottomPx > 80
    val heroDiameter by animateDpAsState(
        targetValue = if (imeVisible) 98.dp else 172.dp,
        animationSpec = if (reduceMotion) snap() else iosFluidSpring(),
        label = "home_hero_diameter"
    )
    var dragOpenAccumPx by remember { mutableFloatStateOf(0f) }
    var wardrobeBot by remember { mutableStateOf<PulseBot?>(null) }
    var homeReactLine by remember { mutableStateOf("") }
    var reactClearJob by remember { mutableStateOf<Job?>(null) }
    var reactDebounceJob by remember { mutableStateOf<Job?>(null) }
    var lastReactCallMs by remember { mutableLongStateOf(0L) }
    var tiltShiftX by remember { mutableFloatStateOf(0f) }
    var tiltShiftY by remember { mutableFloatStateOf(0f) }
    var fingerTrackX by remember { mutableFloatStateOf(0f) }
    var fingerTrackY by remember { mutableFloatStateOf(0f) }
    var recentPokeCount by remember { mutableIntStateOf(0) }
    var lastPokeMs by remember { mutableLongStateOf(0L) }

    val activeRig = remember(activeBot?.id) { BotMotionRig(homeScope) }

    fun scheduleHomeReact(botId: String, gesture: String, detail: String = "") {
        if (!s.homeReactEnabled) return
        reactDebounceJob?.cancel()
        reactDebounceJob = homeScope.launch {
            delay(1100L)
            val now = System.currentTimeMillis()
            if (now - lastReactCallMs < 20_000L) return@launch
            lastReactCallMs = now
            val line = model.triggerHomeStageReact(botId, gesture, detail)
            if (line.isNotBlank()) {
                homeReactLine = line
                reactClearJob?.cancel()
                reactClearJob = homeScope.launch {
                    delay(4200L)
                    homeReactLine = ""
                }
            }
        }
    }

    // Accelerometer gravity parallax (#25) & shake-dizzy egg (#26)
    rememberTiltAndShakeSensor(
        enabled = !reduceMotion && wardrobeBot == null && !imeVisible,
        onTilt = { tx, ty -> tiltShiftX = tx; tiltShiftY = ty },
        onShake = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            activeRig.perform(BotActionId.SENSOR_SHAKE_DIZZY)
            activeBot?.let { scheduleHomeReact(it.id, "shake") }
        }
    )

    // Pager enter landing bounce (#28) + circadian opening greeting (#33/#36)
    LaunchedEffect(activeBot?.id) {
        if (activeBot == null || reduceMotion) return@LaunchedEffect
        activeRig.perform(BotActionId.PAGER_ENTER_LANDING)
        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hr in 6..8) {
            delay(650L)
            activeRig.perform(BotActionId.CIRCADIAN_MORNING_STRETCH)
        } else if (isNightCircadianHour()) {
            activeRig.workTheaterMode = "sleepy"
            activeRig.perform(BotActionId.CIRCADIAN_NIGHT_SLEEPY)
        }
    }

    // IME keyboard focus (#29) & live typing gaze scan (#30)
    LaunchedEffect(imeVisible, quickInput.length) {
        if (reduceMotion) return@LaunchedEffect
        if (imeVisible) {
            val scanX = ((quickInput.length % 10) - 4.5f) * 1.1f
            activeRig.gazeX.animateTo(scanX.coerceIn(-6f, 6f), spring(0.6f, 380f))
            activeRig.gazeY.animateTo(5.2f, spring(0.6f, 380f))
        } else {
            activeRig.gazeY.animateTo(0f, spring(0.6f, 360f))
        }
    }

    // Live Work Theater (#39..#46) + Autonomous Circadian Idle Choreography (#01..#10, #34..#38)
    val activeBusy = activeBot != null && (s.streamBotId == activeBot.id || s.workingBot == activeBot.id || s.busyBot == activeBot.id)
    val activeUnread = remember(s.messages, s.unread, activeBot?.id) {
        if (activeBot == null) 0 else s.messages.count { it.botId == activeBot.id && it.kind != "compact_summary" && it.id in s.unread }
    }
    var wasActiveBusy by remember(activeBot?.id) { mutableStateOf(false) }
    LaunchedEffect(activeBusy, s.streamTool, s.online, activeBot?.id) {
        if (activeBot == null) return@LaunchedEffect
        if (wasActiveBusy && !activeBusy) {
            activeRig.workTheaterMode = ""
            activeRig.perform(BotActionId.WORK_TASK_COMPLETE_SPIN)
        }
        wasActiveBusy = activeBusy
        activeRig.workTheaterMode = when {
            activeBusy && s.streamTool.contains("cloud", ignoreCase = true) -> "coding"
            activeBusy && s.streamTool.contains("bash", ignoreCase = true) -> "coding"
            activeBusy -> "thinking"
            isNightCircadianHour() -> "sleepy"
            else -> ""
        }
    }
    LaunchedEffect(activeBot?.id, reduceMotion, wardrobeBot == null) {
        if (activeBot == null || reduceMotion || wardrobeBot != null) return@LaunchedEffect
        val idlePool = listOf(
            BotActionId.IDLE_LOOK_AROUND,
            BotActionId.IDLE_CURIOUS_TILT,
            BotActionId.IDLE_DOUBLE_BLINK,
            BotActionId.IDLE_SLOW_BLINK,
            BotActionId.IDLE_MINI_HOP,
            BotActionId.IDLE_HUM_SWAY,
            BotActionId.IDLE_MINI_SHIVER,
            BotActionId.IDLE_DEEP_SIGH,
            BotActionId.IDLE_HALF_SPIN
        )
        var tick = 0
        while (true) {
            delay(if (activeUnread > 0) 4200L else 6400L)
            if (imeVisible) continue
            if (activeUnread > 0 && tick % 2 == 0) {
                activeRig.perform(BotActionId.WORK_UNREAD_BOUNCE)
            } else if (isNightCircadianHour()) {
                activeRig.perform(BotActionId.CIRCADIAN_NIGHT_SLEEPY)
            } else {
                val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                if (hr in 13..14 && tick % 3 == 1) {
                    activeRig.perform(BotActionId.CIRCADIAN_AFTERNOON_NOD)
                } else {
                    val equippedHat = activeBot.wardrobe["hat"].orEmpty()
                    val equippedAcc = activeBot.wardrobe["accessory"].orEmpty()
                    when {
                        equippedHat == "hat_headphones" && tick % 4 == 0 -> activeRig.perform(BotActionId.WARDROBE_HEADPHONES_GROOVE)
                        (equippedHat == "hat_fox_ears" || equippedHat == "hat_cat_ears") && tick % 3 == 0 -> activeRig.perform(BotActionId.WARDROBE_EARS_TWITCH)
                        equippedAcc == "acc_coffee" && tick % 5 == 0 -> activeRig.perform(BotActionId.WARDROBE_COFFEE_SIP_SIGH)
                        else -> activeRig.perform(idlePool[tick % idlePool.size])
                    }
                }
            }
            tick++
        }
    }

    Box(modifier.background(c.bg)) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        // 1. Minimalist Apple Top Bar: Date + Single Settings Icon
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                dateHeader,
                Modifier.weight(1f),
                color = c.muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            if (!apiReady) {
                Box(
                    Modifier.padding(end = 8.dp)
                        .clip(CircleShape)
                        .background(c.accent)
                        .iosPressScale(0.94f) { model.openSettings() }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text("配置 API", color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Box(
                Modifier.size(40.dp)
                    .clip(CircleShape)
                    .background(c.surface)
                    .iosPressScale(0.92f) {
                        focus.clearFocus()
                        model.openSettings()
                    }
                    .semantics { contentDescription = "设置与工具" },
                contentAlignment = Alignment.Center
            ) {
                PulseIcon("settings", c.ink, Modifier.size(19.dp))
                if (s.memoryNeedsAttention) {
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 6.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF59E0B))
                    )
                }
            }
        }

        // 2. Continuous Inertial HorizontalPager Living Avatar Stage
        Box(
            Modifier.weight(1f)
                .fillMaxWidth()
                .pointerInput(activeBot?.id, imeVisible) {
                    if (activeBot == null || imeVisible) return@pointerInput
                    detectVerticalDragGestures(
                        onDragStart = { dragOpenAccumPx = 0f },
                        onVerticalDrag = { change, dragAmount ->
                            if (dragAmount < 0f || dragOpenAccumPx < 0f) {
                                change.consume()
                                dragOpenAccumPx = (dragOpenAccumPx + dragAmount).coerceIn(-size.height * 0.7f, 0f)
                                val frac = (-dragOpenAccumPx / (size.height * 0.45f)).coerceIn(0f, 1f)
                                onDragOpenProgress(frac)
                            }
                        },
                        onDragEnd = {
                            val frac = (-dragOpenAccumPx / (size.height * 0.45f)).coerceIn(0f, 1f)
                            dragOpenAccumPx = 0f
                            val shouldOpen = frac >= 0.22f
                            if (shouldOpen) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                focus.clearFocus()
                                model.open(activeBot.id)
                            }
                            onCommitDragOpen(shouldOpen, frac)
                        },
                        onDragCancel = {
                            val frac = (-dragOpenAccumPx / (size.height * 0.45f)).coerceIn(0f, 1f)
                            dragOpenAccumPx = 0f
                            onCommitDragOpen(false, frac)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            if (allBots.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = if (allBots.size > 1) 66.dp else 16.dp),
                        pageSpacing = 4.dp,
                        beyondViewportPageCount = 1
                    ) { page ->
                        val pageBot = allBots.getOrNull(page) ?: return@HorizontalPager
                        val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                        val absOff = abs(pageOffset).coerceIn(0f, 1.5f)
                        val isCurrentPage = page == safeIdx
                        val latestMsg = remember(s.messages, pageBot.id) {
                            s.messages.lastOrNull { it.botId == pageBot.id && it.kind != "compact_summary" }
                        }
                        val isBusy = s.streamBotId == pageBot.id || s.workingBot == pageBot.id || s.busyBot == pageBot.id
                        val unreadCount = remember(s.messages, s.unread, pageBot.id) {
                            s.messages.count { it.botId == pageBot.id && it.kind != "compact_summary" && it.id in s.unread }
                        }
                        val avatarInteraction = remember(pageBot.id) { MutableInteractionSource() }
                        val avatarPressed by avatarInteraction.collectIsPressedAsState()
                        val jellySquash by animateFloatAsState(
                            targetValue = if (avatarPressed) 0.16f else 0f,
                            animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.52f, stiffness = 420f),
                            label = "avatar_jelly_${pageBot.id}"
                        )

                        Column(
                            Modifier.fillMaxWidth()
                                .graphicsLayer {
                                    // Multi-layer parallax: outer silhouette scales smoothly with 3D perspective
                                    val sc = (1f - absOff * 0.36f).coerceIn(0.56f, 1f)
                                    scaleX = sc
                                    scaleY = sc
                                    rotationY = (-pageOffset * 16f).coerceIn(-22f, 22f)
                                    cameraDistance = 14f * this.density
                                    alpha = (1f - absOff * 0.58f).coerceIn(0.32f, 1f)
                                },
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // Frameless minimalist Apple-Music-style lyric micro-reaction above avatar (only when active)
                            Box(
                                Modifier.height(24.dp).fillMaxWidth().padding(horizontal = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = isCurrentPage && homeReactLine.isNotBlank() && !imeVisible,
                                    enter = fadeIn(tween(260)),
                                    exit = fadeOut(tween(420))
                                ) {
                                    Text(
                                        text = homeReactLine,
                                        color = c.muted.copy(alpha = 0.88f),
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Box(
                                Modifier
                                    .onGloballyPositioned { coords ->
                                        if (isCurrentPage && absOff < 0.08f) {
                                            val r = coords.boundsInRoot()
                                            if (r.width > 1f && r.height > 1f) onAvatarBounds(r)
                                        }
                                    }
                                    .graphicsLayer { alpha = if (hideSharedHero && isCurrentPage) 0f else 1f }
                                    .pointerInput(pageBot.id, isCurrentPage) {
                                        val diaPx = with(density) { heroDiameter.toPx() }
                                        detectTapGestures(
                                            onTap = { tapOffset ->
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                focus.clearFocus()
                                                if (!isCurrentPage) {
                                                    homeScope.launch { pagerState.animateScrollToPage(page) }
                                                    return@detectTapGestures
                                                }
                                                if (activeRig.eyeMood == EyeMood.SLEEPY) {
                                                    activeRig.perform(BotActionId.CIRCADIAN_NIGHT_STARTLE_WAKE)
                                                }
                                                model.open(pageBot.id)
                                            },
                                            onDoubleTap = { tapOffset ->
                                                if (!isCurrentPage) return@detectTapGestures
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                val now = System.currentTimeMillis()
                                                recentPokeCount = if (now - lastPokeMs < 3200L) recentPokeCount + 1 else 1
                                                lastPokeMs = now
                                                val relX = tapOffset.x / diaPx.coerceAtLeast(1f)
                                                val relY = tapOffset.y / diaPx.coerceAtLeast(1f)
                                                when {
                                                    recentPokeCount >= 5 -> {
                                                        activeRig.perform(BotActionId.GESTURE_POKE_5X_SHY_CURL)
                                                        scheduleHomeReact(pageBot.id, "poke_multi")
                                                    }
                                                    recentPokeCount >= 3 -> {
                                                        activeRig.perform(BotActionId.GESTURE_POKE_3X_POUT)
                                                        scheduleHomeReact(pageBot.id, "poke_multi")
                                                    }
                                                    relY in 0.28f..0.58f && relX in 0.34f..0.72f -> {
                                                        activeRig.perform(BotActionId.TAP_SINGLE_EYE_WINK, leftEye = relX < 0.53f)
                                                        scheduleHomeReact(pageBot.id, "wink_eye")
                                                    }
                                                    else -> {
                                                        activeRig.perform(BotActionId.GESTURE_DOUBLE_TAP_POKE)
                                                        scheduleHomeReact(pageBot.id, "poke")
                                                    }
                                                }
                                            },
                                            onLongPress = {
                                                if (!isCurrentPage) return@detectTapGestures
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                focus.clearFocus()
                                                activeRig.perform(BotActionId.GESTURE_LONG_PRESS_CHARGE)
                                                wardrobeBot = pageBot
                                            }
                                        )
                                    }
                                    .pointerInput(pageBot.id, isCurrentPage) {
                                        if (!isCurrentPage) return@pointerInput
                                        val diaPx = with(density) { heroDiameter.toPx() }
                                        var accDx = 0f
                                        var accDy = 0f
                                        var totalPath = 0f
                                        var directionFlips = 0
                                        var lastSignX = 0f
                                        detectDragGestures(
                                            onDragStart = {
                                                accDx = 0f; accDy = 0f; totalPath = 0f; directionFlips = 0; lastSignX = 0f
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                accDx += dragAmount.x
                                                accDy += dragAmount.y
                                                totalPath += kotlin.math.hypot(dragAmount.x, dragAmount.y)
                                                if (abs(dragAmount.x) > 2f) {
                                                    val sgn = if (dragAmount.x > 0f) 1f else -1f
                                                    if (lastSignX != 0f && sgn != lastSignX) directionFlips++
                                                    lastSignX = sgn
                                                }
                                                if (directionFlips >= 2) {
                                                    // Gentle back-and-forth head rub -> Petting (#12)
                                                    if (directionFlips == 2) {
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        activeRig.perform(BotActionId.GESTURE_PET_HEAD)
                                                        scheduleHomeReact(pageBot.id, "pet")
                                                    }
                                                } else {
                                                    // Pinch / stretch jelly drag (#17)
                                                    activeRig.applyLiveDrag(accDx, accDy, diaPx)
                                                }
                                            },
                                            onDragEnd = {
                                                activeRig.releaseDragOvershoot()
                                                when {
                                                    totalPath > diaPx * 2.2f && directionFlips >= 4 -> {
                                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        activeRig.perform(BotActionId.GESTURE_CIRCLE_RUB_DIZZY)
                                                        scheduleHomeReact(pageBot.id, "spin_dizzy")
                                                    }
                                                    directionFlips < 2 && accDy < -diaPx * 0.24f && abs(accDx) < diaPx * 0.25f -> {
                                                        activeRig.perform(BotActionId.GESTURE_CHIN_LIFT_BLUSH)
                                                        scheduleHomeReact(pageBot.id, "chin_lift")
                                                    }
                                                    directionFlips < 2 && totalPath > diaPx * 0.35f -> {
                                                        scheduleHomeReact(pageBot.id, "pinch")
                                                    }
                                                }
                                            },
                                            onDragCancel = { activeRig.releaseDragOvershoot() }
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                PulseAvatar(
                                    bot = pageBot,
                                    state = s,
                                    diameter = heroDiameter,
                                    showStatusDot = false,
                                    ringColor = c.bg,
                                    gazeShiftX = ((-pageOffset * 9f) + (if (isCurrentPage) tiltShiftX + fingerTrackX else 0f)).coerceIn(-10f, 10f),
                                    gazeShiftY = ((dragOpenAccumPx / 80f) + (if (isCurrentPage) tiltShiftY + fingerTrackY else 0f)).coerceIn(-6f, 6f),
                                    enableLiveBlink = isCurrentPage,
                                    jellySquash = jellySquash,
                                    motionRig = if (isCurrentPage) activeRig else null
                                )
                                if (unreadCount > 0) {
                                    Box(
                                        Modifier.align(Alignment.TopEnd)
                                            .padding(top = 6.dp, end = 6.dp)
                                            .defaultMinSize(minWidth = 24.dp, minHeight = 24.dp)
                                            .clip(CircleShape)
                                            .background(c.accent)
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            unreadCount.toString(),
                                            color = c.userInk,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            style = TextStyle(fontFeatureSettings = "tnum")
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(if (imeVisible) 10.dp else 20.dp))

                            Text(
                                pageBot.name,
                                Modifier
                                    .onGloballyPositioned { coords ->
                                        if (isCurrentPage && absOff < 0.08f) {
                                            val r = coords.boundsInRoot()
                                            if (r.width > 1f && r.height > 1f) onNameBounds(r)
                                        }
                                    }
                                    .graphicsLayer {
                                        val textFade = (1f - absOff * 1.4f).coerceIn(0f, 1f)
                                        alpha = if (hideSharedHero && isCurrentPage) 0f else textFade
                                        translationX = pageOffset * 28f
                                    },
                                color = c.ink,
                                fontSize = if (imeVisible) 20.sp else 26.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.5).sp
                            )

                            if (!imeVisible) {
                                Spacer(Modifier.height(8.dp))
                                val themeColors = PulseTheme.colors
                                val mdStyles = remember(themeColors) { MarkdownModel.Styles.of(themeColors) }
                                val subtitleAnnotated = remember(isBusy, s.streamTool, latestMsg?.id, latestMsg?.text, latestMsg?.sticker, pageBot.description, mdStyles) {
                                    when {
                                        isBusy -> androidx.compose.ui.text.AnnotatedString(
                                            s.streamTool.takeIf { it.isNotBlank() }?.let { "正在${humanizeToolName(it, null)}…" }
                                                ?: "正在思考…"
                                        )
                                        latestMsg != null && latestMsg.text.isNotBlank() ->
                                            MarkdownModel.toPreviewAnnotated(latestMsg.text, mdStyles, maxChars = 110)
                                        latestMsg != null && latestMsg.sticker.isNotBlank() ->
                                            androidx.compose.ui.text.AnnotatedString("[图片]")
                                        else -> androidx.compose.ui.text.AnnotatedString(
                                            pageBot.description.ifBlank { "轻触头像或直接发消息开始对话" }
                                        )
                                    }
                                }
                                Text(
                                    text = subtitleAnnotated,
                                    modifier = Modifier.widthIn(max = 260.dp)
                                        .graphicsLayer {
                                            alpha = (1f - absOff * 1.6f).coerceIn(0f, 1f)
                                            translationX = pageOffset * 42f
                                        }
                                        .clip(RoundedCornerShape(14.dp))
                                        .iosPressScale(0.97f) { model.open(pageBot.id) }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    color = if (isBusy) c.ink.copy(alpha = 0.85f) else c.muted,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }

                    if (allBots.size > 1 && !imeVisible) {
                        Spacer(Modifier.height(18.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            allBots.forEachIndexed { idx, _ ->
                                val isCur = idx == safeIdx
                                val dotW by animateDpAsState(
                                    targetValue = if (isCur) 20.dp else 6.dp,
                                    animationSpec = iosInteractiveSpring(reduceMotion),
                                    label = "home_dot_w"
                                )
                                Box(
                                    Modifier.height(6.dp)
                                        .width(dotW)
                                        .clip(CircleShape)
                                        .background(if (isCur) c.accent else c.faint.copy(alpha = 0.45f))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            homeScope.launch { pagerState.animateScrollToPage(idx) }
                                        }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Real Functional Home Attach Drawer (`+`) + Shared Borderless Solid Oval Quick Composer
        if (activeBot != null) {
            val homeAtts = remember(s.attachments, s.botId, activeBot.id) {
                if (s.botId == activeBot.id) s.attachments else emptyList()
            }
            val plusRot by animateFloatAsState(
                targetValue = if (showHomePlusHub) 45f else 0f,
                animationSpec = iosInteractiveSpring(reduceMotion),
                label = "home_plus_rot"
            )
            Column(
                Modifier.widthIn(max = 580.dp)
                    .fillMaxWidth()
                    .align(Alignment.CenterHorizontally)
                    .padding(bottom = 12.dp)
            ) {
                if (showHomePlusHub) {
                    val density = LocalDensity.current
                    val popupOffsetY = with(density) { (-62).dp.roundToPx() }
                    val popupOffsetX = with(density) { 4.dp.roundToPx() }
                    Popup(
                        alignment = Alignment.BottomStart,
                        offset = IntOffset(popupOffsetX, popupOffsetY),
                        onDismissRequest = { showHomePlusHub = false },
                        properties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true)
                    ) {
                        Column(
                            Modifier.widthIn(min = 216.dp, max = 248.dp)
                                .shadow(if (c.isDark) 18.dp else 12.dp, RoundedCornerShape(20.dp), ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (c.isDark) c.elevated else c.surface)
                                .border(0.5.dp, c.line.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                                .padding(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            @Composable
                            fun HomePopItem(icon: String, label: String, onTap: () -> Unit) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(13.dp))
                                        .iosPressScale(0.97f) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            showHomePlusHub = false
                                            onTap()
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                                ) {
                                    PulseIcon(icon, c.ink.copy(alpha = 0.88f), Modifier.size(17.dp))
                                    Text(label, color = c.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                                }
                            }
                            HomePopItem("camera", "快速拍照") { model.captureQuickPhoto() }
                            HomePopItem("image", "相册照片 / 截图") { model.chooseMediaGallery() }
                            HomePopItem("file", "浏览文件 / PDF") { model.chooseDocuments() }
                        }
                    }
                }

                if (homeAtts.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        homeAtts.take(3).forEach { att ->
                            Box(
                                Modifier.clip(RoundedCornerShape(10.dp))
                                    .background(c.surface)
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(att.name.take(18), color = c.ink, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }

                val canQuickSend = (quickInput.isNotBlank() || homeAtts.isNotEmpty()) && !s.uploading
                Row(
                    Modifier.fillMaxWidth()
                        .shadow(elevation = if (c.isDark) 8.dp else 4.dp, shape = RoundedCornerShape(28.dp), ambientColor = Color.Black.copy(alpha = 0.28f), spotColor = Color.Black.copy(alpha = 0.28f))
                        .clip(RoundedCornerShape(28.dp))
                        .background(c.aiBubble)
                        .padding(horizontal = 7.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        Modifier.size(38.dp)
                            .clip(CircleShape)
                            .background(if (showHomePlusHub) c.accent.copy(alpha = 0.16f) else c.fill)
                            .iosPressScale(0.90f) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                focus.clearFocus()
                                showHomePlusHub = !showHomePlusHub
                            }
                            .semantics { contentDescription = "首页附件与拍照" },
                        contentAlignment = Alignment.Center
                    ) {
                        PulseIcon(
                            "plus",
                            if (showHomePlusHub) c.accent else c.ink.copy(alpha = 0.82f),
                            Modifier.size(18.dp).graphicsLayer { rotationZ = plusRot }
                        )
                    }
                    BasicTextField(
                        value = quickInput,
                        onValueChange = { if (it.length <= 4000) quickInput = it },
                        modifier = Modifier.weight(1f).padding(vertical = 8.dp, horizontal = 2.dp),
                        textStyle = TextStyle(color = c.ink, fontSize = 15.5.sp, lineHeight = 20.sp),
                        cursorBrush = SolidColor(c.accent),
                        singleLine = true,
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (quickInput.isEmpty()) {
                                    Text("给 ${activeBot.name} 发消息…", color = c.faint, fontSize = 15.5.sp, maxLines = 1)
                                }
                                inner()
                            }
                        }
                    )
                    Box(
                        Modifier.size(38.dp)
                            .clip(CircleShape)
                            .background(if (canQuickSend) c.accent else c.fill)
                            .iosPressScale(0.88f, enabled = canQuickSend) {
                                val toSend = quickInput.trim()
                                if (!model.ensurePaired()) {
                                    model.toast("请先连接中枢服务器或完成 AI 装机向导")
                                    return@iosPressScale
                                }
                                quickInput = ""
                                showHomePlusHub = false
                                focus.clearFocus()
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                model.sendFromHome(activeBot.id, toSend, homeAtts)
                            }
                            .semantics { contentDescription = "首页发送消息" },
                        contentAlignment = Alignment.Center
                    ) {
                        PulseIcon("send", if (canQuickSend) c.userInk else c.faint, Modifier.size(16.dp))
                    }
                }
            }
        }
    }
    wardrobeBot?.let { wb ->
        BotWardrobeSheetOverlay(
            bot = s.bots.firstOrNull { it.id == wb.id } ?: wb,
            model = model,
            onDismiss = { wardrobeBot = null }
        )
    }
    }
}
