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
 * 重新歸類的模塊化設置分類根頁與 8 個專注二級子頁：
 * - 工作台入口（向量記憶空間、24/7 雲電腦、定時日程、新建助手）
 * - 連接與模型（`server` 中樞連接、`api_main` 主模型與多渠道、`api_routing` 輔助與備用模型）
 * - 設備與權限（`permissions` 系統權限中心、`phone_display` 手機虛擬屏控屏、`rhythm` 主動巡檢與後台常駐）
 * - 記憶與體驗（`memory` 上下文與向量記憶、`appearance` 外觀互動與省電）
 * - 系統（`update` 軟件更新與版本）
 * 每個二級頁獨立為緊湊 `@Composable`，徹底杜絕 ART Giant-Method `VerifyError`。
 */

@Composable
internal fun SettingsRootCategoriesPage(
    model: NativePulseModel,
    phoneState: RootPhoneState,
    selectedPage: String? = null,
    onOpenSubPage: (String) -> Unit,
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val (permSnap, _) = rememberLiveDevicePermissions(model, phoneState)

    // Group 1: Workspace panels
    SettingsGroupSection("工作台") {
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
        SettingsRowDivider()
        Box(Modifier.onGloballyPositioned { cloudRect = it.boundsInRoot() }) {
            SettingsCategoryRow(
                icon = "cloud",
                title = "24/7 云电脑",
                subtitle = "远程云端桌面、浏览器与终端工作区",
                value = when {
                    !s.online -> "未连接"
                    s.computerBot != null -> "运行中"
                    else -> "待配置"
                }
            ) { model.sourceCardBounds = cloudRect; model.openCloudDesktop() }
        }
        SettingsRowDivider()
        Box(Modifier.onGloballyPositioned { schedRect = it.boundsInRoot() }) {
            SettingsCategoryRow(
                icon = "clock",
                title = "定时与日程",
                subtitle = "闹钟提醒与周期巡检例程",
                value = if (s.routineCount > 0) "${s.routineCount} 项" else ""
            ) { model.sourceCardBounds = schedRect; model.openSchedules() }
        }
        SettingsRowDivider()
        Box(Modifier.onGloballyPositioned { newBotRect = it.boundsInRoot() }) {
            SettingsCategoryRow(
                icon = "plus",
                title = "新建助手",
                subtitle = "自定义角色人设、形态与代表色",
                value = "${s.bots.size} 位"
            ) { model.sourceCardBounds = newBotRect; model.openBotEditor(null) }
        }
    }

    // Group 2: Server & AI Models (cleanly separated into 3 focused sub-pages!)
    SettingsGroupSection("连接与大模型") {
        SettingsCategoryRow(
            icon = "cloud",
            title = "中枢服务器与配对",
            subtitle = "服务器地址、配对码、连接自检与 SSH 搭建",
            value = when {
                !s.paired -> "未配对"
                s.online -> "在线"
                else -> "离线"
            },
            selected = selectedPage == "server"
        ) { onOpenSubPage("server") }
        SettingsRowDivider()
        SettingsCategoryRow(
            icon = "spark",
            title = "主模型与多渠道",
            subtitle = "OpenAI 兼容接口、拉取模型与多渠道聚合",
            value = s.defaultModel.ifBlank { if (s.hasApiKey) "已配置" else "待配置" },
            selected = selectedPage == "api_main"
        ) { onOpenSubPage("api_main") }
        SettingsRowDivider()
        SettingsCategoryRow(
            icon = "layers",
            title = "辅助与备用模型",
            subtitle = "子任务整理模型与自动容灾切换",
            value = when {
                s.fallbackEnabled -> "已启备用"
                s.workerModel.isNotBlank() -> s.workerModel.substringAfterLast("/")
                else -> "跟随主模型"
            },
            selected = selectedPage == "api_routing"
        ) { onOpenSubPage("api_routing") }
    }

    // Group 3: Device Permissions & Automation (zero duplication!)
    SettingsGroupSection("设备与权限") {
        SettingsCategoryRow(
            icon = "shield",
            title = "系统权限中心",
            subtitle = "通知、悬浮窗、无障碍与通知使用权",
            value = "${permSnap.essentialGrantedCount}/4",
            selected = selectedPage == "permissions"
        ) { onOpenSubPage("permissions") }
        SettingsRowDivider()
        SettingsCategoryRow(
            icon = "screen",
            title = "手机虚拟屏控屏",
            subtitle = "Shizuku / 无线 ADB / Root 后台独立屏幕",
            value = if (phoneState.privileged || phoneState.root) "已就绪" else "待授权",
            selected = selectedPage == "phone_display"
        ) { onOpenSubPage("phone_display") }
        SettingsRowDivider()
        SettingsCategoryRow(
            icon = "bell",
            title = "主动巡检与后台常驻",
            subtitle = "巡检周期、长连保活与分级提醒",
            value = if (s.curiosityEnabledGlobal) "${s.curiosityMinutes}m" else "已关闭",
            selected = selectedPage == "rhythm"
        ) { onOpenSubPage("rhythm") }
    }

    // Group 4: Memory & Experience
    SettingsGroupSection("记忆与体验") {
        SettingsCategoryRow(
            icon = "vault",
            title = "上下文与向量记忆",
            subtitle = "窗口上限、缓存保活、向量模型与记忆整理",
            value = if (s.cacheKeepaliveEnabled) "${s.idleCompactMinutes}m" else "标准",
            selected = selectedPage == "memory"
        ) { onOpenSubPage("memory") }
        SettingsRowDivider()
        SettingsCategoryRow(
            icon = "moon",
            title = "外观、互动与省电",
            subtitle = "深浅主题、动效、省电与主页活体互动",
            value = if (s.powerSave) "省电" else if (s.appearance == "light") "浅色" else "深色",
            selected = selectedPage == "appearance"
        ) { onOpenSubPage("appearance") }
    }

    // Group 5: System
    SettingsGroupSection("系统") {
        SettingsCategoryRow(
            icon = "spark",
            title = "软件更新与关于",
            subtitle = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
            value = when {
                s.checkingUpdate -> "检查中"
                !s.updateChecked -> "检查更新"
                s.updateAvailable -> "有更新"
                else -> "最新"
            },
            selected = selectedPage == "update"
        ) { onOpenSubPage("update") }
    }
}

@Composable
private fun SettingsGroupSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalPulsePalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title,
            color = c.muted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 6.dp)
        )
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surface),
            content = content
        )
    }
}

@Composable
private fun SettingsRowDivider() {
    val c = LocalPulsePalette.current
    HorizontalDivider(Modifier.padding(start = 54.dp), color = c.line.copy(alpha = 0.5f), thickness = 0.5.dp)
}

@Composable
internal fun SettingsServerSubPage(model: NativePulseModel) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("中枢服务器连接", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        !s.paired -> "尚未连接中枢，可粘贴 DSCLAW1 配对码或打开新手装机向导"
                        s.online -> "加密长连正常 · 已与云端中枢实时同步"
                        else -> "已保存中枢地址，当前离线重连中"
                    },
                    color = if (s.online) c.green else c.muted,
                    fontSize = 12.sp
                )
            }
            Text(
                if (s.online) "在线" else if (s.paired) "离线" else "未配对",
                color = if (s.online) c.green else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        PulseInputField(
            label = "中枢服务器地址（支持直接粘贴 DSCLAW1:... 配对码）",
            value = s.serverUrl,
            placeholder = "https://your-server.example/proactive-agent",
            clearable = true,
            onChange = { raw ->
                val parsed = VpsBootstrapEngine.parsePairCode(raw)
                if (parsed != null) {
                    model.updateSettingsField(serverUrl = parsed.first, deviceTokenInput = parsed.second)
                } else {
                    model.updateSettingsField(serverUrl = raw)
                }
            }
        )
        PulseInputField(
            label = "设备配对码 (Device Token)",
            value = s.deviceTokenInput,
            placeholder = "粘贴你的 device-token",
            secret = true,
            clearable = true,
            onChange = { raw ->
                val parsed = VpsBootstrapEngine.parsePairCode(raw)
                if (parsed != null) {
                    model.updateSettingsField(serverUrl = parsed.first, deviceTokenInput = parsed.second)
                } else {
                    model.updateSettingsField(deviceTokenInput = raw)
                }
            }
        )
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
                fontWeight = FontWeight.SemiBold
            )
        }
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("诊断与装机向导", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(c.fill)
                    .iosPressScale(0.96f) { model.openHealthDialog() }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("连接实时自检", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(c.accent.copy(alpha = 0.14f))
                    .iosPressScale(0.96f) {
                        focus.clearFocus()
                        model.reopenQuickGate()
                    }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("打开新手装机向导", color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun SettingsApiMainSubPage(
    model: NativePulseModel,
    modelFilter: String,
    onModelFilterChange: (String) -> Unit,
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var directFetching by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("主模型接口 (OpenAI 兼容)", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        PulseInputField(
            label = "API Base URL（不含 /chat/completions，点右侧 × 可清空）",
            value = s.apiBaseUrl,
            placeholder = "https://api.deepseek.com/v1 或 https://api.mistral.ai/v1",
            clearable = true,
            onChange = { model.updateSettingsField(apiBaseUrl = it) }
        )
        PulseInputField(
            label = if (s.hasApiKey && s.apiKeyInput.isBlank()) "API Key（云端已保存，留空保持不变）" else "API Key",
            value = s.apiKeyInput,
            placeholder = if (s.hasApiKey) "sk-...（已保存，如需更换请重新输入）" else "sk-...",
            secret = true,
            clearable = true,
            onChange = { model.updateSettingsField(apiKeyInput = it) }
        )
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accent)
                .iosPressScale(0.97f, enabled = !s.fetchingModels && !directFetching) {
                    focus.clearFocus()
                    if (s.paired && s.online) {
                        model.fetchModels(false)
                    } else {
                        directFetching = true
                        scope.launch {
                            val (ids, msg) = VpsBootstrapEngine.fetchModelsDirect(s.apiBaseUrl, s.apiKeyInput)
                            directFetching = false
                            if (ids.isNotEmpty()) {
                                val entries = PulseModelEntry.synthesize(ids, s.channels)
                                model.ui = model.ui.copy(
                                    availableModels = ids,
                                    modelEntries = entries,
                                    defaultModel = model.ui.defaultModel.ifBlank { ids.first() }
                                )
                            }
                            model.toast(msg)
                        }
                    }
                }
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (s.fetchingModels || directFetching) "正在请求 /models…" else "获取可用模型列表 (/models)",
                color = c.userInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        PulseInputField(
            label = "全局默认模型",
            value = s.defaultModel,
            placeholder = "填入或从下方点选模型名称",
            clearable = true,
            onChange = { model.updateSettingsField(defaultModel = it) }
        )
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
}

@Composable
internal fun SettingsApiRoutingSubPage(
    model: NativePulseModel,
    modelFilter: String,
    workerModelFilter: String,
    onWorkerModelFilterChange: (String) -> Unit,
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("辅助模型（子任务与记忆整理）", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        Text("用于子任务执行、主页微回应与记忆提炼，留空则自动跟随主模型", color = c.muted, fontSize = 12.sp)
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
                    if (s.fetchingModels) "获取中…" else "刷新模型列表",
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
            clearable = true,
            onChange = { model.updateSettingsField(workerModel = it) }
        )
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
                Text("备用模型自动切换", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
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
                    clearable = true,
                    onChange = { model.updateSettingsField(fallbackModel = it) }
                )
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
                    label = "备用 API Base URL（留空则共用主接口）",
                    value = s.fallbackBaseUrl,
                    placeholder = "留空则共用主接口 Base URL",
                    clearable = true,
                    onChange = { model.updateSettingsField(fallbackBaseUrl = it) }
                )
                PulseInputField(
                    label = if (s.hasFallbackApiKey && s.fallbackApiKeyInput.isBlank()) "备用 API Key（云端已保存，留空保持不变）" else "备用 API Key（留空则共用主 Key）",
                    value = s.fallbackApiKeyInput,
                    placeholder = "sk-...（留空则共用主 API Key）",
                    secret = true,
                    clearable = true,
                    onChange = { model.updateSettingsField(fallbackApiKeyInput = it) }
                )
            }
        }
    }
}

@Composable
internal fun SettingsPermissionsSubPage(model: NativePulseModel, phoneState: RootPhoneState) {
    val (permSnap, refreshPerms) = rememberLiveDevicePermissions(model, phoneState)
    CorePermissionsChecklistCard(
        model = model,
        snapshot = permSnap,
        showVirtualDisplayRow = false,
        onRefresh = refreshPerms
    )
}

@Composable
internal fun SettingsPhoneDisplaySubPage(model: NativePulseModel, phoneState: RootPhoneState) {
    val c = LocalPulsePalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("手机独立虚拟屏状态", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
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
                    fontWeight = FontWeight.Medium
                )
            }
            val readyTag = phoneState.privileged || phoneState.root
            Text(
                if (readyTag) "已连接" else "待连接",
                color = if (readyTag) c.green else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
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
                    fontWeight = FontWeight.SemiBold
                )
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
                    fontWeight = FontWeight.Medium
                )
            }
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
            onChange = { model.updateSettingsField(autoCompactTokens = it.filter { ch -> ch.isDigit() }) }
        )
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
                    onChange = { model.updateSettingsField(cacheKeepaliveMaxPings = it.filter { ch -> ch.isDigit() }) }
                )
            }
            Box(Modifier.weight(1f)) {
                PulseInputField(
                    label = "保活间隔(秒)",
                    value = s.cacheKeepaliveIntervalSec,
                    placeholder = "260",
                    onChange = { model.updateSettingsField(cacheKeepaliveIntervalSec = it.filter { ch -> ch.isDigit() }) }
                )
            }
            Box(Modifier.weight(1f)) {
                PulseInputField(
                    label = "空闲压缩(分)",
                    value = s.idleCompactMinutes,
                    placeholder = "9",
                    onChange = { model.updateSettingsField(idleCompactMinutes = it.filter { ch -> ch.isDigit() }) }
                )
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
        if (vecSyncNote.isNotBlank()) Text(vecSyncNote, color = c.accent, fontSize = 11.5.sp)
        if (s.memoryReorgNotice.isNotBlank()) Text(s.memoryReorgNotice, color = c.muted, fontSize = 11.5.sp)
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
        Text("主动巡检与后台常驻", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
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
            onChange = { model.updateSettingsField(curiosityMinutes = it.filter { ch -> ch.isDigit() }) }
        )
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
                Text("弱通知走通知栏，强通知直接在桌面弹悬浮窗", color = c.muted, fontSize = 11.5.sp)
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
    }
}
