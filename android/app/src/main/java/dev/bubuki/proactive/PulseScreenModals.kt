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
 * [Module] PulseScreenModals
 * [Responsibility]
 * 模態設置與 Bot 檔案編輯器領域模塊：負責全局設置面板、首次配對引導向導、API 與備用模型配置、OTA 檢查更新 (NativeSettingsPanel)，
 * 以及 Telegram 風格 Bot 詳情頁、人設指令編輯、上下文緩存統計與記憶釘住管理 (NativeBotEditorPanel)。
 *
 * [Public API]
 * - NativeSettingsPanel(model: NativePulseModel, modifier: Modifier)
 * - NativeBotEditorPanel(model: NativePulseModel, modifier: Modifier)
 */

// --- 1. Native Settings Panel (Responsive Tablet Master-Detail & Clean Mobile 2-Level Navigation) ---
@Composable
internal fun NativeSettingsPanel(model: NativePulseModel, modifier: Modifier) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    val phoneState by RootPhoneHarness.changes.collectAsState()
    var subPage by rememberSaveable { mutableStateOf<String?>(null) }
    var modelFilter by remember { mutableStateOf("") }
    var workerModelFilter by remember { mutableStateOf("") }

    fun titleForPage(page: String?): String = when (page) {
        "server" -> "中枢服务器与配对"
        "api_main" -> "主模型与多渠道"
        "api_routing" -> "辅助与备用模型"
        "permissions" -> "系统权限中心"
        "phone_display" -> "手机虚拟屏控屏"
        "rhythm" -> "主动巡检与后台常驻"
        "memory" -> "上下文与向量记忆"
        "appearance" -> "外观、互动与省电"
        "update" -> "软件更新与关于"
        else -> "设置"
    }

    val saveablePages = setOf("api_main", "api_routing", "memory", "rhythm", "appearance")
    val settingsReduce = rememberReducedMotion()

    @Composable
    fun RenderSubPageContent(page: String) {
        when (page) {
            "server" -> SettingsServerSubPage(model)
            "api_main" -> SettingsApiMainSubPage(
                model = model,
                modelFilter = modelFilter,
                onModelFilterChange = { modelFilter = it },
            )
            "api_routing" -> SettingsApiRoutingSubPage(
                model = model,
                modelFilter = modelFilter,
                workerModelFilter = workerModelFilter,
                onWorkerModelFilterChange = { workerModelFilter = it },
            )
            "permissions" -> SettingsPermissionsSubPage(model, phoneState)
            "phone_display" -> SettingsPhoneDisplaySubPage(model, phoneState)
            "rhythm" -> SettingsRhythmSubPage(model, phoneState)
            "memory" -> SettingsMemorySubPage(model)
            "appearance" -> SettingsAppearanceSubPage(model)
            "update" -> SettingsUpdateSubPage(model)
        }
    }

    BoxWithConstraints(modifier.background(c.bg)) {
        val isMasterDetail = maxWidth >= 680.dp
        val activeDetailPage = if (isMasterDetail) (subPage ?: "server") else subPage
        androidx.activity.compose.BackHandler(enabled = !isMasterDetail && subPage != null) {
            focus.clearFocus()
            subPage = null
        }

        val showSaveBtn = (activeDetailPage in saveablePages) || s.savingSettings
        val headerTitle = if (isMasterDetail) "设置 · ${titleForPage(activeDetailPage)}" else titleForPage(subPage)

        Column(Modifier.fillMaxSize()) {
            Surface(color = c.surface.copy(alpha = 0.96f), tonalElevation = 0.dp) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
                                .iosPressScale(0.95f) {
                                    focus.clearFocus()
                                    if (!isMasterDetail && subPage != null) subPage = null else model.closePanel()
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PulseIcon("back", c.accent, Modifier.size(21.dp))
                            Text(
                                if (!isMasterDetail && subPage != null) "设置" else "返回",
                                color = c.accent,
                                fontSize = 16.sp
                            )
                        }
                        AnimatedContent(
                            targetState = headerTitle,
                            modifier = Modifier.weight(1f),
                            transitionSpec = {
                                if (settingsReduce) fadeIn(tween(110)) togetherWith fadeOut(tween(90))
                                else fadeIn(tween(150)) togetherWith fadeOut(tween(100))
                            },
                            label = "settings_title"
                        ) { titleText ->
                            Text(
                                titleText,
                                Modifier.fillMaxWidth(),
                                color = c.ink,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(Modifier.widthIn(min = 62.dp), contentAlignment = Alignment.CenterEnd) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = showSaveBtn,
                                enter = fadeIn(tween(150)),
                                exit = fadeOut(tween(110))
                            ) {
                                Box(
                                    Modifier.heightIn(min = 38.dp).clip(RoundedCornerShape(14.dp))
                                        .background(c.accent)
                                        .iosPressScale(0.95f, enabled = !s.savingSettings) { focus.clearFocus(); model.saveSettings() }
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        if (s.savingSettings) "同步中…" else "保存",
                                        color = c.userInk,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)
                }
            }

            if (isMasterDetail) {
                val leftScroll = rememberScrollState()
                val rightScroll = rememberScrollState()
                LaunchedEffect(activeDetailPage) { rightScroll.scrollTo(0) }
                Row(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.width(296.dp)
                            .fillMaxHeight()
                            .verticalScroll(leftScroll)
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        SettingsRootCategoriesPage(
                            model = model,
                            phoneState = phoneState,
                            selectedPage = activeDetailPage,
                            onOpenSubPage = { subPage = it }
                        )
                        Spacer(Modifier.height(24.dp))
                    }
                    Box(Modifier.width(0.5.dp).fillMaxHeight().background(c.line))
                    Box(
                        Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Column(
                            Modifier.widthIn(max = 680.dp)
                                .fillMaxWidth()
                                .fillMaxHeight()
                                .verticalScroll(rightScroll)
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            RenderSubPageContent(activeDetailPage ?: "server")
                            Spacer(Modifier.height(28.dp))
                        }
                    }
                }
            } else {
                val settingsScroll = rememberScrollState()
                LaunchedEffect(subPage) { settingsScroll.scrollTo(0) }
                AnimatedContent(
                    targetState = subPage,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = { appSubPageTransitionSpec(goingDeeper = targetState != null, reduceMotion = settingsReduce) },
                    label = "settings_subpage"
                ) { page ->
                    Column(
                        Modifier.fillMaxSize().verticalScroll(settingsScroll).padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (page == null) {
                            SettingsRootCategoriesPage(model, phoneState, null) { subPage = it }
                        } else {
                            RenderSubPageContent(page)
                        }
                        Spacer(Modifier.height(28.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConnectionHealthDialog(model: NativePulseModel, onDismiss: () -> Unit) {
    val c = LocalPulsePalette.current
    val ctx = LocalContext.current
    val phoneSt by RootPhoneHarness.changes.collectAsState()
    val overlayMode by FloatingVirtualDisplay.overlayModeFlow.collectAsState()
    val lifecycleStarted = rememberLifecycleStarted()
    val powerSave = LocalPowerSaveMode.current
    var health by remember { mutableStateOf(AgentForegroundService.currentHealth()) }
    var probing by remember { mutableStateOf(false) }

    LaunchedEffect(lifecycleStarted, powerSave) {
        if (!lifecycleStarted) return@LaunchedEffect
        val intervalMs = if (powerSave) 3000L else 1000L
        while (true) {
            health = AgentForegroundService.currentHealth()
            kotlinx.coroutines.delay(intervalMs)
        }
    }

    val nowMs = System.currentTimeMillis()
    val inboundAgo = if (health.lastInboundMs > 0L) "${((nowMs - health.lastInboundMs) / 1000L).coerceAtLeast(0L)}s 前" else "无记录"
    val rttLabel = if (health.lastPongRttMs >= 0L) "${health.lastPongRttMs} ms" else "未测"
    val phaseOk = health.phase == "CONNECTED"
    val phaseColor = if (phaseOk) Color(0xFF34C759) else Color(0xFFFF9F0A)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.ink,
        textContentColor = c.ink,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(phaseColor))
                Text("连接与虚拟屏实时自检", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("WS 长连状态：${health.phase} (代次 #${health.wsGeneration})", fontSize = 13.5.sp, color = c.ink, style = TextStyle(fontFeatureSettings = "tnum"))
                Text("最近收包：$inboundAgo · 实测 RTT：$rttLabel", fontSize = 13.sp, color = c.muted, style = TextStyle(fontFeatureSettings = "tnum"))
                Text("挂起 RPC 队列：${health.pendingRpcCount} · PC 节点：${if (health.pcOnline) "在线" else "离线"}", fontSize = 13.sp, color = c.muted, style = TextStyle(fontFeatureSettings = "tnum"))
                Text("最近链路说明：${health.lastReason}", fontSize = 12.5.sp, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                HorizontalDivider(color = c.line.copy(alpha = 0.6f), thickness = 0.5.dp)
                Text(
                    "虚拟屏状态：${overlayMode.label}" + if (phoneSt.displayCreated) " · 屏ID ${phoneSt.displayId}" else " · 未创建",
                    fontSize = 13.5.sp,
                    color = c.ink,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
                Text("工作区阶段：${phoneSt.phase.ifBlank { "idle" }} · 权限：${phoneSt.privilegeMode.ifBlank { "none" }}", fontSize = 12.5.sp, color = c.muted)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = !probing,
                    onClick = {
                        probing = true
                        AgentForegroundService.probeConnectionHealth(ctx) { updated ->
                            health = updated
                            probing = false
                        }
                    }
                ) {
                    Text(if (probing) "探测中…" else "探测 RTT", color = c.accent)
                }
                TextButton(
                    onClick = {
                        AgentForegroundService.forceReconnectFromUi(ctx)
                        health = AgentForegroundService.currentHealth()
                    }
                ) {
                    Text("重建长连", color = c.accent)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭", color = c.muted) }
        }
    )
}

// --- 2. Telegram Contact Info Style Bot Profile & Context/Cache Secondary Page ---
