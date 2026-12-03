package dev.bubuki.proactive

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * [Module] PulseSettingsSubPages
 * [Responsibility]
 * Modular `@Composable` sub-pages extracted out of `NativeSettingsPanel`'s `AnimatedContent` lambda
 * so each settings section compiles into a compact DEX method and never trips ART's giant-method
 * wide-register `VerifyError` on Android devices.
 */

@Composable
internal fun SettingsRootCategoriesPage(
    model: NativePulseModel,
    phoneState: RootPhoneState,
    onOpenSubPage: (String) -> Unit,
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("工作台与工具", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface)) {
            var vaultRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            var cloudRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            var schedRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            var newBotRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            Box(Modifier.onGloballyPositioned { vaultRect = it.boundsInRoot() }) {
                SettingsCategoryRow(
                    icon = "vault",
                    title = "向量记忆空间",
                    subtitle = if (s.memoryNeedsAttention && s.memoryUnvectorizedCount > 0)
                        "尚有 ${s.memoryUnvectorizedCount} 条记忆待同步向量"
                    else "长期事实、语义星图与记忆金库",
                    value = if (s.memoryNeedsAttention) "" else if (s.pinnedMemories.isNotEmpty()) "${s.pinnedMemories.size} 置顶" else ""
                ) { model.sourceCardBounds = vaultRect; model.openVault() }
                if (s.memoryNeedsAttention) {
                    Box(
                        Modifier.align(Alignment.CenterEnd)
                            .padding(end = 36.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF59E0B)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("!", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line.copy(alpha = 0.5f), thickness = 0.5.dp)
            Box(Modifier.onGloballyPositioned { cloudRect = it.boundsInRoot() }) {
                SettingsCategoryRow(
                    icon = "cloud",
                    title = "24/7 云电脑",
                    subtitle = "远程桌面与公网快读浏览环境",
                    value = when {
                        !s.online -> "未连接"
                        s.computerBot != null -> "运行中"
                        else -> "待配置"
                    }
                ) { model.sourceCardBounds = cloudRect; model.openCloudDesktop() }
            }
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line.copy(alpha = 0.5f), thickness = 0.5.dp)
            Box(Modifier.onGloballyPositioned { schedRect = it.boundsInRoot() }) {
                SettingsCategoryRow(
                    icon = "clock",
                    title = "定时与日程",
                    subtitle = "闹钟提醒与周期巡检例程",
                    value = if (s.routineCount > 0) "${s.routineCount} 项" else ""
                ) { model.sourceCardBounds = schedRect; model.openSchedules() }
            }
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line.copy(alpha = 0.5f), thickness = 0.5.dp)
            Box(Modifier.onGloballyPositioned { newBotRect = it.boundsInRoot() }) {
                SettingsCategoryRow(
                    icon = "plus",
                    title = "新建助手",
                    subtitle = "创建自定义角色、形状与颜色",
                    value = "${s.bots.size} 位"
                ) { model.sourceCardBounds = newBotRect; model.openBotEditor(null) }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("连接与模型", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface)) {
            SettingsCategoryRow(
                icon = "cloud",
                title = "模型与接口",
                subtitle = "服务器、主模型、辅助模型与备用切换",
                value = s.defaultModel.ifBlank { if (s.hasApiKey) "已配置" else "待配置" }
            ) { onOpenSubPage("api") }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("运行与记忆", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface)) {
            SettingsCategoryRow(
                icon = "vault",
                title = "记忆与缓存",
                subtitle = "上下文上限、缓存保活、向量模型与记忆整理",
                value = if (s.cacheKeepaliveEnabled) "${s.idleCompactMinutes}m" else "标准"
            ) { onOpenSubPage("memory") }
            HorizontalDivider(Modifier.padding(start = 54.dp), color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)
            SettingsCategoryRow(
                icon = "screen",
                title = "手机虚拟屏",
                subtitle = "Root / Shizuku / 无线 ADB 权限",
                value = if (phoneState.privileged || phoneState.root) "已就绪" else "待授权"
            ) { onOpenSubPage("phone") }
            HorizontalDivider(Modifier.padding(start = 54.dp), color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)
            SettingsCategoryRow(
                icon = "bell",
                title = "主动任务与通知",
                subtitle = "巡检间隔、后台保活与分级通知",
                value = if (s.curiosityEnabledGlobal) "${s.curiosityMinutes}m" else "已关闭"
            ) { onOpenSubPage("rhythm") }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("系统", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface)) {
            SettingsCategoryRow(
                icon = "moon",
                title = "外观与省电",
                subtitle = "主题、动效与省电",
                value = if (s.powerSave) "省电" else if (s.appearance == "light") "浅色" else "深色"
            ) { onOpenSubPage("appearance") }
            HorizontalDivider(Modifier.padding(start = 54.dp), color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)
            SettingsCategoryRow(
                icon = "spark",
                title = "软件更新",
                subtitle = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                value = when { s.checkingUpdate -> "检查中"; !s.updateChecked -> "检查更新"; s.updateAvailable -> "有更新"; else -> "最新" }
            ) { onOpenSubPage("update") }
        }
    }
}

@Composable
internal fun SettingsApiSubPage(
    model: NativePulseModel,
    modelFilter: String,
    workerModelFilter: String,
    onModelFilterChange: (String) -> Unit,
    onWorkerModelFilterChange: (String) -> Unit,
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("1. 服务器连接", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        PulseInputField(
            label = "Server URL",
            value = s.serverUrl,
            placeholder = "https://your-server-ip/proactive-agent",
            onChange = { model.updateSettingsField(serverUrl = it) })
        PulseInputField(
            label = "设备配对码 (Device Token)",
            value = s.deviceTokenInput,
            placeholder = "粘贴你的 device-token",
            onChange = { model.updateSettingsField(deviceTokenInput = it) })
        if (s.connectionTestMsg.isNotBlank()) {
            Text(
                s.connectionTestMsg,
                color = when (s.connectionTestOk) {
                    true -> c.green
                    false -> Color(0xFFFF453A)
                    null -> c.accent
                },
                fontSize = 12.sp
            )
        }
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accent)
                .iosPressScale(0.97f, enabled = !s.testingConnection) {
                    focus.clearFocus()
                    model.connectServer(s.serverUrl, s.deviceTokenInput)
                }
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (s.testingConnection) "正在连接中枢服务器…" else "保存并连接服务器",
                color = c.userInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold)
        }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("2. 主模型接口 (OpenAI 兼容)", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        PulseInputField(
            label = "API Base URL（不含 /chat/completions）",
            value = s.apiBaseUrl,
            placeholder = "https://api.openai.com/v1",
            onChange = { model.updateSettingsField(apiBaseUrl = it) })
        PulseInputField(
            label = if (s.hasApiKey && s.apiKeyInput.isBlank()) "API Key（云端已保存，留空保持不变）" else "API Key",
            value = s.apiKeyInput,
            placeholder = if (s.hasApiKey) "sk-...（已保存，如需更换请重新输入）" else "sk-...",
            onChange = { model.updateSettingsField(apiKeyInput = it) })
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accent)
                .iosPressScale(0.97f, enabled = !s.fetchingModels) { focus.clearFocus(); model.fetchModels(false) }
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (s.fetchingModels) "正在请求 /models…" else "获取可用模型列表 (/models)",
                color = c.userInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold)
        }
        PulseInputField(
            label = "全局默认模型",
            value = s.defaultModel,
            placeholder = "填入或从下方选择模型名称",
            onChange = { model.updateSettingsField(defaultModel = it) })
        val resolvedEntries = remember(s.modelEntries, s.availableModels, s.channels) {
            s.modelEntries.ifEmpty { PulseModelEntry.synthesize(s.availableModels, s.channels) }
        }
        if (resolvedEntries.isNotEmpty()) {
            ChannelAwareModelPicker(
                entries = resolvedEntries,
                channels = s.channels,
                selectedValue = s.defaultModel,
                accentColor = c.accent,
                searchQuery = modelFilter,
                showSearchBox = true,
                onSearchChange = onModelFilterChange,
                onSelect = { model.updateSettingsField(defaultModel = it) }
            )
        }
    }
    ApiChannelsSection(model)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("3. 辅助模型（子任务与整理）", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text("用于子任务与记忆整理，留空则使用主模型", color = c.muted, fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.accent)
                    .iosPressScale(0.96f, enabled = !s.fetchingModels) { focus.clearFocus(); model.fetchModels(false) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (s.fetchingModels) "获取中…" else "获取模型列表",
                    color = c.userInk,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (s.workerModel.isNotBlank()) {
                Box(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(c.fill)
                        .iosPressScale(0.96f) { model.updateSettingsField(workerModel = "") }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("跟随主模型", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        PulseInputField(
            label = "辅助模型",
            value = s.workerModel,
            placeholder = "留空则跟随主模型",
            onChange = { model.updateSettingsField(workerModel = it) })
        val workerEntries = remember(s.modelEntries, s.availableModels, s.channels) {
            s.modelEntries.ifEmpty { PulseModelEntry.synthesize(s.availableModels, s.channels) }
        }
        if (workerEntries.isNotEmpty()) {
            ChannelAwareModelPicker(
                entries = workerEntries,
                channels = s.channels,
                selectedValue = s.workerModel,
                accentColor = c.accent,
                searchQuery = workerModelFilter,
                showSearchBox = true,
                onSearchChange = onWorkerModelFilterChange,
                onSelect = { model.updateSettingsField(workerModel = it) }
            )
        }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("启用备用模型自动切换", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (s.fallbackEnabled) "当主模型返回 500/502/429/超时时，自动切换至备用模型"
                    else "已关闭（仅使用主模型，不自动切换备用接口）",
                    color = c.muted,
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = s.fallbackEnabled,
                onCheckedChange = { model.updateSettingsField(fallbackEnabled = it) }
            )
        }
        val fbReduce = rememberReducedMotion()
        AnimatedVisibility(
            visible = s.fallbackEnabled,
            enter = if (fbReduce) fadeIn(tween(110)) else expandVertically(iosFluidSpring()) + fadeIn(tween(150)),
            exit = if (fbReduce) fadeOut(tween(90)) else shrinkVertically(iosGentleSpring()) + fadeOut(tween(110))
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PulseInputField(
                    label = "统一备用模型名称",
                    value = s.fallbackModel,
                    placeholder = "填入备用模型名称",
                    onChange = { model.updateSettingsField(fallbackModel = it) })
                val fbEntries = remember(s.modelEntries, s.availableModels, s.channels) {
                    s.modelEntries.ifEmpty { PulseModelEntry.synthesize(s.availableModels, s.channels) }
                }
                if (fbEntries.isNotEmpty()) {
                    Text("点选设为统一备用模型：", color = c.muted, fontSize = 11.5.sp)
                    ChannelAwareModelPicker(
                        entries = fbEntries,
                        channels = s.channels,
                        selectedValue = s.fallbackModel,
                        accentColor = c.green,
                        searchQuery = modelFilter,
                        showSearchBox = false,
                        onSelect = { model.updateSettingsField(fallbackModel = it) }
                    )
                }
                PulseInputField(
                    label = "备用 API Base URL（留空则共用上方主接口）",
                    value = s.fallbackBaseUrl,
                    placeholder = "留空则共用主接口 Base URL",
                    onChange = { model.updateSettingsField(fallbackBaseUrl = it) })
                PulseInputField(
                    label = if (s.hasFallbackApiKey && s.fallbackApiKeyInput.isBlank()) "备用 API Key（云端已保存，留空保持不变）" else "备用 API Key（留空则共用主 Key）",
                    value = s.fallbackApiKeyInput,
                    placeholder = "sk-...（留空则共用主 API Key）",
                    onChange = { model.updateSettingsField(fallbackApiKeyInput = it) })
            }
        }
    }
}

@Composable
internal fun SettingsPhoneSubPage(model: NativePulseModel, phoneState: RootPhoneState) {
    val c = LocalPulsePalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("手机独立虚拟屏与权限状态", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                val ready = phoneState.privileged || phoneState.root
                Text(
                    if (ready) {
                        when (phoneState.privilegeMode) {
                            "shizuku" -> "Shizuku 独立虚拟屏已就绪 (uid ${phoneState.uid})"
                            "wireless_adb" -> "无线 ADB 独立虚拟屏已就绪 (uid ${phoneState.uid})"
                            else -> "Root 后台独立虚拟屏已就绪 (uid 0)"
                        }
                    } else "支持免 Root Shizuku / 无线 ADB (uid 2000) 或 Root 启用后台独立虚拟屏",
                    color = if (ready) c.green else c.muted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium)
            }
            val readyTag = phoneState.privileged || phoneState.root
            Text(
                if (readyTag) "已连接" else "待连接",
                color = if (readyTag) c.green else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val btnReady = phoneState.privileged || phoneState.root
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (btnReady) c.fill else c.accent)
                    .iosPressScale(0.96f) { model.connectRootVirtualDisplay() }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    when {
                        !btnReady -> "连接虚拟屏权限"
                        phoneState.privilegeMode == "shizuku" -> "Shizuku 已就绪"
                        phoneState.privilegeMode == "wireless_adb" -> "无线 ADB 已就绪"
                        else -> "Root 已授权"
                    },
                    color = if (btnReady) c.green else c.userInk,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold)
            }
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.fill)
                    .iosPressScale(0.96f) { model.launchFloatingVirtualDisplay() }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (phoneState.displayCreated) "展开虚拟屏小窗" else "启动虚拟屏工作区",
                    color = c.ink,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium)
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("免 Root 辅助与通知权限", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        val a11yOk = PulseAccessibilityService.isConnected()
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(c.fill)
                .iosPressScale(0.97f) { model.openAccessibilitySettings() }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text("无障碍服务（读取节点 @eN）", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("免 Root 识别界面控件、按钮文本与输入框位置", color = c.muted, fontSize = 11.5.sp)
            }
            Text(
                if (a11yOk) "已开启" else "去开启",
                color = if (a11yOk) c.green else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        val notifListenerOk = AgentNotificationListener.isConnected()
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(c.fill)
                .iosPressScale(0.97f) {
                    runCatching {
                        model.activity.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text("通知使用权（读验证码 / 夜间值守代回）", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("允许读取系统通知与静默快捷回复，无 Root 也可用", color = c.muted, fontSize = 11.5.sp)
            }
            Text(
                if (notifListenerOk) "已开启" else "去开启",
                color = if (notifListenerOk) c.green else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
    ShizukuSettingsCard(model)
    WirelessAdbSettingsCard(model)
}

@Composable
internal fun SettingsMemorySubPage(model: NativePulseModel) {
    val s = model.ui
    val c = LocalPulsePalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("上下文与缓存", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        val curSettingCompact = (s.autoCompactTokens.toIntOrNull() ?: 200000).coerceIn(8000, 1000000)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("上下文窗口上限 / 自动压缩阈值", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                "${model.formatTokenCount(curSettingCompact)} Tokens",
                color = c.accent,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
        }
        Slider(
            value = curSettingCompact.coerceIn(16000, 200000).toFloat(),
            onValueChange = { v ->
                val stepped = ((v / 4000f).roundToInt() * 4000).coerceIn(16000, 200000)
                model.updateSettingsField(autoCompactTokens = stepped.toString())
            },
            onValueChangeFinished = {
                val finalTok = (s.autoCompactTokens.toIntOrNull() ?: 200000).coerceIn(8000, 1000000)
                model.applyContextWindowTokens(finalTok)
            },
            valueRange = 16000f..200000f,
            colors = SliderDefaults.colors(
                thumbColor = c.accent,
                activeTrackColor = c.accent,
                inactiveTrackColor = c.fill
            )
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf(16000 to "16K", 32000 to "32K", 64000 to "64K", 100000 to "100K", 120000 to "120K", 200000 to "200K").forEach { (tokInt, label) ->
                val selected = curSettingCompact == tokInt
                Text(
                    label,
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) c.accent else c.fill)
                        .iosPressScale(0.95f) { model.applyContextWindowTokens(tokInt) }
                        .padding(vertical = 7.dp),
                    color = if (selected) c.userInk else c.ink,
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }
        }
        PulseInputField(
            label = "自定义上下文窗口（Tokens，8000-1000000）",
            value = s.autoCompactTokens,
            placeholder = "200000",
            onChange = { model.updateSettingsField(autoCompactTokens = it.filter { ch -> ch.isDigit() }) })
        HorizontalDivider(color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("缓存保活与空闲压缩", color = c.ink, fontSize = 14.sp)
                Text("上下文 ≥ 40K 时短暂保活，空闲到点压缩后停止", color = c.muted, fontSize = 11.5.sp)
            }
            Switch(checked = s.cacheKeepaliveEnabled, onCheckedChange = { model.updateSettingsField(cacheKeepaliveEnabled = it) })
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Box(Modifier.weight(1f)) {
                PulseInputField(
                    label = "保活次数(0-5)",
                    value = s.cacheKeepaliveMaxPings,
                    placeholder = "1",
                    onChange = { model.updateSettingsField(cacheKeepaliveMaxPings = it.filter { ch -> ch.isDigit() }) })
            }
            Box(Modifier.weight(1f)) {
                PulseInputField(
                    label = "保活间隔(秒)",
                    value = s.cacheKeepaliveIntervalSec,
                    placeholder = "260",
                    onChange = { model.updateSettingsField(cacheKeepaliveIntervalSec = it.filter { ch -> ch.isDigit() }) })
            }
            Box(Modifier.weight(1f)) {
                PulseInputField(
                    label = "空闲压缩(分)",
                    value = s.idleCompactMinutes,
                    placeholder = "9",
                    onChange = { model.updateSettingsField(idleCompactMinutes = it.filter { ch -> ch.isDigit() }) })
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("记忆与向量检索", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (s.memoryNeedsAttention) {
                Box(
                    Modifier.size(20.dp).clip(CircleShape).background(Color(0xFFF59E0B)),
                    contentAlignment = Alignment.Center
                ) {
                    Text("!", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text("本地模型闲置 5 分钟自动卸载归 0MB；AI 亦可通过 admin 工具调控", color = c.muted, fontSize = 12.sp)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                listOf(
                    "local_gte_multilingual_base" to "mGTE 8K (推荐)",
                    "local_dmeta_zh_small" to "Dmeta 1C1G",
                    "local_gte_base_zh" to "BGE-Base"
                ),
                listOf(
                    "local_gte_small_zh" to "GTE-Small",
                    "api" to "API (0MB)",
                    "off" to "关闭"
                )
            ).forEach { rowItems ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowItems.forEach { (tierId, lbl) ->
                        val sel = s.embeddingTier == tierId
                        Text(
                            lbl,
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (sel) c.accent else c.fill)
                                .iosPressScale(0.95f) { model.updateSettingsField(embeddingTier = tierId) }
                                .padding(vertical = 8.dp),
                            color = if (sel) c.userInk else c.ink,
                            fontSize = 11.5.sp,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
        Text(
            when (s.embeddingTier) {
                "off" -> "仅使用查表与全文检索（0 MB）"
                "local_gte_multilingual_base" -> "gte-multilingual-base INT8 · ~360 MB · 8192 长文 · 中英代码全能（2G+ 推荐）"
                "local_dmeta_zh_small" -> "Dmeta-zh-small INT8 · ~170 MB · 1024 上下文（1H1G 小鸡首选）"
                "local_gte_base_zh" -> "bge-base-zh-v1.5 INT8 · ~240 MB · 纯中文高精"
                "api" -> "外接 /v1/embeddings（推荐 Qwen3-Embedding / bge-m3 · 本地 0 MB）"
                else -> "gte-small-zh INT8 · ~105 MB · 轻量兼容"
            },
            color = c.muted,
            fontSize = 11.5.sp
        )
        PulseInputField(
            label = "闲置记忆提炼等待 (分钟，默认 8 分，错开 9 分热压缩)",
            value = s.sleepConsolidateIdleMinutes,
            placeholder = "8",
            onChange = { model.updateSettingsField(sleepConsolidateIdleMinutes = it.filter { ch -> ch.isDigit() }) }
        )
        var syncingVecs by remember { mutableStateOf(false) }
        var vecSyncNote by remember { mutableStateOf("") }
        val settingsScope = rememberCoroutineScope()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (s.memoryNeedsAttention) Color(0xFFF59E0B).copy(alpha = 0.16f) else c.fill)
                    .iosPressScale(0.97f) {
                        if (syncingVecs) return@iosPressScale
                        syncingVecs = true
                        vecSyncNote = "正在下载/同步全量向量…"
                        settingsScope.launch {
                            val r = model.triggerReindexVectorsNow()
                            syncingVecs = false
                            vecSyncNote = if (r?.optBoolean("ok", false) == true) {
                                "已完成全量向量同步（新增 ${r.optInt("indexed_total", 0)} 条）"
                            } else {
                                r?.optString("error")?.ifBlank { "同步失败" } ?: "同步失败"
                            }
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (syncingVecs) "同步中…" else "一键同步向量",
                    color = if (s.memoryNeedsAttention) Color(0xFFD97706) else c.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.fill)
                    .iosPressScale(0.97f) { if (!s.reorganizingMemory) model.triggerMemoryReorganize() }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (s.reorganizingMemory) "整理中…" else "深度整理记忆",
                    color = if (s.reorganizingMemory) c.muted else c.ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        if (vecSyncNote.isNotBlank()) {
            Text(vecSyncNote, color = c.accent, fontSize = 11.5.sp)
        }
        if (s.memoryReorgNotice.isNotBlank()) {
            Text(s.memoryReorgNotice, color = c.muted, fontSize = 11.5.sp)
        }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("主页活体互动与衣柜", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("主页真实 AI 微回应 (0-think)", color = c.ink, fontSize = 14.sp)
                Text("摸头/戳一戳触发人设短句与聊天留痕（7天防复读）", color = c.muted, fontSize = 11.5.sp)
            }
            Switch(checked = s.homeReactEnabled, onCheckedChange = { model.updateSettingsField(homeReactEnabled = it) })
        }
        if (s.homeReactEnabled) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("worker" to "辅助模型（极速省额度）", "main" to "当前主模型").forEach { (modeKey, lbl) ->
                    val sel = s.homeReactModelMode == modeKey
                    Text(
                        lbl,
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (sel) c.accent else c.fill)
                            .iosPressScale(0.95f) { model.updateSettingsField(homeReactModelMode = modeKey) }
                            .padding(vertical = 8.dp),
                        color = if (sel) c.userInk else c.ink,
                        fontSize = 12.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        Text("提示：长按主页 Bot 头像即可打开矢量衣柜与查看 ✦ 余额", color = c.muted, fontSize = 11.5.sp)
    }
}

@Composable
internal fun SettingsRhythmSubPage(model: NativePulseModel, phoneState: RootPhoneState) {
    val s = model.ui
    val c = LocalPulsePalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("主动巡检与后台通知", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("启用后台主动巡检", color = c.ink, fontSize = 14.5.sp)
                Text("闲置时按间隔执行已启用的助手巡检", color = c.muted, fontSize = 11.5.sp)
            }
            Switch(checked = s.curiosityEnabledGlobal, onCheckedChange = { model.updateSettingsField(curiosityEnabled = it) })
        }
        PulseInputField(
            label = "巡检间隔（分钟，5-1440）",
            value = s.curiosityMinutes,
            placeholder = "30",
            onChange = { model.updateSettingsField(curiosityMinutes = it.filter { ch -> ch.isDigit() }) })
        HorizontalDivider(color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("手机后台常驻接收通知", color = c.ink, fontSize = 14.5.sp)
                Text("保持加密 WebSocket 实时连接，支持后台虚拟屏操作与提醒", color = c.muted, fontSize = 11.5.sp)
            }
            Switch(checked = s.backgroundService, onCheckedChange = { model.updateSettingsField(backgroundService = it) })
        }
        HorizontalDivider(color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)
        val notifyOk = phoneState.notifications && phoneState.overlay
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(c.fill)
                .iosPressScale(0.97f) { model.openUnifiedNotificationSettings() }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("分级通知（弱通知栏 · 强悬浮窗）", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("弱通知走通知栏，强通知直接在手机桌面弹悬浮窗", color = c.muted, fontSize = 11.5.sp)
            }
            Text(
                when {
                    notifyOk -> "已开启"
                    phoneState.notifications -> "待开悬浮窗"
                    else -> "去开启"
                },
                color = if (notifyOk) c.green else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        val listenerConnected = AgentNotificationListener.isConnected()
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(c.fill)
                .iosPressScale(0.97f) {
                    runCatching {
                        model.activity.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("通知使用权（监听通知 / 静默代回）", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("开启后可读取验证码并支持夜间值守自动代回", color = c.muted, fontSize = 11.5.sp)
            }
            Text(
                if (listenerConnected) "已开启" else "去开启",
                color = if (listenerConnected) c.green else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
internal fun SettingsUpdateSubPage(model: NativePulseModel) {
    val s = model.ui
    val c = LocalPulsePalette.current
    LaunchedEffect(Unit) { if (!s.updateChecked && !s.checkingUpdate) model.checkForUpdates(silent = true) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("版本与软件更新", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    buildString {
                        append("当前版本 v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
                        if (s.updateChecked && s.latestReleaseVersion.isNotBlank()) {
                            append(" · 云端最新 v${s.latestReleaseVersion}")
                            if (s.expectedApkSize > 0L) append(" (${String.format(java.util.Locale.US, "%.1f", s.expectedApkSize / 1048576.0)} MB)")
                        } else append(" · 尚未检查云端版本")
                    },
                    color = if (s.updateAvailable) c.green else c.muted,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"))
            }
            Text(
                if (s.checkingUpdate) "检查中…" else "检查更新",
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(c.fill)
                    .iosPressScale(0.95f, enabled = !s.checkingUpdate) { model.checkForUpdates(false) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                color = c.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium)
        }
        if (s.latestReleaseNotes.isNotBlank()) {
            Text(s.latestReleaseNotes, color = c.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (s.updateAvailable) c.green else c.accent)
                .iosPressScale(0.97f, enabled = !s.downloadingApk) { model.downloadLatestApk() }
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                when {
                    s.downloadingApk -> "正在应用内下载更新… ${s.downloadProgress}% (下载完自动安装)"
                    s.updateAvailable -> "发现新版本 v${s.latestReleaseVersion} · 立即下载安装"
                    !s.updateChecked -> "点此检查并下载最新客户端 APK"
                    else -> "重新下载并覆盖安装最新客户端 APK"
                },
                color = if (s.updateAvailable) Color.White else c.userInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"))
        }
    }
}
