package dev.bubuki.proactive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * [Module] OnboardingApiGate
 * [Responsibility]
 * 1. 首次启动零配置 API 门禁弹窗 (`WhaleChanApiGate`)：只需填 API Base URL + API Key 并选模型，
 *    保存后直接进入默认助理通过对话完成压缩阈值、PC/VPS 云电脑等全部后续设置。
 * 2. 免 Root 无线 ADB 独立虚拟屏设置卡片 (`WirelessAdbSettingsCard`)：
 *    支持本机无线调试 6 位配对码发现与自动连接 (`uid = 2000`)。
 */

internal fun NativePulseModel.dismissQuickGate() {
    ui = ui.copy(quickGateDismissed = true, forceQuickGate = false)
}

internal fun NativePulseModel.reopenQuickGate() {
    ui = ui.copy(
        quickGateDismissed = false,
        forceQuickGate = true,
        activePanel = null,
        panelStack = emptyList()
    )
}

internal fun NativePulseModel.connectServer(
    serverUrlInput: String,
    deviceTokenInput: String
) {
    if (ui.testingConnection || ui.savingSettings) return
    val cleanServer = serverUrlInput.trim().ifBlank { SecureTransport.DEFAULT_SERVER }.trimEnd('/')
    val cleanToken = deviceTokenInput.trim()
    if (!cleanServer.startsWith("http://") && !cleanServer.startsWith("https://")) {
        ui = ui.copy(connectionTestOk = false, connectionTestMsg = "请输入以 http:// 或 https:// 开头的服务器地址")
        toast("请输入合法的服务器地址")
        return
    }
    if (cleanToken.isBlank()) {
        ui = ui.copy(connectionTestOk = false, connectionTestMsg = "请填写设备配对码 (Device Token)")
        toast("请先填写设备配对码")
        return
    }
    ui = ui.copy(
        serverUrl = cleanServer,
        deviceTokenInput = cleanToken,
        testingConnection = true,
        connectionTestOk = null,
        connectionTestMsg = "正在保存配置并连接中枢服务器…"
    )
    perform {
        try {
            val appCtx = activity.applicationContext
            withContext(Dispatchers.IO) {
                prefs = SecurePrefs.update(appCtx) { s ->
                    s.put("serverUrl", cleanServer)
                    s.put("deviceToken", cleanToken)
                    s.remove("publicKey")
                }
                SecureTransport.invalidateCache()
                SecureTransport.fetchAndSaveServerPublicKey(appCtx, cleanServer)
                prefs = SecurePrefs.read(appCtx)
            }
            if (ui.backgroundService) {
                runCatching { AgentForegroundService.reconnectOrStart(activity) }
            }
            val statusRes = request("GET", "/api/status")
            val serverHasAi = statusRes.optBoolean("small_ready", false) || statusRes.optBoolean("big_ready", false)
            ui = ui.copy(
                paired = true,
                online = true,
                serverUrl = cleanServer,
                deviceTokenInput = cleanToken,
                hasApiKey = serverHasAi || ui.hasApiKey,
                quickGateDismissed = if (serverHasAi) true else ui.quickGateDismissed,
                forceQuickGate = false,
                connectionTestOk = true,
                connectionTestMsg = if (serverHasAi) "服务器已连接，AI 接口已就绪！" else "服务器已连接，请继续配置大模型接口"
            )
            refresh(force = true)
            toast(if (serverHasAi) "已连上服务器，配置已保存！" else "服务器已连接！请配置大模型 API")
        } catch (e: Exception) {
            ui = ui.copy(
                connectionTestOk = false,
                connectionTestMsg = PulseErrors.safeError(e)
            )
        } finally {
            ui = ui.copy(testingConnection = false)
        }
    }
}

internal fun NativePulseModel.completeQuickApiSetup(
    serverUrlInput: String,
    deviceTokenInput: String,
    baseUrlInput: String,
    apiKeyInput: String,
    modelInput: String
) {
    if (ui.testingConnection || ui.savingSettings) return
    val cleanServer = serverUrlInput.trim().ifBlank { SecureTransport.DEFAULT_SERVER }.trimEnd('/')
    val cleanToken = deviceTokenInput.trim().ifBlank { ui.deviceTokenInput.trim() }
    val cleanBase = baseUrlInput.trim().ifBlank { "https://api.openai.com/v1" }.trimEnd('/')
    val cleanKey = apiKeyInput.trim()
    if (cleanKey.isBlank() && !ui.hasApiKey) {
        toast("请先填写 API Key")
        return
    }
    ui = ui.copy(testingConnection = true, connectionTestOk = null, connectionTestMsg = "正在验证接口与模型…")
    perform {
        try {
            val appCtx = activity.applicationContext
            withContext(Dispatchers.IO) {
                val prevUrl = SecurePrefs.readFastConfig(appCtx).serverUrl.orEmpty().trim().trimEnd('/')
                prefs = SecurePrefs.update(appCtx) { s ->
                    if (cleanServer.isNotBlank()) s.put("serverUrl", cleanServer)
                    if (cleanToken.isNotBlank()) s.put("deviceToken", cleanToken)
                    if (cleanServer.isNotBlank() && cleanServer != prevUrl) s.remove("publicKey")
                }
                SecureTransport.invalidateCache()
                if (cleanServer.isNotBlank()) {
                    SecureTransport.fetchAndSaveServerPublicKey(appCtx, cleanServer)
                    prefs = SecurePrefs.read(appCtx)
                }
            }
            if (ui.backgroundService) {
                runCatching { AgentForegroundService.reconnectOrStart(activity) }
            }
            var resolvedModel = modelInput.trim()
            if (resolvedModel.isBlank()) {
                val modPayload = JSONObject().put("base_url", cleanBase)
                if (cleanKey.isNotBlank()) modPayload.put("api_key", cleanKey)
                val modRes = request("POST", "/api/models", modPayload)
                val arr = modRes.optJSONArray("models") ?: JSONArray()
                val fetched = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { m -> m.isNotBlank() } }
                if (fetched.isNotEmpty()) {
                    resolvedModel = fetched.first()
                    ui = ui.copy(availableModels = fetched)
                }
            }
            if (resolvedModel.isBlank()) resolvedModel = "deepseek-chat"

            val updatePayload = JSONObject()
                .put("api_base_url", cleanBase)
                .put("default_model", resolvedModel)
            if (cleanKey.isNotBlank()) updatePayload.put("api_key", cleanKey)
            request("POST", "/api/config", updatePayload)

            withContext(Dispatchers.IO) {
                prefs = SecurePrefs.update(appCtx) { s ->
                    val cfg = s.optJSONObject("config") ?: JSONObject()
                    cfg.put("api_base_url", cleanBase).put("default_model", resolvedModel)
                    if (cleanKey.isNotBlank()) cfg.put("api_key", cleanKey)
                    val brainObj = JSONObject().put("base_url", cleanBase).put("model", resolvedModel)
                    if (cleanKey.isNotBlank()) brainObj.put("api_key", cleanKey)
                    cfg.put("small_brain", JSONObject(brainObj.toString())).put("big_brain", JSONObject(brainObj.toString()))
                    s.put("serverUrl", cleanServer).put("config", cfg)
                }
            }
            ui = ui.copy(
                serverUrl = cleanServer,
                apiBaseUrl = cleanBase,
                apiKeyInput = cleanKey,
                defaultModel = resolvedModel,
                hasApiKey = true,
                quickGateDismissed = true,
                forceQuickGate = false,
                connectionTestOk = true,
                connectionTestMsg = "连接成功，已启用 $resolvedModel"
            )
            refresh(force = true)
            open(ui.primary)
            toast("API 已配置就绪！直接和默认助手聊天即可完成其余设置")
        } catch (e: Exception) {
            ui = ui.copy(connectionTestOk = false, connectionTestMsg = PulseErrors.safeError(e))
        } finally {
            ui = ui.copy(testingConnection = false)
        }
    }
}

@Composable
internal fun WhaleChanApiGate(model: NativePulseModel) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val scope = rememberCoroutineScope()
    val phoneState by RootPhoneHarness.changes.collectAsState()
    val (permSnapshot, refreshPerms) = rememberLiveDevicePermissions(model, phoneState)
    val needPair = !s.paired || s.forceQuickGate
    val needAiConfig = s.paired && s.syncLoadedOnce && !s.hasApiKey
    val visible = (((!s.paired || needAiConfig) && !s.quickGateDismissed) || s.forceQuickGate) && s.activePanel == null

    // Step order requested by user: 1. permissions -> 2. api (or pair_existing) -> 3. AI SSH bootstrap
    var wizardStep by remember(visible, needPair) {
        mutableStateOf(if (needPair) "permissions" else "api")
    }
    var pairModeTab by remember(visible, needPair) { mutableStateOf("key_first") }
    var selectedPresetId by remember(visible) { mutableStateOf("custom") }
    var directWizardOpen by remember(visible) { mutableStateOf(false) }
    var directWizardStartSsh by remember(visible) { mutableStateOf(false) }
    var directVerifying by remember { mutableStateOf(false) }
    var directMsg by remember { mutableStateOf("") }
    var directOk by remember { mutableStateOf<Boolean?>(null) }

    // Direct /models fetch & picker state (no hub required!)
    var fetchingDirectModels by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelSearchQuery by remember { mutableStateOf("") }

    var serverUrl by remember(visible) { mutableStateOf(s.serverUrl) }
    var deviceToken by remember(visible) { mutableStateOf(s.deviceTokenInput) }
    // NEVER bounce empty Base URL back to DeepSeek! Respect user edits/clearing 100%.
    var baseUrl by remember(visible) {
        mutableStateOf(
            if (s.apiBaseUrl.isBlank() || s.apiBaseUrl == "https://api.openai.com/v1") "" else s.apiBaseUrl
        )
    }
    var apiKey by remember(visible) { mutableStateOf(s.apiKeyInput) }
    var modelName by remember(visible) { mutableStateOf(s.defaultModel) }
    var userEditedBaseUrl by remember(visible) { mutableStateOf(false) }

    val gateReduceMotion = rememberReducedMotion()
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(if (gateReduceMotion) 110 else 160)),
        exit = fadeOut(tween(110))
    ) {
        if (directWizardOpen && needPair) {
            LocalBootstrapWizardOverlay(
                model = model,
                initialBaseUrl = baseUrl,
                initialApiKey = apiKey,
                initialModel = modelName,
                startWithSshDialog = directWizardStartSsh,
                onSwitchToPairExisting = {
                    directWizardOpen = false
                    directWizardStartSsh = false
                    wizardStep = "api"
                    pairModeTab = "pair_existing"
                },
                onDismiss = {
                    directWizardOpen = false
                    directWizardStartSsh = false
                }
            )
            return@AnimatedVisibility
        }

        val currentStepIndex = when {
            !needPair -> 2
            wizardStep == "permissions" -> 1
            else -> 2
        }

        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(horizontal = 16.dp, vertical = 18.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .heightIn(max = 760.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(c.surface)
                    .border(0.5.dp, c.line.copy(alpha = 0.7f), RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Sticky Header
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF2EC4B6).copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            when {
                                wizardStep == "permissions" && needPair -> "1"
                                pairModeTab == "pair_existing" && needPair -> "连"
                                else -> "AI"
                            },
                            color = Color(0xFF2EC4B6),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                needPair && wizardStep == "permissions" -> "第 1 步 · 授予手机核心权限"
                                needPair && pairModeTab == "pair_existing" -> "连接已有中枢服务器"
                                needPair -> "第 2 步 · 填 API 并选择模型"
                                else -> "配置大模型 API 接口"
                            },
                            color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            when {
                                needPair && wizardStep == "permissions" -> "先放通固定权限，之后 AI 才能提醒、控屏与读验证码"
                                needPair && pairModeTab == "pair_existing" -> "支持粘贴 DSCLAW1 配对码，或手动填服务器地址与 Token"
                                needPair -> "填好 API 与模型后，下一步由 AI 通过 SSH 移植到服务器"
                                else -> "服务器尚未配置大模型，请填写 OpenAI 兼容接口并选择模型"
                            },
                            color = c.muted, fontSize = 11.5.sp
                        )
                    }
                }

                // Sticky 3-Step Progress Rail
                if (needPair) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.fill.copy(alpha = 0.72f))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            Triple("permissions", "1. 核心权限", 1),
                            Triple("api", "2. API 与模型", 2),
                            Triple("bootstrap", "3. AI 移植上云", 3)
                        ).forEach { (stepKey, label, idx) ->
                            val isActive = (stepKey == "permissions" && currentStepIndex == 1) ||
                                (stepKey == "api" && currentStepIndex == 2)
                            val isDone = idx < currentStepIndex || (stepKey == "permissions" && permSnapshot.allEssentialReady)
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (isActive) c.surface else Color.Transparent)
                                    .iosPressScale(0.97f) {
                                        when (stepKey) {
                                            "permissions" -> wizardStep = "permissions"
                                            "api" -> wizardStep = "api"
                                            "bootstrap" -> {
                                                if (apiKey.isBlank() || baseUrl.isBlank()) {
                                                    wizardStep = "api"
                                                    directOk = false
                                                    directMsg = "先在第 2 步填入 API Base URL 和 API Key"
                                                } else {
                                                    directWizardStartSsh = false
                                                    directWizardOpen = true
                                                }
                                            }
                                        }
                                    }
                                    .padding(vertical = 7.dp, horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    if (isDone && !isActive) "✓ ${label.substringAfter(". ")}" else label,
                                    color = when {
                                        isActive -> c.ink
                                        isDone -> c.green
                                        else -> c.muted
                                    },
                                    fontSize = 11.5.sp,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Scrollable middle body so bottom primary action CTA is ALWAYS visible on phones & tablets!
                Column(
                    Modifier.fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (needPair && wizardStep == "permissions") {
                        CorePermissionsChecklistCard(
                            model = model,
                            snapshot = permSnapshot,
                            showVirtualDisplayRow = true,
                            onRefresh = refreshPerms
                        )
                    } else {
                        if (needPair) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(c.fill)
                                    .padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf(
                                    "key_first" to "只有 API Key · AI 帮我搭",
                                    "pair_existing" to "已有中枢去配对"
                                ).forEach { (tabId, label) ->
                                    val selected = pairModeTab == tabId
                                    Box(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) c.surface else Color.Transparent)
                                            .iosPressScale(0.97f) { pairModeTab = tabId }
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            label,
                                            color = if (selected) c.ink else c.muted,
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }

                        if (needPair && pairModeTab == "pair_existing") {
                            PulseInputField(
                                label = "中枢服务器地址（可直接粘贴 DSCLAW1:... 配对码）",
                                value = serverUrl,
                                placeholder = "https://your-domain.example/proactive-agent 或 DSCLAW1:...",
                                clearable = true,
                                onChange = { raw ->
                                    val parsed = VpsBootstrapEngine.parsePairCode(raw)
                                    if (parsed != null) {
                                        serverUrl = parsed.first
                                        deviceToken = parsed.second
                                        model.updateSettingsField(serverUrl = parsed.first, deviceTokenInput = parsed.second)
                                    } else {
                                        serverUrl = raw
                                        model.updateSettingsField(serverUrl = raw)
                                    }
                                }
                            )
                            PulseInputField(
                                label = "设备配对码 (Device Token)",
                                value = deviceToken,
                                placeholder = "粘贴你的 device-token（或上方粘贴 DSCLAW1:）",
                                secret = true,
                                clearable = true,
                                onChange = { raw ->
                                    val parsed = VpsBootstrapEngine.parsePairCode(raw)
                                    if (parsed != null) {
                                        serverUrl = parsed.first
                                        deviceToken = parsed.second
                                        model.updateSettingsField(serverUrl = parsed.first, deviceTokenInput = parsed.second)
                                    } else {
                                        deviceToken = raw
                                        model.updateSettingsField(deviceTokenInput = raw)
                                    }
                                }
                            )
                        } else {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(end = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                VpsBootstrapEngine.PROVIDER_PRESETS.forEach { preset ->
                                    val active = selectedPresetId == preset.id
                                    Box(
                                        Modifier.clip(RoundedCornerShape(10.dp))
                                            .background(if (active) c.accent.copy(alpha = 0.16f) else c.fill)
                                            .border(
                                                0.7.dp,
                                                if (active) c.accent else Color.Transparent,
                                                RoundedCornerShape(10.dp)
                                            )
                                            .iosPressScale(0.95f) {
                                                selectedPresetId = preset.id
                                                fetchedModels = emptyList()
                                                modelSearchQuery = ""
                                                if (preset.id == "custom") {
                                                    userEditedBaseUrl = true
                                                    baseUrl = ""
                                                    modelName = ""
                                                    model.updateSettingsField(apiBaseUrl = "", defaultModel = "")
                                                } else {
                                                    userEditedBaseUrl = false
                                                    baseUrl = preset.baseUrl
                                                    modelName = preset.defaultModel
                                                    model.updateSettingsField(apiBaseUrl = preset.baseUrl, defaultModel = preset.defaultModel)
                                                }
                                            }
                                            .padding(horizontal = 9.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            preset.label,
                                            color = if (active) c.accent else c.muted,
                                            fontSize = 12.sp,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                        )
                                    }
                                }
                            }

                            PulseInputField(
                                label = "API Base URL（点右侧 × 可彻底清空，绝不弹回）",
                                value = baseUrl,
                                placeholder = "例如 https://api.mistral.ai/v1 或 https://api.deepseek.com/v1",
                                clearable = true,
                                onChange = { nextUrl ->
                                    userEditedBaseUrl = true
                                    selectedPresetId = VpsBootstrapEngine.PROVIDER_PRESETS
                                        .firstOrNull { it.baseUrl.isNotBlank() && it.baseUrl.equals(nextUrl.trim().trimEnd('/'), ignoreCase = true) }
                                        ?.id ?: "custom"
                                    baseUrl = nextUrl
                                    model.updateSettingsField(apiBaseUrl = nextUrl)
                                }
                            )

                            PulseInputField(
                                label = "API Key",
                                value = apiKey,
                                placeholder = "sk-... / 厂商密钥",
                                secret = true,
                                clearable = true,
                                onChange = { rawKey ->
                                    apiKey = rawKey
                                    model.updateSettingsField(apiKeyInput = rawKey)
                                    if (!userEditedBaseUrl && baseUrl.isBlank()) {
                                        val inferred = VpsBootstrapEngine.inferPresetForKey(rawKey)
                                        if (inferred != null) {
                                            selectedPresetId = inferred.id
                                            baseUrl = inferred.baseUrl
                                            modelName = inferred.defaultModel
                                            model.updateSettingsField(apiBaseUrl = inferred.baseUrl, defaultModel = inferred.defaultModel)
                                        }
                                    }
                                }
                            )

                            Box(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (fetchingDirectModels) c.fill else c.accent.copy(alpha = 0.16f))
                                    .border(0.6.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(11.dp))
                                    .iosPressScale(0.97f, enabled = !fetchingDirectModels) {
                                        fetchingDirectModels = true
                                        directOk = null
                                        directMsg = "正在直连请求 /models 获取可用模型列表…"
                                        scope.launch {
                                            val (ids, msg) = VpsBootstrapEngine.fetchModelsDirect(baseUrl, apiKey)
                                            fetchingDirectModels = false
                                            fetchedModels = ids
                                            directOk = ids.isNotEmpty()
                                            directMsg = msg
                                            if (ids.isNotEmpty() && modelName.isBlank()) {
                                                modelName = ids.first()
                                                model.updateSettingsField(defaultModel = modelName)
                                            }
                                        }
                                    }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (fetchingDirectModels) {
                                        CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.8.dp, color = c.accent)
                                    }
                                    Text(
                                        if (fetchingDirectModels) "正在获取模型…" else "获取模型列表 (/models)",
                                        color = c.accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }

                            PulseInputField(
                                label = "默认模型名（点击上方按钮自动拉取，或直接手填）",
                                value = modelName,
                                placeholder = "例如 deepseek-chat / mistral-large-latest / gpt-4.1-mini",
                                clearable = true,
                                onChange = { modelName = it; model.updateSettingsField(defaultModel = it) }
                            )

                            if (fetchedModels.isNotEmpty()) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(c.fill.copy(alpha = 0.55f))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (fetchedModels.size > 6) {
                                        PulseInputField(
                                            label = "筛选已拉取的模型（共 ${fetchedModels.size} 个）",
                                            value = modelSearchQuery,
                                            placeholder = "输入关键词筛选模型…",
                                            clearable = true,
                                            onChange = { modelSearchQuery = it }
                                        )
                                    } else {
                                        Text("点击选择可用模型（${fetchedModels.size} 个）：", color = c.muted, fontSize = 11.5.sp)
                                    }
                                    val filteredModels = remember(fetchedModels, modelSearchQuery) {
                                        val q = modelSearchQuery.trim().lowercase()
                                        val base = if (q.isEmpty()) fetchedModels else fetchedModels.filter { it.lowercase().contains(q) }
                                        base.take(24)
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        filteredModels.chunked(2).forEach { pairRow ->
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                pairRow.forEach { mid ->
                                                    val picked = modelName.trim() == mid
                                                    Box(
                                                        Modifier.weight(1f)
                                                            .clip(RoundedCornerShape(9.dp))
                                                            .background(if (picked) c.accent else c.surface)
                                                            .border(
                                                                0.5.dp,
                                                                if (picked) c.accent else c.line.copy(alpha = 0.6f),
                                                                RoundedCornerShape(9.dp)
                                                            )
                                                            .iosPressScale(0.96f) {
                                                                modelName = mid
                                                                model.updateSettingsField(defaultModel = mid)
                                                            }
                                                            .padding(horizontal = 9.dp, vertical = 7.dp)
                                                    ) {
                                                        Text(
                                                            if (picked) "✓ $mid" else mid,
                                                            color = if (picked) c.userInk else c.ink,
                                                            fontSize = 11.5.sp,
                                                            fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                                if (pairRow.size == 1) Spacer(Modifier.weight(1f))
                                            }
                                        }
                                        if (filteredModels.isEmpty()) {
                                            Text("没有匹配「$modelSearchQuery」的模型", color = c.muted, fontSize = 11.5.sp)
                                        }
                                    }
                                }
                            }
                        }

                        val statusMsg = if (needPair && pairModeTab == "key_first") directMsg else s.connectionTestMsg
                        val statusOk = if (needPair && pairModeTab == "key_first") directOk else s.connectionTestOk
                        if (statusMsg.isNotBlank()) {
                            Text(
                                statusMsg,
                                color = when (statusOk) {
                                    true -> c.green
                                    false -> Color(0xFFFF453A)
                                    null -> c.accent
                                },
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                // Sticky Bottom Footer CTA (always visible without scrolling!)
                if (needPair && wizardStep == "permissions") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.fill)
                                .iosPressScale(0.96f) {
                                    wizardStep = "api"
                                    pairModeTab = "pair_existing"
                                }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("已有中枢去配对", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                        Box(
                            Modifier.weight(1.7f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.accent)
                                .iosPressScale(0.96f) {
                                    wizardStep = "api"
                                    pairModeTab = "key_first"
                                }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (permSnapshot.allEssentialReady) "权限已就绪 · 下一步填 API →"
                                else "下一步 · 填写 API Key →",
                                color = c.userInk,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        Text(
                            "稍后再配置，先看看主界面",
                            color = c.muted,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .iosPressScale(0.96f) { model.dismissQuickGate() }
                                .padding(horizontal = 10.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.fill)
                                .iosPressScale(0.96f) {
                                    if (needPair) wizardStep = "permissions" else model.dismissQuickGate()
                                }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(if (needPair) "← 上一步" else "稍后再填", color = c.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                        Box(
                            Modifier.weight(2f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.accent)
                                .iosPressScale(0.96f, enabled = !directVerifying && !s.testingConnection) {
                                    if (needPair && pairModeTab == "key_first") {
                                        directVerifying = true
                                        directOk = null
                                        directMsg = "正在直连验证 API Key 与模型…"
                                        scope.launch {
                                            val (ok, resolvedModel, msg) = VpsBootstrapEngine.verifyApiKeyDirect(baseUrl, apiKey, modelName)
                                            directVerifying = false
                                            directOk = ok
                                            directMsg = msg
                                            if (ok) {
                                                if (resolvedModel.isNotBlank() && modelName.isBlank()) {
                                                    modelName = resolvedModel
                                                }
                                                model.updateSettingsField(
                                                    apiBaseUrl = baseUrl.trim(),
                                                    apiKeyInput = apiKey.trim(),
                                                    defaultModel = modelName.trim()
                                                )
                                                withContext(Dispatchers.IO) {
                                                    val appCtx = model.activity.applicationContext
                                                    runCatching {
                                                        SecurePrefs.update(appCtx) { st ->
                                                            val cfg = st.optJSONObject("config") ?: JSONObject()
                                                            cfg.put("api_base_url", baseUrl.trim())
                                                                .put("api_key", apiKey.trim())
                                                                .put("default_model", modelName.trim())
                                                            st.put("config", cfg)
                                                        }
                                                    }
                                                }
                                                directWizardStartSsh = false
                                                directWizardOpen = true
                                            }
                                        }
                                    } else if (needPair) {
                                        model.connectServer(serverUrl, deviceToken)
                                    } else {
                                        model.completeQuickApiSetup(serverUrl, deviceToken, baseUrl, apiKey, modelName)
                                    }
                                }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (s.testingConnection || directVerifying) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = c.userInk)
                            } else {
                                Text(
                                    when {
                                        needPair && pairModeTab == "key_first" -> "验证 API · 下一步 AI 移植上云 →"
                                        needPair -> "保存并连接服务器"
                                        else -> "保存并完成配置"
                                    },
                                    color = c.userInk, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    if (needPair && pairModeTab == "key_first") {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "稍后再填",
                                color = c.muted,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .iosPressScale(0.96f) { model.dismissQuickGate() }
                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                            )
                            Text(
                                "已有服务器 SSH？直接打开移植表单 →",
                                color = c.accent,
                                fontSize = 12.sp,
                                maxLines = 1,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .iosPressScale(0.96f) {
                                        if (apiKey.isBlank() || baseUrl.isBlank()) {
                                            directOk = false
                                            directMsg = "先填入 API Base URL 和 API Key，部署时 AI 会一起自动同步到服务器"
                                        } else {
                                            directWizardStartSsh = true
                                            directWizardOpen = true
                                        }
                                    }
                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
