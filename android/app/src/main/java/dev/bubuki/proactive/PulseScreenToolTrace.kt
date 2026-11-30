package dev.bubuki.proactive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bubuki.proactive.markdown.MarkdownText
import org.json.JSONObject

/**
 * [Module] PulseScreenToolTrace
 * [Responsibility]
 * Apple-HIG borderless independent process capsule (`UnifiedTimelineBubbleContent`) floating ABOVE
 * the pure assistant prose bubble:
 * - Single thinking-only turns expand directly on 1 tap (zero nested double-accordion).
 * - Multi-item turns (thinking + automatic `vector_recall` 5 items + tools) show flat parallel
 *   independently collapsible sub-items so long thinking never hijacks scroll.
 */

private val RE_TRACE_MULTI_NL = Regex("""\n{3,}""")

private data class AppleProcessStep(
    val tool: String,
    val args: JSONObject?,
    val result: JSONObject?,
    val status: String,
    val durationMs: Long,
    val contextNote: String = "",
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UnifiedTimelineBubbleContent(
    model: NativePulseModel,
    cardKey: String,
    timeline: List<JSONObject>,
    fallbackTrace: List<JSONObject>,
    fallbackText: String,
    thought: String,
    isLive: Boolean,
    isError: Boolean = false,
    streamStartedAt: Long = 0L,
    turnId: String = "",
    inlineStripRegex: Regex? = null,
    inlineStripSet: List<String> = emptyList(),
    bubbleShape: Shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp),
    bubbleBg: Color? = null,
    headerContent: (@Composable () -> Unit)? = null,
    footerContent: (@Composable () -> Unit)? = null,
    onDoubleClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalPulsePalette.current
    val haptics = LocalHapticFeedback.current
    val reduceMotion = LocalReduceMotion.current
    val powerSave = LocalPowerSaveMode.current
    val effectiveBg = bubbleBg ?: c.aiBubble
    val lifecycleStarted = rememberLifecycleStarted()

    val cleanThought = remember(thought, isLive) {
        val raw = thought.removePrefix("💭").removePrefix("⚡").trim()
        when {
            raw.startsWith("正在生成 ") || raw.startsWith("正在准备调用 ") -> ""
            !isLive && raw == "正在向云端发送指令并建立实时流…" -> ""
            else -> raw
        }
    }

    val (pureProse, processSteps) = remember(timeline, fallbackTrace, fallbackText, inlineStripRegex, inlineStripSet) {
        val proseSegs = ArrayList<String>()
        val steps = ArrayList<AppleProcessStep>()
        var lastShortNote = ""
        if (timeline.isNotEmpty()) {
            for (item in timeline) {
                when (item.optString("type")) {
                    "text" -> {
                        val rawSeg = stripResidualControlTags(item.optString("text", ""))
                        val cleanSeg = if (inlineStripRegex == null || inlineStripSet.isEmpty()) rawSeg else {
                            rawSeg.replace(inlineStripRegex) { m ->
                                if (m.groupValues[1].trim() in inlineStripSet) "" else m.value
                            }.replace(RE_TRACE_MULTI_NL, "\n\n").trim()
                        }
                        if (cleanSeg.isNotBlank()) {
                            proseSegs.add(cleanSeg)
                            val tailLine = cleanSeg.lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
                            lastShortNote = if (tailLine.length > 32) tailLine.take(31) + "…" else tailLine
                        }
                    }
                    "tool" -> {
                        steps.add(
                            AppleProcessStep(
                                tool = item.optString("tool", "tool"),
                                args = item.optJSONObject("arguments"),
                                result = item.optJSONObject("result"),
                                status = item.optString("status", "done"),
                                durationMs = item.optLong("duration_ms", 0L),
                                contextNote = lastShortNote,
                            )
                        )
                    }
                }
            }
        } else {
            for (tr in fallbackTrace) {
                steps.add(
                    AppleProcessStep(
                        tool = tr.optString("tool", "tool"),
                        args = tr.optJSONObject("arguments"),
                        result = tr.optJSONObject("result"),
                        status = tr.optString("status", "done"),
                        durationMs = tr.optLong("duration_ms", 0L),
                        contextNote = tr.optString("step_note", ""),
                    )
                )
            }
        }
        val body = if (proseSegs.isNotEmpty()) proseSegs.joinToString("\n\n") else stripResidualControlTags(fallbackText)
        body to steps
    }

    var elapsedSec by remember(cardKey) { mutableLongStateOf(0L) }
    LaunchedEffect(isLive, streamStartedAt, lifecycleStarted, powerSave) {
        if (isLive && streamStartedAt > 0L && lifecycleStarted) {
            val tickMs = if (powerSave) 1000L else 500L
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - streamStartedAt) / 1000L).coerceAtLeast(0L)
                kotlinx.coroutines.delay(tickMs)
            }
        }
    }

    val pulseAlpha = remember(cardKey) { Animatable(1f) }
    LaunchedEffect(isLive, reduceMotion, powerSave, lifecycleStarted) {
        if (isLive && !reduceMotion && !powerSave && lifecycleStarted) {
            while (true) {
                pulseAlpha.animateTo(0.45f, tween(780, easing = FastOutSlowInEasing))
                pulseAlpha.animateTo(1f, tween(780, easing = FastOutSlowInEasing))
            }
        } else {
            pulseAlpha.snapTo(1f)
        }
    }

    val hasProcess = cleanThought.isNotBlank() || processSteps.isNotEmpty() || isLive
    val stateKey = remember(cardKey, turnId) { if (turnId.isNotBlank()) "turn_$turnId" else "card_$cardKey" }
    var expanded by rememberSaveable("proc_$stateKey") {
        mutableStateOf(
            if (turnId.isNotBlank()) (model.liveProcessExpandedByBot[turnId] ?: false) else false
        )
    }
    LaunchedEffect(turnId) {
        if (turnId.isNotBlank()) {
            val saved = model.liveProcessExpandedByBot[turnId]
            if (saved != null && saved != expanded) expanded = saved
        }
    }
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = if (reduceMotion) snap() else iosGentleSpring(),
        label = "proc_chev"
    )
    val totalDurMs = remember(processSteps) { processSteps.sumOf { it.durationMs } }
    val hasAnyErr = remember(processSteps) {
        processSteps.any { it.status == "error" || it.result?.has("error") == true || it.result?.optBoolean("ok", true) == false }
    }
    val runningStep = remember(processSteps, isLive) {
        if (!isLive) null else processSteps.lastOrNull { it.status == "running" } ?: processSteps.lastOrNull()
    }
    val recallStep = remember(processSteps) { processSteps.firstOrNull { it.tool == "vector_recall" } }
    val recallCount = remember(recallStep) {
        recallStep?.result?.optJSONArray("items")?.length()
            ?: recallStep?.result?.optInt("count", 0)
            ?: 0
    }
    val actionSteps = remember(processSteps) { processSteps.filterNot { it.tool == "vector_recall" } }

    val capsuleSummary = remember(isLive, elapsedSec, cleanThought, processSteps, runningStep, totalDurMs, recallCount, actionSteps) {
        if (isLive) {
            when {
                runningStep != null && runningStep.tool != "vector_recall" -> {
                    val act = humanizeToolName(runningStep.tool, runningStep.args).take(10)
                    if (actionSteps.size > 1) "$act · #${actionSteps.size}" else act
                }
                recallCount > 0 -> if (elapsedSec > 0) "思考中 ${elapsedSec}s · 召回 $recallCount" else "思考中 · 召回 $recallCount"
                else -> if (elapsedSec > 0) "思考中 · ${elapsedSec}s" else "思考中…"
            }
        } else {
            val parts = ArrayList<String>()
            val durStr = if (totalDurMs >= 1000L) String.format(java.util.Locale.US, " %.1fs", totalDurMs / 1000.0) else ""
            if (cleanThought.isNotBlank()) parts.add("已思考$durStr")
            if (recallCount > 0) parts.add("召回 $recallCount 条")
            if (actionSteps.isNotEmpty()) {
                parts.add(if (actionSteps.size == 1) humanizeToolName(actionSteps.last().tool, actionSteps.last().args).take(8) else "${actionSteps.size} 步工具")
            }
            if (parts.isEmpty()) "已思考" else parts.joinToString(" · ")
        }
    }

    val isSingleThoughtOnly = cleanThought.isNotBlank() && processSteps.isEmpty()

    Column(
        Modifier.fillMaxWidth()
            .animateContentSize(animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.84f, stiffness = 360f)),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 1. Standalone Floating Borderless Compact Process Capsule ABOVE the AI prose bubble
        // Strictly capped max width so it NEVER stretches equal to the prose bubble width, with fluid island resize!
        if (hasProcess) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.widthIn(max = 216.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (c.isDark) c.surface else c.fill.copy(alpha = 0.72f))
                        .animateContentSize(animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.86f, stiffness = 340f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            expanded = !expanded
                            if (turnId.isNotBlank()) {
                                if (model.liveProcessExpandedByBot.size > 100) {
                                    model.liveProcessExpandedByBot.clear()
                                }
                                model.liveProcessExpandedByBot[turnId] = expanded
                            }
                        }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        "›",
                        Modifier.graphicsLayer {
                            rotationZ = chevronRot
                            if (isLive) alpha = pulseAlpha.value
                        },
                        color = if (hasAnyErr) c.warn else c.muted,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        capsuleSummary,
                        modifier = Modifier.graphicsLayer { if (isLive) alpha = pulseAlpha.value },
                        color = if (hasAnyErr) c.warn else if (isLive) c.ink.copy(alpha = 0.84f) else c.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }

                AnimatedVisibility(
                    visible = expanded,
                    enter = if (reduceMotion) fadeIn(tween(110)) else expandVertically(iosFluidSpring()) + fadeIn(tween(150)),
                    exit = if (reduceMotion) fadeOut(tween(90)) else shrinkVertically(iosGentleSpring()) + fadeOut(tween(100))
                ) {
                    if (isSingleThoughtOnly) {
                        // Zero nested double-accordion: 1 tap expands thinking prose directly!
                        Box(
                            Modifier.fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (c.isDark) c.surface else c.fill.copy(alpha = 0.62f))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                cleanThought,
                                color = c.muted,
                                fontSize = 12.5.sp,
                                lineHeight = 19.sp
                            )
                        }
                    } else {
                        // Parallel independent collapsible rows: [Thinking], [Vector Recall · N], [Each Tool]
                        Column(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (cleanThought.isNotBlank()) {
                                var thoughtOpen by rememberSaveable("th_$stateKey") { mutableStateOf(false) }
                                val thChev by animateFloatAsState(
                                    targetValue = if (thoughtOpen) 90f else 0f,
                                    animationSpec = if (reduceMotion) snap() else iosGentleSpring(),
                                    label = "th_chev"
                                )
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(13.dp))
                                        .background(if (c.isDark) c.surface else c.fill.copy(alpha = 0.62f))
                                        .padding(horizontal = 11.dp, vertical = 4.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .heightIn(min = 34.dp)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null
                                            ) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                thoughtOpen = !thoughtOpen
                                            },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        Text("›", Modifier.graphicsLayer { rotationZ = thChev }, color = c.faint, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "思考过程（${cleanThought.length} 字）",
                                            Modifier.weight(1f),
                                            color = c.ink.copy(alpha = 0.84f),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    AnimatedVisibility(
                                        visible = thoughtOpen,
                                        enter = if (reduceMotion) fadeIn(tween(110)) else expandVertically(iosFluidSpring()) + fadeIn(tween(140)),
                                        exit = if (reduceMotion) fadeOut(tween(90)) else shrinkVertically(iosGentleSpring()) + fadeOut(tween(100))
                                    ) {
                                        Text(
                                            cleanThought,
                                            Modifier.padding(top = 4.dp, bottom = 7.dp),
                                            color = c.muted,
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp
                                        )
                                    }
                                }
                            }

                            processSteps.forEachIndexed { idx, step ->
                                var stepOpen by rememberSaveable("st_${cardKey}_$idx") { mutableStateOf(false) }
                                val stChev by animateFloatAsState(
                                    targetValue = if (stepOpen) 90f else 0f,
                                    animationSpec = if (reduceMotion) snap() else iosGentleSpring(),
                                    label = "st_chev_$idx"
                                )
                                val isVecRecall = step.tool == "vector_recall"
                                val stErr = step.status == "error" || step.result?.has("error") == true || step.result?.optBoolean("ok", true) == false
                                val stRun = step.status == "running"
                                val durLbl = when {
                                    stRun -> "进行中"
                                    step.durationMs >= 1000L -> String.format(java.util.Locale.US, "%.1fs", step.durationMs / 1000.0)
                                    step.durationMs > 0L -> "${step.durationMs}ms"
                                    else -> ""
                                }
                                val recallItems = remember(step.tool, step.result) {
                                    val r = step.result ?: return@remember emptyList<String>()
                                    val arr = r.optJSONArray("items") ?: r.optJSONArray("facts") ?: r.optJSONArray("results") ?: r.optJSONArray("hits")
                                    if (arr == null || arr.length() == 0) emptyList()
                                    else (0 until arr.length().coerceAtMost(8)).mapNotNull { i ->
                                        val o = arr.optJSONObject(i)
                                        if (o != null) {
                                            val badge = o.optString("badge").trim()
                                            val head = o.optString("entity").ifBlank { o.optString("title") }.ifBlank { o.optString("path") }
                                            val attr = o.optString("attr")
                                            val body = o.optString("value").ifBlank { o.optString("body") }.ifBlank { o.optString("text") }.ifBlank { o.optString("summary") }
                                            val tagPfx = if (badge.isNotBlank()) "[$badge] " else ""
                                            val left = if (attr.isNotBlank()) "$tagPfx$head · $attr" else "$tagPfx$head"
                                            listOf(left.trim(), body.take(160)).filter { it.isNotBlank() }.joinToString("：")
                                        } else arr.optString(i).take(160)
                                    }.filter { it.isNotBlank() }
                                }
                                val stepLabel = remember(step.tool, step.args, recallItems, isVecRecall) {
                                    if (isVecRecall) {
                                        if (recallItems.isNotEmpty()) "向量召回 · ${recallItems.size} 条记忆" else "向量召回"
                                    } else {
                                        val base = humanizeToolName(step.tool, step.args)
                                        if (recallItems.isNotEmpty()) "$base · ${recallItems.size} 条" else base
                                    }
                                }
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(13.dp))
                                        .background(if (c.isDark) c.surface else c.fill.copy(alpha = 0.62f))
                                        .padding(horizontal = 11.dp, vertical = 3.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 34.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            Modifier.weight(1f)
                                                .heightIn(min = 34.dp)
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null
                                                ) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    stepOpen = !stepOpen
                                                }
                                                .padding(vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                                        ) {
                                            Text("›", Modifier.graphicsLayer { rotationZ = stChev }, color = c.faint, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                            Box(
                                                Modifier.size(5.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        when {
                                                            stRun -> c.accent
                                                            stErr -> c.warn
                                                            else -> c.green
                                                        }
                                                    )
                                            )
                                            Text(
                                                stepLabel,
                                                Modifier.weight(1f),
                                                color = if (stErr) c.warn else c.ink.copy(alpha = 0.86f),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (durLbl.isNotEmpty()) {
                                                Text(
                                                    durLbl,
                                                    color = if (stRun) c.accent else c.faint,
                                                    fontSize = 11.sp,
                                                    style = TextStyle(fontFeatureSettings = "tnum")
                                                )
                                            }
                                        }
                                        if (step.tool == "cloud_desktop" || step.tool == "cloud" || step.tool == "cloud_computer") {
                                            Box(
                                                Modifier.heightIn(min = 28.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(c.fill)
                                                    .iosPressScale(0.95f) { model.openCloudDesktop() }
                                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("云电脑 ›", color = c.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                        if (step.tool == "subtask" || step.tool == "run_subtask") {
                                            val subTaskId = step.result?.optString("task_id", "").orEmpty()
                                                .ifBlank { step.args?.optString("task_id", "").orEmpty() }
                                            val liveSub = model.ui.subtasks.firstOrNull { it.taskId == subTaskId && subTaskId.isNotBlank() }
                                            val subTitle = liveSub?.title
                                                ?: step.result?.optString("title", "").orEmpty()
                                                .ifBlank { step.args?.optString("title", "").orEmpty() }
                                                .ifBlank { "子任务" }
                                            val subStatusTag = when (liveSub?.status) {
                                                "running" -> if (liveSub.stageTotal > 0) "${liveSub.stageIdx}/${liveSub.stageTotal}" else "进行中"
                                                "completed" -> "已完成"
                                                "failed" -> "出错"
                                                "cancelled" -> "已取消"
                                                else -> "查看"
                                            }
                                            Box(
                                                Modifier.heightIn(min = 28.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(if (liveSub?.status == "failed") c.warn.copy(alpha = 0.16f) else c.fill)
                                                    .iosPressScale(0.95f) { model.openSubtaskPanel(subTaskId) }
                                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    "${subTitle.take(10)} · $subStatusTag ›",
                                                    color = if (liveSub?.status == "failed") c.warn else c.ink,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    AnimatedVisibility(
                                        visible = stepOpen,
                                        enter = if (reduceMotion) fadeIn(tween(110)) else expandVertically(iosFluidSpring()) + fadeIn(tween(140)),
                                        exit = if (reduceMotion) fadeOut(tween(90)) else shrinkVertically(iosGentleSpring()) + fadeOut(tween(100))
                                    ) {
                                        val argsStr = step.args?.toString()?.take(1200).orEmpty()
                                        val resStr = step.result?.toString()?.take(1800).orEmpty()
                                        Column(
                                            Modifier.fillMaxWidth().padding(start = 12.dp, top = 3.dp, bottom = 7.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            if (recallItems.isNotEmpty()) {
                                                recallItems.forEachIndexed { rIdx, rLine ->
                                                    Text(
                                                        "${rIdx + 1}. $rLine",
                                                        color = c.muted,
                                                        fontSize = 11.5.sp,
                                                        lineHeight = 17.sp
                                                    )
                                                }
                                            }
                                            if (!isVecRecall && argsStr.isNotBlank() && argsStr != "{}") {
                                                Text("输入：$argsStr", color = c.faint, fontSize = 11.sp, lineHeight = 15.5.sp)
                                            }
                                            if (recallItems.isEmpty() && resStr.isNotBlank() && resStr != "{}") {
                                                Text(
                                                    "输出：$resStr",
                                                    color = if (stErr) c.warn else c.faint,
                                                    fontSize = 11.sp,
                                                    lineHeight = 15.5.sp,
                                                    maxLines = 18,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Pure Borderless Solid Apple-HIG Assistant Prose Bubble
        val showProseBubble = pureProse.isNotBlank() || headerContent != null || footerContent != null || isError
        if (showProseBubble) {
            val clickableMod = if (onDoubleClick != null || onLongClick != null) {
                Modifier.combinedClickable(
                    onClick = {},
                    onDoubleClick = onDoubleClick,
                    onLongClick = onLongClick
                )
            } else Modifier
            Column(
                Modifier.clip(bubbleShape)
                    .background(effectiveBg)
                    .then(clickableMod)
                    .padding(horizontal = 15.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                headerContent?.invoke()
                if (pureProse.isNotBlank()) {
                    MarkdownText(
                        remember(pureProse) { nativeWikiMarkdown(pureProse) },
                        TextStyle(color = if (isError) c.warn else c.ink, fontSize = 15.5.sp, lineHeight = 23.sp),
                        streaming = isLive,
                        onOpenUri = model::openLink
                    )
                }
                footerContent?.invoke()
            }
        }
    }
}
