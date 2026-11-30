package dev.bubuki.proactive

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import dev.bubuki.proactive.markdown.MarkdownText
import kotlinx.coroutines.launch
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * [Module] PulseScreenChatItems
 * [Responsibility]
 * 消息氣泡與富媒體卡片渲染領域模塊：負責單條消息氣泡渲染、思考折疊塊、多代理委派卡片、性能指標膠囊 (NativeMessage)、
 * 貼紙表情包縮略圖與大圖渲染 (PulseStickerThumb, PulseStickerImage)，以及快捷動作膠囊 (TelegramActionChip)。
 *
 * [Public API]
 * - NativeMessage(...)
 */

private val RE_PURE_STICKER_TAG = Regex("""^\[(sticker|表情|贴纸)\s*[:：][^\]]+\]$""", RegexOption.IGNORE_CASE)
private val RE_INLINE_MD_IMAGE = Regex("""!\[[^\]]*\]\(([^)\s]+)\)""")
private val RE_ITEM_MULTI_NL = Regex("""\n{3,}""")

private object AnimatedMessageRegistry {
    private val seen = LinkedHashSet<String>()
    fun claimOnce(stableKey: String): Boolean {
        if (stableKey.isBlank()) return false
        if (stableKey in seen) return false
        if (seen.size > 400) {
            val iter = seen.iterator()
            repeat(120) { if (iter.hasNext()) { iter.next(); iter.remove() } }
        }
        seen.add(stableKey)
        return true
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NativeMessage(
    model: NativePulseModel,
    bot: PulseBot,
    message: PulseMessage,
    groupedWithPrev: Boolean = false,
    groupedWithNext: Boolean = false,
    isLatestMessage: Boolean = false
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val msgScope = rememberCoroutineScope()

    val isBotToBotIn = message.kind == "bot_message"
    val isBotToBotReply = message.kind == "bot_reply"
    val isError = message.kind == "error"
    val isNotification = message.kind == "notification"
    val user = message.role == "user" && !isBotToBotIn
    var showActions by rememberSaveable(message.id) { mutableStateOf(false) }

    // Telegram Interactive Finger-Tracking Left-Swipe:
    // 1:1 linear reveal of telemetry on light swipe, haptic quote-reply past threshold
    val swipeOffset = remember(message.id) { Animatable(0f) }
    val replyTriggerPx = with(density) { 62.dp.toPx() }
    val revealWidthPx = with(density) { 44.dp.toPx() }
    val maxSwipeLeftPx = with(density) { 126.dp.toPx() }
    var replyThresholdCrossed by remember(message.id) { mutableStateOf(false) }
    var freeCopyText by remember(message.id) { mutableStateOf<String?>(null) }

    // All compaction summaries are completely hidden from the chat conversation stream.
    if (message.kind == "compact_summary") return

    // QQ-poke-style minimalist centered trace for Home Stage interactions & outfit changes
    if (message.kind == "home_interaction") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (message.actionLabel.isNotBlank()) {
                Text(
                    text = message.actionLabel,
                    color = c.faint,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center
                )
            }
            if (message.text.isNotBlank()) {
                Text(
                    text = "「${message.text}」",
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    // Fluid launch entrance ONLY for newly sent user messages (deduped by clientMsgId);
    // Assistant messages handed off from LiveStreamBubble start at 1f so they NEVER flash alpha=0 on commit!
    val reduceMotion = rememberReducedMotion()
    val stableAnimKey = remember(message.id, message.clientMsgId, message.role, message.botId) {
        when {
            message.clientMsgId.isNotBlank() -> "cmid:${message.clientMsgId}"
            message.role == "user" -> "u:${message.botId}:${message.text.trim().hashCode()}:${(message.created / 15.0).toLong()}"
            else -> "id:${message.id}"
        }
    }
    val isBrandNew = remember(stableAnimKey) {
        val eligible = !reduceMotion && user && message.optimistic
        eligible && AnimatedMessageRegistry.claimOnce(stableAnimKey)
    }
    val arriveAnim = remember(stableAnimKey) { Animatable(if (isBrandNew) 0f else 1f) }
    LaunchedEffect(stableAnimKey, isBrandNew) {
        if (isBrandNew && arriveAnim.value < 0.99f) {
            arriveAnim.animateTo(
                1f,
                if (user) spring(dampingRatio = 0.68f, stiffness = 310f)
                else spring(dampingRatio = 0.78f, stiffness = 340f)
            )
        }
    }
    val arriveShiftPx = with(density) { (if (user) 64.dp else 28.dp).toPx() }

    // Shared Finger-Tracking Left-Swipe Gesture Modifier
    val swipeGestureModifier = Modifier.pointerInput(message.id) {
        detectHorizontalDragGestures(
            onDragStart = { replyThresholdCrossed = false },
            onHorizontalDrag = { change, dragAmount ->
                if (dragAmount < 0f || swipeOffset.value < 0f) {
                    change.consume()
                    val cur = swipeOffset.value
                    val resistance = if (abs(cur) > replyTriggerPx) 0.34f else 0.78f
                    val next = (cur + dragAmount * resistance).coerceIn(-maxSwipeLeftPx, 0f)
                    if (!replyThresholdCrossed && abs(next) >= replyTriggerPx) {
                        replyThresholdCrossed = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    } else if (replyThresholdCrossed && abs(next) < replyTriggerPx * 0.82f) {
                        replyThresholdCrossed = false
                    }
                    msgScope.launch { swipeOffset.snapTo(next) }
                }
            },
            onDragEnd = {
                val triggered = abs(swipeOffset.value) >= replyTriggerPx
                msgScope.launch {
                    if (reduceMotion) swipeOffset.snapTo(0f) else swipeOffset.animateTo(0f, spring(dampingRatio = 0.74f, stiffness = 480f))
                }
                if (triggered) {
                    model.reply(message)
                }
            },
            onDragCancel = {
                msgScope.launch {
                    if (reduceMotion) swipeOffset.snapTo(0f) else swipeOffset.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 460f))
                }
            }
        )
    }

    val showSwipeReveal by remember(message.id) { derivedStateOf { swipeOffset.value < -1.5f } }
    val showUserSwipeIcon by remember(message.id) { derivedStateOf { swipeOffset.value < -2f } }
    val showReplyCueIcon by remember(message.id, replyTriggerPx) { derivedStateOf { abs(swipeOffset.value) >= replyTriggerPx * 0.65f } }
    val replyTriggered by remember(message.id, replyTriggerPx) { derivedStateOf { abs(swipeOffset.value) >= replyTriggerPx } }
    val replyCueTargetScale by animateFloatAsState(
        targetValue = if (replyTriggered) 1.12f else 0.90f,
        animationSpec = if (reduceMotion) snap() else iosInteractiveSpring(),
        label = "reply_icon_scale"
    )

    if (user) {
        val rawText = message.text
        val hasQuote = rawText.startsWith("> ") && rawText.contains("\n\n")
        val quotePart = if (hasQuote) rawText.substringBefore("\n\n").lines().joinToString(" ") { it.removePrefix("> ").trim() } else ""
        val rawBody = if (hasQuote) rawText.substringAfter("\n\n") else rawText
        val attachMarker = "\n\n附件（工作区相对路径"
        val hasAttachBlock = rawBody.contains(attachMarker)
        val cleanBody = if (hasAttachBlock) rawBody.substringBefore(attachMarker).trim() else rawBody
        val attachedPaths = if (hasAttachBlock) {
            rawBody.substringAfter(attachMarker).substringAfter("：\n", "")
                .lines().map { it.trim().removePrefix("workspace/").trimStart('/') }.filter { it.isNotBlank() }
        } else emptyList()
        val combinedPaths = remember(attachedPaths, message.attachments) {
            (attachedPaths + message.attachments.map { it.path }).filter { it.isNotBlank() }.distinct()
        }
        val userImagePaths = remember(combinedPaths) { combinedPaths.filter { CloudFiles.isImageFilename(it) } }
        val userDocPaths = remember(combinedPaths) { combinedPaths.filter { !CloudFiles.isImageFilename(it) } }
        val bodyPart = if (cleanBody == "请查看这些附件。" && combinedPaths.isNotEmpty()) "" else cleanBody

        val userBubbleShape = RoundedCornerShape(
            topStart = 20.dp,
            topEnd = if (groupedWithPrev) 6.dp else 20.dp,
            bottomEnd = if (groupedWithNext) 6.dp else 6.dp,
            bottomStart = 20.dp
        )

        Box(
            Modifier.fillMaxWidth().then(swipeGestureModifier),
            contentAlignment = Alignment.CenterEnd
        ) {
            // Emerging Reply Arrow Icon on Right during Left-Swipe
            if (showUserSwipeIcon) {
                Box(
                    Modifier.padding(end = 8.dp)
                        .size(30.dp)
                        .graphicsLayer {
                            val iconFrac = (abs(swipeOffset.value) / replyTriggerPx).coerceIn(0f, 1.2f)
                            val sc = if (replyTriggered) replyCueTargetScale else (0.5f + 0.5f * iconFrac.coerceAtMost(1f))
                            alpha = iconFrac.coerceIn(0f, 1f)
                            scaleX = sc
                            scaleY = sc
                        }
                        .clip(CircleShape)
                        .background(c.surface.copy(alpha = 0.90f)),
                    contentAlignment = Alignment.Center
                ) {
                    PulseIcon("reply", c.accent, Modifier.size(16.dp))
                }
            }

            Column(
                Modifier.fillMaxWidth()
                    .padding(start = 58.dp)
                    .graphicsLayer {
                        val p = arriveAnim.value
                        transformOrigin = TransformOrigin(0.90f, 1f)
                        translationX = swipeOffset.value
                        translationY = (1f - p) * arriveShiftPx
                        alpha = (p * 1.45f).coerceIn(0f, 1f)
                        val sc = 0.76f + 0.24f * p
                        scaleX = sc
                        scaleY = sc
                    },
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                val hasUserSticker = message.sticker.contains("/stickers/")
                val isPureUserStickerText = hasUserSticker &&
                    RE_PURE_STICKER_TAG.matches(bodyPart.trim())
                val effectiveUserBody = if (isPureUserStickerText) "" else bodyPart
                if (hasUserSticker) {
                    PulseStickerImage(model, message.sticker)
                }
                if (userImagePaths.isNotEmpty()) {
                    PulseUserMediaGrid(model = model, paths = userImagePaths, alignEnd = true)
                }
                userDocPaths.forEach { docRel ->
                    val attMeta = message.attachments.firstOrNull { it.path == docRel }
                    PulseFileAttachmentCard(
                        model = model,
                        path = docRel,
                        displayName = attMeta?.name ?: "",
                        fileSize = attMeta?.size ?: 0L
                    )
                }

                val hasTextOrQuoteBubble = effectiveUserBody.isNotBlank() || quotePart.isNotBlank() || (combinedPaths.isEmpty() && !hasUserSticker)
                if (hasTextOrQuoteBubble) {
                    Column(
                        Modifier.clip(userBubbleShape)
                            .background(c.userBubble)
                            .combinedClickable(
                                onClick = {},
                                onDoubleClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    model.reply(message)
                                },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    showActions = true
                                }
                            )
                            .padding(horizontal = 13.dp, vertical = 8.dp)
                    ) {
                        if (quotePart.isNotBlank()) {
                            Row(
                                Modifier.padding(bottom = 6.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(c.userInk.copy(alpha = 0.12f))
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.width(2.5.dp).height(24.dp)
                                        .clip(RoundedCornerShape(1.5.dp))
                                        .background(c.userInk.copy(alpha = 0.78f))
                                )
                                Column(Modifier.padding(start = 7.dp)) {
                                    Text("引用消息", color = c.userInk, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        quotePart,
                                        color = c.userInk.copy(alpha = 0.82f),
                                        fontSize = 12.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        if (effectiveUserBody.isNotBlank()) {
                            Text(effectiveUserBody, color = c.userInk, fontSize = 15.5.sp, lineHeight = 22.sp)
                        }
                        AnimatedVisibility(
                            visible = message.optimistic,
                            enter = fadeIn(tween(100)),
                            exit = shrinkVertically(spring(dampingRatio = 0.85f, stiffness = 360f)) + fadeOut(tween(200))
                        ) {
                            Row(
                                Modifier.align(Alignment.End).padding(top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    "发送中",
                                    color = c.userMeta,
                                    fontSize = 10.5.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                                PulseIcon("check", c.userMeta, Modifier.size(12.dp))
                            }
                        }
                    }
                } else {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .combinedClickable(
                                onClick = {},
                                onDoubleClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    model.reply(message)
                                },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    showActions = true
                                }
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            if (message.optimistic) "发送中" else model.time(message.created),
                            color = c.muted,
                            fontSize = 10.5.sp,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        PulseIcon(
                            if (message.optimistic) "check" else "check_double",
                            c.muted,
                            Modifier.size(13.dp)
                        )
                    }
                }

            }
            val userPreviewText = bodyPart.ifBlank { cleanBody.ifBlank { rawText } }.trim()
            AppleMessageContextOverlay(
                visible = showActions,
                previewText = userPreviewText,
                telemetry = if (message.optimistic) "正在发送" else model.time(message.created),
                actions = listOf(
                    MessageContextAction("copy", "复制全文", c.ink) { model.copy(userPreviewText); showActions = false },
                    MessageContextAction("file", "自由选择复制", c.ink) { showActions = false; freeCopyText = userPreviewText },
                    MessageContextAction("reply", "引用回复", c.ink) { model.reply(message); showActions = false },
                    MessageContextAction("edit", "编辑重发", c.accent) { model.startEditingMessage(message); showActions = false },
                    MessageContextAction("refresh", "重新发送", c.muted) { model.retryMessage(message); showActions = false }
                ),
                onDismiss = { showActions = false }
            )
            freeCopyText?.let { txt -> FreeCopyDialog(text = txt, onCopyAll = { model.copy(txt); freeCopyText = null }, onDismiss = { freeCopyText = null }) }
        }
        return
    }

    val speakerBot = message.fromBotId.takeIf { it.isNotBlank() }?.let { model.bot(it) } ?: bot
    val isOtherBot = speakerBot.id != bot.id || isBotToBotIn || isBotToBotReply
    val speakerColor = remember(speakerBot.color) {
        runCatching { Color(android.graphics.Color.parseColor(speakerBot.color)) }.getOrDefault(c.accent)
    }
    val trace = remember(message.trace) { runCatching { JSONArray(message.trace).objects() }.getOrElse { emptyList() } }
    val turnSteps = remember(message.turnSteps) { runCatching { JSONArray(message.turnSteps).objects() }.getOrElse { emptyList() } }
    val timelineItems = remember(message.timeline) { runCatching { JSONArray(message.timeline).objects() }.getOrElse { emptyList() } }

    val aiBubbleShape = RoundedCornerShape(
        topStart = if (groupedWithPrev) 6.dp else 20.dp,
        topEnd = 20.dp,
        bottomEnd = 20.dp,
        bottomStart = if (groupedWithNext) 6.dp else 6.dp
    )

    val (liveCtxTok, liveCtxThresh, _) = model.contextStatsFor(bot.id)
    val effCtxTok = if (message.ctxTokens > 0) message.ctxTokens else if (isLatestMessage) liveCtxTok else 0
    val effCtxThresh = if (message.ctxThreshold > 0) message.ctxThreshold else liveCtxThresh
    val compactBadge = message.compactedBefore.takeIf { it.isNotBlank() }?.let { "压缩 $it" }
    val ctxLine = if (effCtxTok > 0) {
        val tokStr = model.formatTokenCount(effCtxTok)
        val thrStr = if (effCtxThresh > 0) "/${model.formatTokenCount(effCtxThresh)}" else ""
        "$tokStr$thrStr"
    } else ""
    val speedLine = buildList {
        if (message.cacheHitPct > 0) add("缓存${message.cacheHitPct}%")
        if (message.ttftMs > 0) {
            add(if (message.ttftMs >= 1000) String.format(java.util.Locale.US, "%.1fs", message.ttftMs / 1000.0) else "${message.ttftMs}ms")
        }
    }.joinToString(" · ")
    val rateLine = buildList {
        if (message.tps > 0.0) add(String.format(java.util.Locale.US, "%.0ft/s", message.tps))
        if (message.apiCalls > 1) add("${message.apiCalls}轮")
        if (message.created > 0.0) add(model.time(message.created))
    }.joinToString(" · ")
    val telemetryRow1 = listOfNotNull(compactBadge, ctxLine.takeIf { it.isNotEmpty() }).joinToString(" · ")
    val telemetryRow2 = listOfNotNull(speedLine.takeIf { it.isNotEmpty() }, rateLine.takeIf { it.isNotEmpty() }).joinToString(" · ")

    Box(
        Modifier.fillMaxWidth().then(swipeGestureModifier),
        contentAlignment = Alignment.CenterStart
    ) {
        // 1:1 linear compact vertical telemetry stack + reply cue on left-swipe (zero clipping!)
        if (showSwipeReveal) {
            val baseSlidePx = with(density) { 12.dp.toPx() }
            Row(
                Modifier.align(Alignment.CenterEnd)
                    .padding(end = 2.dp)
                    .graphicsLayer {
                        val frac = (abs(swipeOffset.value) / revealWidthPx).coerceIn(0f, 1f)
                        alpha = frac
                        translationX = baseSlidePx * (1f - frac)
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (compactBadge != null) {
                        Text(
                            compactBadge,
                            Modifier.clip(RoundedCornerShape(5.dp))
                                .background(c.green.copy(alpha = 0.16f))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                            color = c.green,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                    if (ctxLine.isNotEmpty()) {
                        Text(ctxLine, color = c.ink.copy(alpha = 0.78f), fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
                    }
                    if (speedLine.isNotEmpty()) {
                        Text(speedLine, color = c.muted, fontSize = 9.5.sp, maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
                    }
                    if (rateLine.isNotEmpty()) {
                        Text(rateLine, color = c.faint, fontSize = 9.5.sp, maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
                    }
                }
                if (showReplyCueIcon) {
                    Box(
                        Modifier.size(26.dp)
                            .graphicsLayer {
                                val iconFrac = (abs(swipeOffset.value) / replyTriggerPx).coerceIn(0f, 1.2f)
                                val sc = if (replyTriggered) replyCueTargetScale else (0.5f + 0.5f * iconFrac.coerceAtMost(1f))
                                scaleX = sc
                                scaleY = sc
                            }
                            .clip(CircleShape)
                            .background(c.surface.copy(alpha = 0.92f)),
                        contentAlignment = Alignment.Center
                    ) {
                        PulseIcon("reply", c.accent, Modifier.size(14.dp))
                    }
                }
            }
        }

        Column(
            Modifier.fillMaxWidth()
                .padding(end = 48.dp)
                .graphicsLayer {
                    val p = arriveAnim.value
                    transformOrigin = TransformOrigin(0.08f, 0.85f)
                    translationX = swipeOffset.value
                    translationY = (1f - p) * arriveShiftPx
                    alpha = (p * 1.4f).coerceIn(0f, 1f)
                    val sc = 0.88f + 0.12f * p
                    scaleX = sc
                    scaleY = sc
                },
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            val cleanThought = message.thought.trim().takeIf { it.isNotEmpty() && !it.startsWith("正在生成 ") && !it.startsWith("正在准备调用 ") }.orEmpty()

            // 2. Sticker / Returned Image rendered cleanly
            if (message.sticker.isNotBlank() && !message.sticker.endsWith("/路径")) {
                PulseStickerImage(model, message.sticker)
            }
            val inlineMdImages = remember(message.text) {
                RE_INLINE_MD_IMAGE
                    .findAll(message.text)
                    .map { it.groupValues[1].trim() }
                    .filter { u ->
                        u.isNotBlank() &&
                            !u.endsWith("/路径") &&
                            (u.startsWith("/workspace-media/") || u.startsWith("http://") || u.startsWith("https://") || CloudFiles.isImageFilename(u))
                    }
                    .toList()
            }
            val aiAttImages = remember(message.attachments, message.sticker, inlineMdImages) {
                (message.attachments.map { it.path }.filter { CloudFiles.isImageFilename(it) && it != message.sticker } +
                    inlineMdImages.filter { it != message.sticker })
                    .distinct()
            }
            val aiAttDocs = remember(message.attachments) {
                message.attachments.filter { !CloudFiles.isImageFilename(it.path) }
            }
            if (aiAttImages.isNotEmpty()) {
                PulseUserMediaGrid(model = model, paths = aiAttImages, alignEnd = false)
            }

            // 4. Framed Assistant Card Bubble (distinct surface + crisp 0.8dp hairline border)
            val isCollabBubble = isBotToBotIn || isBotToBotReply
            val collabPurple = Color(0xFFB568F7)
            val aiCleanText = remember(message.text, inlineMdImages) {
                if (inlineMdImages.isEmpty()) message.text
                else message.text
                    .replace(RE_INLINE_MD_IMAGE) { m ->
                        val target = m.groupValues[1].trim()
                        if (target in inlineMdImages) "" else m.value
                    }
                    .replace(RE_ITEM_MULTI_NL, "\n\n")
                    .trim()
            }
            val hasBubbleContent = aiCleanText.isNotBlank() || isError || timelineItems.isNotEmpty() || trace.isNotEmpty() || cleanThought.isNotBlank()
            if (hasBubbleContent) {
                val containerBg = when {
                    isCollabBubble -> c.elevated
                    isError -> c.warn.copy(alpha = 0.10f)
                    else -> c.aiBubble
                }
                val showHeader = isCollabBubble || ((isOtherBot || isNotification || message.kind == "curiosity") && !groupedWithPrev)
                val hasCloudShortcut = trace.any {
                    val tn = it.optString("tool")
                    tn == "cloud" || tn == "cloud_desktop" || tn == "cloud_computer"
                }
                val hasPhoneShortcut = trace.any {
                    it.optString("tool").startsWith("phone") &&
                        it.optJSONObject("arguments")?.optString("op") !in listOf("notifications", "get_notifications", "recent_notifications", "notifs", "notification")
                }
                UnifiedTimelineBubbleContent(
                    model = model,
                    cardKey = message.id,
                    timeline = timelineItems,
                    fallbackTrace = trace,
                    fallbackText = aiCleanText,
                    thought = cleanThought,
                    isLive = false,
                    isError = isError,
                    turnId = message.turnId,
                    inlineStripRegex = RE_INLINE_MD_IMAGE,
                    inlineStripSet = inlineMdImages,
                    bubbleShape = aiBubbleShape,
                    bubbleBg = containerBg,
                    headerContent = if (showHeader) {
                        {
                            val headerTitle = when {
                                isBotToBotIn && message.direction == "outbound" ->
                                    "委派给 ${message.toBotName.ifBlank { speakerBot.name }} · 协作派单"
                                isBotToBotIn ->
                                    "来自 ${message.fromBotName.ifBlank { speakerBot.name }} · 协作委托"
                                isBotToBotReply && message.direction == "outbound" ->
                                    "回复 ${message.toBotName.ifBlank { "主助理" }} · 协作结论"
                                isBotToBotReply ->
                                    "来自 ${message.fromBotName.ifBlank { speakerBot.name }} · 协作回信"
                                else ->
                                    message.fromBotName.ifBlank { speakerBot.name }
                            }
                            if (isCollabBubble) {
                                Row(
                                    Modifier.clip(RoundedCornerShape(8.dp))
                                        .background(collabPurple.copy(alpha = 0.14f))
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    PulseIcon("share", collabPurple, Modifier.size(12.5.dp))
                                    Text(headerTitle, fontSize = 12.sp, color = collabPurple, fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        headerTitle,
                                        fontSize = 13.sp,
                                        color = if (isOtherBot) speakerColor else c.accent,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (message.kind == "curiosity") {
                                        Text(" · 主动关心", fontSize = 11.sp, color = c.muted)
                                    }
                                }
                            }
                        }
                    } else null,
                    footerContent = if (hasCloudShortcut || hasPhoneShortcut) {
                        {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (hasCloudShortcut) {
                                    Box(
                                        Modifier.heightIn(min = 30.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(c.fill)
                                            .iosPressScale(0.95f) { model.openCloudDesktop() }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("查看电脑 ›", color = c.ink, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                                if (hasPhoneShortcut) {
                                    Box(
                                        Modifier.heightIn(min = 30.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(c.fill)
                                            .iosPressScale(0.95f) { model.launchFloatingVirtualDisplay() }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("虚拟屏 ›", color = c.ink, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    } else null,
                    onDoubleClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        model.reply(message)
                    },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        showActions = true
                    },
                )
            }

            if (aiAttDocs.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    aiAttDocs.forEach { att ->
                        PulseFileAttachmentCard(
                            model = model,
                            path = att.path,
                            displayName = att.name,
                            fileSize = att.size
                        )
                    }
                }
            }

            if (isError && message.text.isNotBlank()) {
                val isCfgErr = listOf("HTTP 400", "HTTP 401", "HTTP 403", "HTTP 404", "API Key", "api_key", "model=").any { message.text.contains(it, ignoreCase = true) }
                if (isCfgErr && message.botId != model.ui.primary) {
                    PulseAction("让主助理排查模型配置") { model.askPrimaryToHealError(message) }
                }
            }

            // 5. Telegram Inline Keyboard Buttons
            if (isLatestMessage && message.id !in s.consumedChoiceIds && message.choices.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    message.choices.forEach { choice ->
                        Box(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 40.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(c.surface.copy(alpha = 0.90f))
                                .iosPressScale(0.97f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    model.consumeChoiceAndSend(message.id, choice.value)
                                }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "✦ ${choice.label}",
                                modifier = Modifier.fillMaxWidth().then(
                                    if (reduceMotion) Modifier else Modifier.basicMarquee(iterations = 2)
                                ),
                                color = c.accent,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            if (message.variants.size > 1) {
                val totalV = message.variants.size
                val curV = message.activeVariantIdx.coerceIn(0, totalV - 1)
                val prevV = if (curV > 0) curV - 1 else totalV - 1
                val nextV = (curV + 1) % totalV
                Row(
                    Modifier.padding(top = 2.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.surface.copy(alpha = 0.85f))
                        .border(0.5.dp, c.line.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .iosPressScale(0.92f) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                model.switchMessageVariant(message, prevV)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "‹",
                            color = c.muted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (totalV <= 6) {
                        for (vIdx in 0 until totalV) {
                            val isSel = vIdx == curV
                            Box(
                                Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .iosPressScale(0.92f, enabled = !isSel) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        model.switchMessageVariant(message, vIdx)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    Modifier.clip(RoundedCornerShape(6.dp))
                                        .background(if (isSel) c.accent else Color.Transparent)
                                        .padding(horizontal = 9.dp, vertical = 3.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "${vIdx + 1}",
                                        color = if (isSel) c.userInk else c.muted,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            "${curV + 1} / $totalV",
                            Modifier.padding(horizontal = 6.dp),
                            color = c.ink,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                    Box(
                        Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .iosPressScale(0.92f) { model.switchMessageVariant(message, nextV) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "›",
                            color = c.muted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            val fullTelemetry = listOfNotNull(
                message.engine.takeIf { it.isNotBlank() },
                telemetryRow1.takeIf { it.isNotBlank() },
                telemetryRow2.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            AppleMessageContextOverlay(
                visible = showActions,
                previewText = aiCleanText.ifBlank { message.text }.trim(),
                telemetry = fullTelemetry,
                actions = listOf(
                    MessageContextAction("copy", "复制全文", c.ink) { model.copy(message.text); showActions = false },
                    MessageContextAction("file", "自由选择复制", c.ink) { showActions = false; freeCopyText = aiCleanText.ifBlank { message.text }.trim() },
                    MessageContextAction("reply", "引用回复", c.ink) { model.reply(message); showActions = false },
                    MessageContextAction("refresh", "重新生成", c.ink) { model.rerollMessage(message); showActions = false },
                    MessageContextAction("pin", "钉住到 ${bot.name} 专属记忆", c.accent) {
                        val t = message.text.trim()
                        val clipped = if (t.length <= 280) t else {
                            val cut = if (t[279].isHighSurrogate()) 279 else 280
                            t.substring(0, cut) + "…"
                        }
                        model.addMemoryPin(clipped, botId = bot.id)
                        showActions = false
                    }
                ),
                onDismiss = { showActions = false }
            )
            freeCopyText?.let { txt -> FreeCopyDialog(text = txt, onCopyAll = { model.copy(txt); freeCopyText = null }, onDismiss = { freeCopyText = null }) }
        }
    }
}

@Composable
private fun FreeCopyDialog(text: String, onCopyAll: () -> Unit, onDismiss: () -> Unit) {
    val c = LocalPulsePalette.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier.fillMaxWidth(0.92f)
                .heightIn(min = 160.dp, max = 560.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(c.surface)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("自由选择复制", color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("长按并拖动即可自由选取任意片段", color = c.muted, fontSize = 11.5.sp)
                }
                Text(
                    "复制全文",
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(c.accent)
                        .iosPressScale(0.95f, onClick = onCopyAll)
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    color = c.userInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                Modifier.weight(1f, fill = false)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.bg)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                SelectionContainer {
                    Text(text, color = c.ink, fontSize = 15.sp, lineHeight = 23.sp)
                }
            }
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.fill)
                    .iosPressScale(0.97f, onClick = onDismiss)
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("完成", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

