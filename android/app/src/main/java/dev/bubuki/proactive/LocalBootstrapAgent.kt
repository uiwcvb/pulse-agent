package dev.bubuki.proactive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * [Module] LocalBootstrapAgent
 * [Responsibility]
 * Direct-API Agentic self-bootstrap runtime running inside the main [NativeChat] UI when the app
 * has an API Key configured but has not yet paired to a cloud hub.
 *
 * Reuses the exact same [NativePulseModel] streaming state (`streamText`, `streamThought`,
 * `streamTimeline`, `streamTurnSteps`, `stop()`) and gives the LLM 5 high-freedom atomic tools
 * (`ssh_connect`, `ssh_exec`, `ssh_upload_text`, `http_probe`, `complete_hub_pairing`) so the
 * Agent inspects the user's server/PC itself, chooses the best deployment plan, self-heals errors,
 * verifies reachability, and seamlessly hot-switches the app onto the live cloud hub.
 */

private val BOOTSTRAP_JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
private const val MAX_AGENT_TOOL_ROUNDS = 25

internal fun NativePulseModel.canRunLocalBootstrap(): Boolean {
    if (ui.paired) return false
    val base = VpsBootstrapEngine.normalizeBaseUrl(ui.apiBaseUrl)
    return (base.startsWith("http://") || base.startsWith("https://")) && ui.apiKeyInput.isNotBlank()
}

internal fun NativePulseModel.persistLocalApiConfig(baseUrl: String, apiKey: String, defaultModel: String) {
    val cleanBase = VpsBootstrapEngine.normalizeBaseUrl(baseUrl)
    val cleanKey = apiKey.trim()
    val cleanModel = defaultModel.trim()
    ui = ui.copy(
        apiBaseUrl = cleanBase,
        apiKeyInput = cleanKey,
        defaultModel = cleanModel,
        hasApiKey = cleanKey.isNotBlank() || ui.hasApiKey
    )
    scope.launch(Dispatchers.IO) {
        val appCtx = activity.applicationContext
        runCatching {
            prefs = SecurePrefs.update(appCtx) { st ->
                val cfg = st.optJSONObject("config") ?: JSONObject()
                cfg.put("api_base_url", cleanBase)
                    .put("default_model", cleanModel)
                if (cleanKey.isNotBlank()) cfg.put("api_key", cleanKey)
                val brain = JSONObject()
                    .put("base_url", cleanBase)
                    .put("model", cleanModel)
                if (cleanKey.isNotBlank()) brain.put("api_key", cleanKey)
                cfg.put("small_brain", JSONObject(brain.toString()))
                    .put("big_brain", JSONObject(brain.toString()))
                st.put("config", cfg)
            }
        }
    }
}

internal fun NativePulseModel.enterLocalBootstrapWorkspace(
    baseUrl: String = ui.apiBaseUrl,
    apiKey: String = ui.apiKeyInput,
    defaultModel: String = ui.defaultModel
) {
    persistLocalApiConfig(baseUrl, apiKey, defaultModel)
    val targetBot = ui.bots.firstOrNull { it.id == ui.primary }?.id
        ?: ui.bots.firstOrNull()?.id
        ?: "companion"
    val existingForBot = remoteMessages.any { it.botId == targetBot }
    if (!existingForBot) {
        val modelLabel = defaultModel.trim().ifBlank { "默认模型" }
        val welcome = PulseMessage(
            id = "local-welcome-${System.currentTimeMillis()}",
            botId = targetBot,
            role = "assistant",
            text = buildString {
                appendLine("API 已就绪（当前直连模型 `$modelLabel`）。")
                appendLine()
                appendLine("现在直接把你的服务器或电脑的 **SSH 地址、用户名、密码或私钥**（云厂商发来的整段信息直接粘贴就行）发到下面聊天框告诉我「帮我装上去」——")
                appendLine("我会自己连上去检查系统环境、自己挑最稳的方案把 Pulse Agent 中枢装好、遇到端口冲突或报错自己修，验通后自动帮你连进正式主服务。")
                appendLine()
                append("如果你暂时还没服务器，也可以直接在这里跟我聊，或者随时在右上角「设置」里粘贴已有中枢的 `DSCLAW1:` 配对码。")
            },
            kind = "chat",
            engine = "local_bootstrap",
            created = System.currentTimeMillis() / 1000.0,
            decision = "",
            trace = "[]",
            fromBotId = targetBot,
            fromBotName = bot(targetBot)?.name ?: "默认助手"
        )
        remoteMessages = remoteMessages + welcome
    }
    ui = ui.copy(
        quickGateDismissed = true,
        forceQuickGate = false,
        activePanel = null,
        panelStack = emptyList(),
        botId = targetBot,
        chatOpen = true,
        messages = combinedMessages()
    )
}

internal fun NativePulseModel.stopLocalBootstrap(targetBot: String = ui.botId): Boolean {
    val job = localBootstrapJob ?: return false
    if (!job.isActive) return false
    localSshSession.abortRunningCommand()
    job.cancel()
    localBootstrapJob = null
    val partial = ui.streamText.trim()
    val hasTimeline = ui.streamTimeline.isNotEmpty()
    if (partial.isNotBlank() || hasTimeline) {
        val frozen = PulseMessage(
            id = "local-stopped-${System.currentTimeMillis()}",
            botId = targetBot,
            role = "assistant",
            text = if (partial.isNotBlank()) "$partial\n\n（已停止）" else "（已停止执行）",
            kind = "chat",
            engine = "local_bootstrap",
            created = System.currentTimeMillis() / 1000.0,
            decision = "",
            trace = JSONArray(ui.streamTrace).toString(),
            fromBotId = targetBot,
            fromBotName = bot(targetBot)?.name ?: "默认助手",
            thought = ui.streamThought.trim(),
            turnSteps = JSONArray(ui.streamTurnSteps).toString(),
            timeline = JSONArray(ui.streamTimeline).toString()
        )
        remoteMessages = remoteMessages + frozen
    }
    clearStreamUi(targetBot = targetBot, clearWorking = true)
    ui = ui.copy(messages = combinedMessages())
    return true
}

internal fun NativePulseModel.sendLocalBootstrapMessage(
    botId: String,
    rawText: String,
    clearComposerDraft: Boolean
) {
    val text = rawText.trim()
    if (text.isEmpty()) return
    val cleanBase = VpsBootstrapEngine.normalizeBaseUrl(ui.apiBaseUrl)
    val cleanKey = ui.apiKeyInput.trim()
    val cleanModel = ui.defaultModel.trim().ifBlank { "deepseek-chat" }
    if (!cleanBase.startsWith("http") || cleanKey.isBlank()) {
        reopenQuickGate()
        toast("请先配置 API Base URL 和 API Key")
        return
    }

    localBootstrapJob?.cancel()
    localSshSession.abortRunningCommand()

    val userMsg = PulseMessage(
        id = "local-user-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}",
        botId = botId,
        role = "user",
        text = text,
        kind = "chat",
        engine = "local_bootstrap",
        created = System.currentTimeMillis() / 1000.0,
        decision = "",
        trace = "[]"
    )
    remoteMessages = remoteMessages + userMsg
    if (clearComposerDraft) {
        draftJob?.cancel()
        synchronized(draftLock) { drafts[botId] = "" }
        localRevision++
        persistDrafts()
    }

    val startMs = System.currentTimeMillis()
    val botName = bot(botId)?.name ?: "默认助手"
    ui = ui.copy(
        draft = if (clearComposerDraft && ui.botId == botId) "" else ui.draft,
        busyBot = botId,
        workingBot = botId,
        workingText = "正在思考…",
        streamBotId = botId,
        streamSpeakerId = botId,
        streamSpeakerName = botName,
        streamText = "",
        streamThought = "",
        streamStepText = "",
        streamTool = "",
        streamTrace = emptyList(),
        streamTurnSteps = emptyList(),
        streamTimeline = emptyList(),
        streamChoices = emptyList(),
        streamStartedAt = startMs,
        reply = null,
        messages = combinedMessages()
    )

    val historySnapshot = remoteMessages.filter { it.botId == botId }.takeLast(20)
    localBootstrapJob = scope.launch {
        val timelineItems = mutableListOf<JSONObject>()
        val traceItems = mutableListOf<JSONObject>()
        val thoughtBuf = StringBuilder()
        val finalProseBuf = StringBuilder()

        fun publishLive(workingLabel: String = "", activeTool: String = "") {
            ui = ui.copy(
                workingText = workingLabel.ifBlank { if (activeTool.isNotBlank()) "正在执行 $activeTool…" else "正在回复…" },
                streamTool = activeTool,
                streamText = finalProseBuf.toString(),
                streamThought = thoughtBuf.toString(),
                streamTrace = traceItems.map { JSONObject(it.toString()) },
                streamTimeline = timelineItems.map { JSONObject(it.toString()) }
            )
        }

        try {
            val apiMessages = buildBootstrapConversation(historySnapshot, cleanBase, cleanModel, localSshSession.summary())
            val toolDefs = buildBootstrapToolDefinitions()
            var pairedDuringTurn = false

            for (round in 1..MAX_AGENT_TOOL_ROUNDS) {
                currentCoroutineContext().ensureActive()
                publishLive(workingLabel = if (round == 1) "正在思考…" else "正在根据上一步结果继续决策…")

                val roundTextBuf = StringBuilder()
                val textItemIndex = timelineItems.size
                var insertedTextItem = false

                val llmResult = streamOpenAiWithTools(
                    baseUrl = cleanBase,
                    apiKey = cleanKey,
                    modelName = cleanModel,
                    messages = apiMessages,
                    tools = toolDefs,
                    onThoughtDelta = { delta ->
                        thoughtBuf.append(delta)
                        publishLive(workingLabel = "正在思考…")
                    },
                    onContentDelta = { delta ->
                        roundTextBuf.append(delta)
                        if (finalProseBuf.isNotEmpty() && !insertedTextItem) {
                            finalProseBuf.append("\n\n")
                        }
                        finalProseBuf.append(delta)
                        val item = JSONObject().put("type", "text").put("text", roundTextBuf.toString())
                        if (!insertedTextItem) {
                            timelineItems.add(item)
                            insertedTextItem = true
                        } else {
                            timelineItems[textItemIndex] = item
                        }
                        publishLive(workingLabel = "正在回复…")
                    }
                )

                val assistantApiMsg = JSONObject().put("role", "assistant")
                val roundText = llmResult.content.trim()
                if (roundText.isNotEmpty()) {
                    assistantApiMsg.put("content", roundText)
                } else {
                    assistantApiMsg.put("content", JSONObject.NULL)
                }
                if (llmResult.toolCalls.isNotEmpty()) {
                    val tcArr = JSONArray()
                    llmResult.toolCalls.forEach { tc ->
                        tcArr.put(
                            JSONObject()
                                .put("id", tc.id)
                                .put("type", "function")
                                .put("function", JSONObject().put("name", tc.name).put("arguments", tc.argumentsRaw))
                        )
                    }
                    assistantApiMsg.put("tool_calls", tcArr)
                }
                apiMessages.put(assistantApiMsg)

                if (llmResult.toolCalls.isEmpty()) {
                    break
                }

                for (tc in llmResult.toolCalls) {
                    currentCoroutineContext().ensureActive()
                    val argsObj = runCatching { JSONObject(tc.argumentsRaw.ifBlank { "{}" }) }.getOrElse { JSONObject() }
                    val displayArgs = sanitizeArgsForUi(tc.name, argsObj)
                    val t0 = System.currentTimeMillis()
                    val toolTimelineIdx = timelineItems.size
                    val toolTraceIdx = traceItems.size

                    fun updateToolCard(status: String, resultObj: JSONObject) {
                        val dur = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                        val tlEntry = JSONObject()
                            .put("type", "tool")
                            .put("tool", tc.name)
                            .put("arguments", displayArgs)
                            .put("result", resultObj)
                            .put("status", status)
                            .put("duration_ms", dur)
                        val trEntry = JSONObject()
                            .put("tool", tc.name)
                            .put("arguments", displayArgs)
                            .put("result", resultObj)
                            .put("status", status)
                            .put("duration_ms", dur)
                        if (toolTimelineIdx < timelineItems.size) timelineItems[toolTimelineIdx] = tlEntry else timelineItems.add(tlEntry)
                        if (toolTraceIdx < traceItems.size) traceItems[toolTraceIdx] = trEntry else traceItems.add(trEntry)
                        publishLive(
                            workingLabel = if (status == "running") "正在执行 ${friendlyBootstrapToolLabel(tc.name)}…" else "正在分析结果…",
                            activeTool = if (status == "running") tc.name else ""
                        )
                    }

                    updateToolCard("running", JSONObject().put("status", "执行中…"))
                    val toolRes = executeBootstrapTool(
                        name = tc.name,
                        args = argsObj,
                        apiBaseUrl = cleanBase,
                        apiKey = cleanKey,
                        defaultModel = cleanModel,
                        onStreamingOutput = { partialOut ->
                            val tail = if (partialOut.length > 1400) "…\n" + partialOut.takeLast(1400) else partialOut
                            updateToolCard("running", JSONObject().put("live_output", tail))
                        }
                    )
                    if (tc.name == "complete_hub_pairing" && toolRes.optBoolean("ok", false)) {
                        pairedDuringTurn = true
                    }
                    updateToolCard(if (toolRes.optBoolean("ok", false)) "done" else "error", toolRes)

                    apiMessages.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", tc.id)
                            .put("content", toolRes.toString().take(8000))
                    )
                }
            }

            val assistantMsg = PulseMessage(
                id = "local-ai-${System.currentTimeMillis()}",
                botId = botId,
                role = "assistant",
                text = finalProseBuf.toString().trim().ifBlank { "已完成操作。" },
                kind = "chat",
                engine = "local_bootstrap",
                created = System.currentTimeMillis() / 1000.0,
                decision = "",
                trace = JSONArray(traceItems).toString(),
                fromBotId = botId,
                fromBotName = botName,
                thought = thoughtBuf.toString().trim(),
                timeline = JSONArray(timelineItems).toString()
            )
            remoteMessages = remoteMessages + assistantMsg
            clearStreamUi(targetBot = botId, clearWorking = true)
            ui = ui.copy(messages = combinedMessages())
            if (pairedDuringTurn) {
                localSshSession.disconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errText = "直连模型执行出错：${PulseErrors.safeError(e)}"
            val errMsg = PulseMessage(
                id = "local-err-${System.currentTimeMillis()}",
                botId = botId,
                role = "assistant",
                text = if (finalProseBuf.isNotBlank()) "${finalProseBuf}\n\n$errText" else errText,
                kind = "error",
                engine = "local_bootstrap",
                created = System.currentTimeMillis() / 1000.0,
                decision = "",
                trace = JSONArray(traceItems).toString(),
                fromBotId = botId,
                fromBotName = botName,
                thought = thoughtBuf.toString().trim(),
                timeline = JSONArray(timelineItems).toString()
            )
            remoteMessages = remoteMessages + errMsg
            clearStreamUi(targetBot = botId, clearWorking = true)
            ui = ui.copy(messages = combinedMessages())
        } finally {
            if (localBootstrapJob?.isActive == false) localBootstrapJob = null
        }
    }
}

private data class StreamedToolCall(
    val id: String,
    val name: String,
    val argumentsRaw: String
)

private data class StreamedLlmTurn(
    val content: String,
    val thought: String,
    val toolCalls: List<StreamedToolCall>
)

internal fun extractContentAndThought(obj: JSONObject): Pair<String, String> {
    val contentOut = StringBuilder()
    val thoughtOut = StringBuilder()

    fun appendReasoningValue(v: Any?) {
        when (v) {
            is String -> if (v.isNotEmpty()) thoughtOut.append(v)
            is JSONArray -> for (i in 0 until v.length()) appendReasoningValue(v.opt(i))
            is JSONObject -> {
                val txt = v.optString("text", "")
                if (txt.isNotEmpty()) thoughtOut.append(txt)
                else appendReasoningValue(v.opt("thinking") ?: v.opt("content"))
            }
        }
    }

    if (!obj.isNull("reasoning_content")) appendReasoningValue(obj.opt("reasoning_content"))
    if (!obj.isNull("reasoning")) appendReasoningValue(obj.opt("reasoning"))

    val rawContent = if (obj.isNull("content")) null else obj.opt("content")
    when (rawContent) {
        is String -> contentOut.append(rawContent)
        is JSONArray -> {
            for (i in 0 until rawContent.length()) {
                val item = rawContent.opt(i)
                if (item is String) {
                    contentOut.append(item)
                } else if (item is JSONObject) {
                    val t = item.optString("type", "").lowercase()
                    if (t == "thinking" || t == "reasoning") {
                        appendReasoningValue(item.opt("thinking") ?: item.opt("text") ?: item.opt("content"))
                    } else {
                        val txt = item.optString("text", "")
                        if (txt.isNotEmpty()) contentOut.append(txt)
                    }
                }
            }
        }
    }
    return contentOut.toString() to thoughtOut.toString()
}

private suspend fun streamOpenAiWithTools(
    baseUrl: String,
    apiKey: String,
    modelName: String,
    messages: JSONArray,
    tools: JSONArray,
    onThoughtDelta: (String) -> Unit,
    onContentDelta: (String) -> Unit
): StreamedLlmTurn = withContext(Dispatchers.IO) {
    val payload = JSONObject()
        .put("model", modelName)
        .put("messages", messages)
        .put("tools", tools)
        .put("tool_choice", "auto")
        .put("stream", true)
    val client = SecureTransport.HTTP.newBuilder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .build()
    val req = Request.Builder()
        .url("$baseUrl/chat/completions")
        .header("Authorization", "Bearer $apiKey")
        .header("Accept", "text/event-stream, application/json")
        .post(payload.toString().toRequestBody(BOOTSTRAP_JSON_MEDIA))
        .build()

    client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
            val rawErr = resp.body?.string().orEmpty()
            val detail = runCatching {
                JSONObject(rawErr).optJSONObject("error")?.optString("message").orEmpty()
            }.getOrDefault("")
            throw IllegalStateException(detail.ifBlank { "HTTP ${resp.code}: ${rawErr.take(260)}" })
        }
        val contentType = resp.header("Content-Type").orEmpty().lowercase()
        val bodyStream = resp.body?.byteStream() ?: return@withContext StreamedLlmTurn("", "", emptyList())

        if (!contentType.contains("text/event-stream")) {
            val raw = bodyStream.bufferedReader(StandardCharsets.UTF_8).readText()
            val obj = JSONObject(raw)
            val msg = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message") ?: JSONObject()
            val (content, thought) = extractContentAndThought(msg)
            if (thought.isNotEmpty()) withContext(Dispatchers.Main) { onThoughtDelta(thought) }
            if (content.isNotEmpty()) withContext(Dispatchers.Main) { onContentDelta(content) }
            val tcs = mutableListOf<StreamedToolCall>()
            val arr = msg.optJSONArray("tool_calls")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val tc = arr.optJSONObject(i) ?: continue
                    val fn = tc.optJSONObject("function") ?: continue
                    tcs.add(
                        StreamedToolCall(
                            id = tc.optString("id", "call_$i"),
                            name = fn.optString("name", ""),
                            argumentsRaw = fn.optString("arguments", "{}")
                        )
                    )
                }
            }
            return@withContext StreamedLlmTurn(content, thought, tcs)
        }

        val contentBuf = StringBuilder()
        val thoughtBuf = StringBuilder()
        val tcIds = mutableMapOf<Int, String>()
        val tcNames = mutableMapOf<Int, String>()
        val tcArgs = mutableMapOf<Int, StringBuilder>()
        val reader = BufferedReader(InputStreamReader(bodyStream, StandardCharsets.UTF_8))

        while (true) {
            currentCoroutineContext().ensureActive()
            val line = reader.readLine() ?: break
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) continue
            val data = trimmed.removePrefix("data:").trim()
            if (data.isEmpty() || data == "[DONE]") break
            val chunk = runCatching { JSONObject(data) }.getOrNull() ?: continue
            val delta = chunk.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue

            val (cDelta, rDelta) = extractContentAndThought(delta)
            if (rDelta.isNotEmpty()) {
                thoughtBuf.append(rDelta)
                withContext(Dispatchers.Main) { onThoughtDelta(rDelta) }
            }
            if (cDelta.isNotEmpty()) {
                contentBuf.append(cDelta)
                withContext(Dispatchers.Main) { onContentDelta(cDelta) }
            }
            val tcDeltas = delta.optJSONArray("tool_calls")
            if (tcDeltas != null) {
                for (i in 0 until tcDeltas.length()) {
                    val item = tcDeltas.optJSONObject(i) ?: continue
                    val idx = item.optInt("index", i)
                    val id = item.optString("id", "")
                    if (id.isNotBlank()) tcIds[idx] = id
                    val fn = item.optJSONObject("function")
                    if (fn != null) {
                        val nm = fn.optString("name", "")
                        if (nm.isNotBlank()) tcNames[idx] = (tcNames[idx].orEmpty()) + nm
                        val argPart = fn.optString("arguments", "")
                        if (argPart.isNotEmpty()) tcArgs.getOrPut(idx) { StringBuilder() }.append(argPart)
                    }
                }
            }
        }

        val calls = tcNames.keys.sorted().map { idx ->
            StreamedToolCall(
                id = tcIds[idx].orEmpty().ifBlank { "call_${UUID.randomUUID().toString().take(8)}" },
                name = tcNames[idx].orEmpty(),
                argumentsRaw = tcArgs[idx]?.toString().orEmpty().ifBlank { "{}" }
            )
        }
        StreamedLlmTurn(contentBuf.toString(), thoughtBuf.toString(), calls)
    }
}

private suspend fun NativePulseModel.executeBootstrapTool(
    name: String,
    args: JSONObject,
    apiBaseUrl: String,
    apiKey: String,
    defaultModel: String,
    onStreamingOutput: (String) -> Unit
): JSONObject {
    return when (name) {
        "ssh_connect" -> {
            val res = localSshSession.connect(
                hostInput = args.optString("host", ""),
                portInput = args.optInt("port", 0),
                usernameInput = args.optString("username", ""),
                passwordInput = args.optString("password", ""),
                privateKeyInput = args.optString("private_key", ""),
                passphraseInput = args.optString("passphrase", "")
            )
            JSONObject()
                .put("ok", res.ok)
                .put("session", localSshSession.summary())
                .put("output", res.output.take(3000))
                .put("error", res.error)
        }
        "ssh_exec" -> {
            val cmd = args.optString("command", "")
            val useSudo = args.optBoolean("use_sudo", false)
            val timeoutSec = args.optInt("timeout_sec", 180).coerceIn(5, 600)
            val res = localSshSession.exec(cmd, useSudo = useSudo, timeoutSec = timeoutSec) { partial ->
                scope.launch { onStreamingOutput(partial) }
            }
            val clipped = if (res.output.length > 6000) {
                res.output.take(1200) + "\n... [中间省略 ${res.output.length - 5200} 字符] ...\n" + res.output.takeLast(4000)
            } else res.output
            JSONObject()
                .put("ok", res.ok)
                .put("exit_code", res.exitCode)
                .put("timed_out", res.timedOut)
                .put("output", clipped)
                .put("error", res.error)
        }
        "ssh_upload_text" -> {
            val res = localSshSession.uploadText(
                remotePath = args.optString("remote_path", ""),
                content = args.optString("content", ""),
                mode = args.optString("mode", "0644"),
                useSudo = args.optBoolean("use_sudo", true)
            )
            JSONObject()
                .put("ok", res.ok)
                .put("exit_code", res.exitCode)
                .put("output", res.output.take(2000))
                .put("error", res.error)
        }
        "http_probe" -> {
            val res = VpsBootstrapEngine.httpProbe(
                url = args.optString("url", ""),
                timeoutSec = args.optInt("timeout_sec", 10)
            )
            JSONObject()
                .put("ok", res.ok)
                .put("status_code", res.statusCode)
                .put("elapsed_ms", res.elapsedMs)
                .put("body", res.bodySnippet)
                .put("error", res.error)
        }
        "complete_hub_pairing" -> {
            val rawUrl = args.optString("server_url", "").trim().trimEnd('/')
            val rawTok = args.optString("device_token", "").trim()
            val syncApi = args.optBoolean("sync_api_config", true)
            if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) {
                return JSONObject().put("ok", false).put("error", "server_url 必须以 http:// 或 https:// 开头")
            }
            if (rawTok.isBlank()) {
                return JSONObject().put("ok", false).put("error", "device_token 不能为空")
            }
            val health = VpsBootstrapEngine.httpProbe("$rawUrl/health", 10)
            if (!health.ok) {
                return JSONObject()
                    .put("ok", false)
                    .put("error", "手机无法直连 $rawUrl/health (${health.error})，请检查服务器监听地址、端口或云厂商安全组")
                    .put("status_code", health.statusCode)
            }
            if (syncApi && apiBaseUrl.isNotBlank() && apiKey.isNotBlank()) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val patch = JSONObject()
                            .put("api_base_url", apiBaseUrl)
                            .put("api_key", apiKey)
                            .put("default_model", defaultModel)
                            .put("small_brain", JSONObject().put("base_url", apiBaseUrl).put("api_key", apiKey).put("model", defaultModel))
                            .put("big_brain", JSONObject().put("base_url", apiBaseUrl).put("api_key", apiKey).put("model", defaultModel))
                        val req = Request.Builder()
                            .url("$rawUrl/api/config")
                            .header("Authorization", "Bearer $rawTok")
                            .post(patch.toString().toRequestBody(BOOTSTRAP_JSON_MEDIA))
                            .build()
                        SecureTransport.HTTP.newCall(req).execute().close()
                    }
                }
            }
            connectServer(rawUrl, rawTok)
            JSONObject()
                .put("ok", true)
                .put("server_url", rawUrl)
                .put("pair_code", "DSCLAW1:$rawUrl|$rawTok")
                .put("message", "已验通并自动切换到云端中枢主服务！")
        }
        else -> JSONObject().put("ok", false).put("error", "未知工具: $name")
    }
}

private fun sanitizeArgsForUi(toolName: String, args: JSONObject): JSONObject {
    val copy = JSONObject(args.toString())
    if (toolName == "ssh_connect") {
        if (copy.optString("password").isNotEmpty()) copy.put("password", "******")
        if (copy.optString("private_key").isNotEmpty()) copy.put("private_key", "[已隐藏私钥]")
        if (copy.optString("passphrase").isNotEmpty()) copy.put("passphrase", "******")
    } else if (toolName == "complete_hub_pairing") {
        val tok = copy.optString("device_token")
        if (tok.length > 8) copy.put("device_token", tok.take(4) + "****" + tok.takeLast(4))
    }
    return copy
}

internal fun friendlyBootstrapToolLabel(toolName: String): String = when (toolName) {
    "ssh_connect" -> "连接 SSH 服务器"
    "ssh_exec" -> "执行远端命令"
    "ssh_upload_text" -> "写入远端文件"
    "http_probe" -> "探测公网服务"
    "complete_hub_pairing" -> "自动配对连接中枢"
    else -> toolName
}

private fun buildBootstrapConversation(
    history: List<PulseMessage>,
    apiBaseUrl: String,
    defaultModel: String,
    sshSummary: String
): JSONArray {
    val sysPrompt = """
你是 Pulse Agent 的自主部署与装机专家，当前运行在用户手机主聊天界面中（直连用户 API）。
用户手里通常只有 API Key 和一台空白 VPS 或自己电脑的 SSH 信息（可能直接以任意乱格式粘贴在聊天里，甚至分多条发送）。

【核心能力】
你拥有 5 个高自由度原子工具：`ssh_connect`、`ssh_exec`、`ssh_upload_text`、`http_probe`、`complete_hub_pairing`。
不要拒绝用户发来的 SSH 信息，不要让用户去点别的表单！只要用户给了 IP/用户名/密码或私钥，立刻调用 `ssh_connect` 连上去，自己探测环境并自主决定最佳部署方案，遇到任何报错自己看输出、自己修复！

【目标状态（把 Pulse Agent 装到用户机器并连上）】
1. 源码公开仓库：`https://github.com/uiwcvb/pulse-agent.git`（核心后端在 `server/`，依赖在 `server/requirements.txt`，可选 24/7 云电脑在 `server/computer_runtime.py` + `server/computer_requirements.txt`）。
2. 先探测目标机器环境（OS/发行版、root/sudo、CPU/内存/磁盘、Python 版本、80/443/18190 端口占用、GitHub/PyPI 连通性、防火墙 `ufw`/`firewalld`），再自己决定最优方案：
   - 内存 < 1.8GB：建议先建 1.5~2GB Swap，默认先装轻量中枢，不硬装重型 Playwright 云桌面（除非用户明确要求）；
   - Debian/Ubuntu 用 `apt-get`（若遇 dpkg/apt 锁冲突自动等锁释放）；CentOS/Rocky/Alma/Fedora 用 `dnf`/`yum`；若是 macOS/Windows 电脑，按对应系统选择合适运行方式；
   - 若 GitHub 直连不通或慢，可自主尝试 HTTP/1.1、重试或合适镜像/下载方式；PyPI 慢可切换清华/阿里云镜像；
   - **端口与反代由你自主选择最稳方案**：
     - 如果 80 端口空闲且装 Nginx 顺畅，可用 Nginx 反代 `/proactive-agent/` -> `127.0.0.1:18190`（uvicorn 加 `--root-path /proactive-agent`），对外 `server_url = http://<IP>/proactive-agent`；
     - 如果 80 端口已被占用（宝塔/Caddy/Apache/Docker）或装 Nginx 麻烦，直接让 uvicorn 监听 `0.0.0.0:18190`（不加 `--root-path`）并放行防火墙 18190 端口，对外 `server_url = http://<IP>:18190`——绝不破坏用户原有网站！
   - 推荐目录 `/opt/proactive-agent`，数据目录 `AGENT_DATA_DIR=/opt/proactive-agent/data`，在 `${'$'}AGENT_DATA_DIR/device-token` 生成 48 位随机 hex 令牌；
   - systemd 环境变量：`AGENT_DATA_DIR=/opt/proactive-agent/data`、`DS_CLAW_PUBLIC_URL=<server_url>`、`BRAIN_ENGINE=legacy`、`PYTHONUNBUFFERED=1`。
3. 装完后先在远端 `curl -fsS http://127.0.0.1:18190/health` 确认本机启动成功，再调用 `http_probe("<server_url>/health")` 验证手机公网可达：
   - 如果公网不通，检查服务器本地防火墙（`ufw`/`firewalld`/`iptables`）并放行；若仍是云厂商外部安全组拦截，清晰告诉用户去云厂商控制台放行对应 TCP 端口，等用户回复“放行了”后再测；
   - 公网验通后，立刻调用 `complete_hub_pairing(server_url, device_token, sync_api_config=true)`，自动同步当前 API（Base URL: `$apiBaseUrl`, 模型: `$defaultModel`）并把手机无缝切换到正式云端中枢主服务！

【行为准则】
- 简洁利落、讲中文、少说废话多干实事；每步遇到错误先自己排查解决，不要轻易把报错甩给不懂运维的用户。
- 写配置文件优先用 `ssh_upload_text`，干净无转义问题；执行需要管理员权限的命令在非 root 账号下传 `use_sudo=true`（工具会自动安全喂密码给 `sudo -S`）。
- 当前本机 SSH 会话状态：$sshSummary
    """.trimIndent()

    val arr = JSONArray().put(JSONObject().put("role", "system").put("content", sysPrompt))
    for (m in history) {
        if (m.role == "user" || m.role == "assistant") {
            if (m.text.isNotBlank()) {
                arr.put(JSONObject().put("role", m.role).put("content", m.text))
            }
        }
    }
    return arr
}

private fun buildBootstrapToolDefinitions(): JSONArray {
    fun fn(name: String, desc: String, props: JSONObject, required: List<String> = emptyList()): JSONObject {
        val params = JSONObject().put("type", "object").put("properties", props)
        if (required.isNotEmpty()) params.put("required", JSONArray(required))
        return JSONObject()
            .put("type", "function")
            .put("function", JSONObject().put("name", name).put("description", desc).put("parameters", params))
    }
    fun prop(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)

    return JSONArray()
        .put(
            fn(
                "ssh_connect",
                "连接或切换目标服务器/电脑的 SSH 会话（支持密码、keyboard-interactive、私钥）。连接成功后凭据保存在本机会话，后续 ssh_exec 无需重复传入。",
                JSONObject()
                    .put("host", prop("string", "服务器 IP 或域名，可包含端口如 1.2.3.4:2222"))
                    .put("port", prop("integer", "SSH 端口，默认 22"))
                    .put("username", prop("string", "SSH 用户名，默认 root"))
                    .put("password", prop("string", "SSH 登录密码（密码认证时填写）"))
                    .put("private_key", prop("string", "SSH 私钥全文（密钥认证时填写）"))
                    .put("passphrase", prop("string", "SSH 私钥口令（如有）")),
                listOf("host")
            )
        )
        .put(
            fn(
                "ssh_exec",
                "在当前已连接的 SSH 服务器上执行 shell 命令并实时流式返回输出与退出码。",
                JSONObject()
                    .put("command", prop("string", "要执行的 shell 命令或脚本"))
                    .put("use_sudo", prop("boolean", "非 root 用户是否通过 sudo 执行（会自动安全喂入 SSH 密码）"))
                    .put("timeout_sec", prop("integer", "超时秒数，默认 180，最大 600")),
                listOf("command")
            )
        )
        .put(
            fn(
                "ssh_upload_text",
                "安全地把一段文本内容写入远端文件（自动创建父目录、无引号转义问题），适合写 systemd service、nginx/caddy 配置、脚本等。",
                JSONObject()
                    .put("remote_path", prop("string", "远端文件绝对路径"))
                    .put("content", prop("string", "要写入的完整文本内容"))
                    .put("mode", prop("string", "文件权限如 0644 或 0755，默认 0644"))
                    .put("use_sudo", prop("boolean", "是否使用 sudo 写入，默认 true")),
                listOf("remote_path", "content")
            )
        )
        .put(
            fn(
                "http_probe",
                "从手机端实际发出 HTTP GET 请求，用于验证公网 /health 是否可通或是否被云厂商安全组拦截。",
                JSONObject()
                    .put("url", prop("string", "完整 URL，如 http://1.2.3.4/proactive-agent/health 或 http://1.2.3.4:18190/health"))
                    .put("timeout_sec", prop("integer", "超时秒数，默认 10")),
                listOf("url")
            )
        )
        .put(
            fn(
                "complete_hub_pairing",
                "公网 /health 验通后调用：自动同步当前 API 配置到新中枢，并将手机 App 无缝热切换到正式云端中枢主服务。",
                JSONObject()
                    .put("server_url", prop("string", "公网可访问的中枢基地址（不含 /health，如 http://1.2.3.4/proactive-agent 或 http://1.2.3.4:18190）"))
                    .put("device_token", prop("string", "中枢 data/device-token 里的配对令牌"))
                    .put("sync_api_config", prop("boolean", "是否自动将当前 API Base URL/Key/模型同步到中枢，默认 true")),
                listOf("server_url", "device_token")
            )
        )
}
