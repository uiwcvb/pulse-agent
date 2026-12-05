package dev.bubuki.proactive

import android.util.Base64
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Properties
import java.util.concurrent.TimeUnit

internal data class BootstrapProviderPreset(
    val id: String,
    val label: String,
    val baseUrl: String,
    val defaultModel: String,
    val hint: String
)

internal data class SshExecResult(
    val ok: Boolean,
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false,
    val error: String = ""
)

internal data class HttpProbeResult(
    val ok: Boolean,
    val statusCode: Int,
    val elapsedMs: Long,
    val bodySnippet: String,
    val error: String = ""
)

/**
 * [Module] VpsBootstrapEngine
 * [Responsibility]
 * 1. Direct OpenAI-compatible API helpers (`normalizeBaseUrl`, `fetchModelsDirect`, `verifyApiKeyDirect`).
 * 2. Resilient persistent JSch SSH controller (`SshSessionController`) with `UIKeyboardInteractive`,
 *    KeepAlive, streaming stdout/stderr callbacks, coroutine cancellation, `sudo -S` password piping,
 *    and safe Base64 file upload (`uploadText`).
 * 3. Direct phone-side `httpProbe` for verifying real public reachability / firewall rules.
 */
internal object VpsBootstrapEngine {
    val PROVIDER_PRESETS = listOf(
        BootstrapProviderPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", "高性价比日常+推理"),
        BootstrapProviderPreset("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-large-latest", "高速多语言与代码"),
        BootstrapProviderPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "deepseek/deepseek-chat-v3-0324", "多模型聚合网关"),
        BootstrapProviderPreset("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3", "国内高速节点"),
        BootstrapProviderPreset("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash", "Google 多模态"),
        BootstrapProviderPreset("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4.1-mini", "官方接口"),
        BootstrapProviderPreset("custom", "自定义", "", "", "任意 OpenAI 兼容接口")
    )

    private val NON_CHAT_MODEL_TOKENS = listOf(
        "embed", "ocr", "tts", "whisper", "moderation", "rerank", "audio", "speech", "image", "dall-e", "transcribe"
    )
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    fun normalizeBaseUrl(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (u.endsWith("/chat/completions", ignoreCase = true)) {
            u = u.substring(0, u.length - "/chat/completions".length).trimEnd('/')
        } else if (u.endsWith("/models", ignoreCase = true)) {
            u = u.substring(0, u.length - "/models".length).trimEnd('/')
        }
        return u
    }

    fun parseModelIdsFromJson(rawBody: String): List<String> {
        val root = runCatching { JSONObject(rawBody) }.getOrNull() ?: return emptyList()
        val data = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return emptyList()
        val seen = LinkedHashSet<String>()
        for (i in 0 until data.length()) {
            val item = data.opt(i)
            val id = when (item) {
                is JSONObject -> item.optString("id", item.optString("name", "")).trim()
                is String -> item.trim()
                else -> ""
            }
            if (id.isNotEmpty()) seen.add(id)
        }
        val chatFirst = mutableListOf<String>()
        val otherModels = mutableListOf<String>()
        for (id in seen) {
            val low = id.lowercase()
            if (NON_CHAT_MODEL_TOKENS.any { tok -> low.contains(tok) }) otherModels.add(id)
            else chatFirst.add(id)
        }
        return chatFirst + otherModels
    }

    fun inferPresetForKey(apiKey: String): BootstrapProviderPreset? {
        val k = apiKey.trim()
        return when {
            k.startsWith("sk-or-") -> PROVIDER_PRESETS.first { it.id == "openrouter" }
            k.startsWith("AIza") -> PROVIDER_PRESETS.first { it.id == "gemini" }
            else -> null
        }
    }

    fun parsePairCode(raw: String): Pair<String, String>? {
        var clean = raw.trim()
        if (clean.isEmpty()) return null
        if (clean.startsWith("DSCLAW1:", ignoreCase = true)) {
            clean = clean.substring("DSCLAW1:".length).trim()
        }
        val sep = clean.lastIndexOf('|')
        if (sep <= 0 || sep >= clean.length - 1) return null
        val url = clean.substring(0, sep).trim().trimEnd('/')
        val tok = clean.substring(sep + 1).trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        if (tok.isEmpty()) return null
        return url to tok
    }

    suspend fun fetchModelsDirect(
        baseUrl: String,
        apiKey: String
    ): Pair<List<String>, String> = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val cleanKey = apiKey.trim()
        if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
            return@withContext emptyList<String>() to "请先填写有效的 API Base URL（以 http:// 或 https:// 开头）"
        }
        if (cleanKey.isBlank()) {
            return@withContext emptyList<String>() to "请先填写 API Key 再获取模型列表"
        }
        val client = SecureTransport.HTTP.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
        try {
            val modReq = Request.Builder()
                .url("$cleanBase/models")
                .header("Authorization", "Bearer $cleanKey")
                .get()
                .build()
            client.newCall(modReq).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val ids = parseModelIdsFromJson(txt)
                    if (ids.isEmpty()) {
                        return@withContext emptyList<String>() to "接口已连通，但未返回模型列表，请手动填写模型名"
                    }
                    return@withContext ids to "已获取 ${ids.size} 个可用模型，点选即可使用"
                }
                if (resp.code == 401 || resp.code == 403) {
                    return@withContext emptyList<String>() to "API Key 无效或无权限 (HTTP ${resp.code})"
                }
                val errMsg = runCatching {
                    JSONObject(txt).optJSONObject("error")?.optString("message").orEmpty()
                }.getOrDefault("")
                return@withContext emptyList<String>() to (errMsg.ifBlank { "获取模型列表失败 (HTTP ${resp.code})" })
            }
        } catch (e: Exception) {
            return@withContext emptyList<String>() to "请求 /models 失败：${PulseErrors.safeError(e)}"
        }
    }

    /**
     * Real verification: resolves model via /models if blank, then sends a minimal
     * `max_tokens=1` /chat/completions probe so invalid or unavailable model IDs fail fast.
     */
    suspend fun verifyApiKeyDirect(
        baseUrl: String,
        apiKey: String,
        preferredModel: String
    ): Triple<Boolean, String, String> = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val cleanKey = apiKey.trim()
        var resolvedModel = preferredModel.trim()
        if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
            return@withContext Triple(false, resolvedModel, "请填写有效的 API Base URL")
        }
        if (cleanKey.isBlank()) {
            return@withContext Triple(false, resolvedModel, "请先填写 API Key")
        }
        val client = SecureTransport.HTTP.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()

        if (resolvedModel.isBlank()) {
            val (ids, msg) = fetchModelsDirect(cleanBase, cleanKey)
            if (ids.isNotEmpty()) {
                resolvedModel = ids.first()
            } else if (msg.contains("HTTP 401") || msg.contains("HTTP 403")) {
                return@withContext Triple(false, "", msg)
            } else {
                resolvedModel = "deepseek-chat"
            }
        }

        try {
            val bodyJson = JSONObject()
                .put("model", resolvedModel)
                .put("max_tokens", 4)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "hi")))
            val chatReq = Request.Builder()
                .url("$cleanBase/chat/completions")
                .header("Authorization", "Bearer $cleanKey")
                .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(chatReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    return@withContext Triple(true, resolvedModel, "接口与模型验证通过 ($resolvedModel)")
                }
                val errMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                }.getOrDefault("")
                val friendly = when (resp.code) {
                    401, 403 -> "API Key 无效或无权访问该模型 (HTTP ${resp.code})"
                    404 -> "模型「$resolvedModel」不存在或路径错误，请点上方「获取模型列表」重选"
                    else -> errMsg.ifBlank { "模型探针失败 HTTP ${resp.code}" }
                }
                Triple(false, resolvedModel, friendly)
            }
        } catch (e: Exception) {
            Triple(false, resolvedModel, "直连接口失败：${PulseErrors.safeError(e)}")
        }
    }

    suspend fun httpProbe(url: String, timeoutSec: Int = 10): HttpProbeResult = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return@withContext HttpProbeResult(false, 0, 0L, "", "URL 必须以 http:// 或 https:// 开头")
        }
        val t0 = System.currentTimeMillis()
        val tSec = timeoutSec.coerceIn(3, 30).toLong()
        val client = SecureTransport.HTTP.newBuilder()
            .connectTimeout(tSec, TimeUnit.SECONDS)
            .readTimeout(tSec, TimeUnit.SECONDS)
            .callTimeout(tSec + 3, TimeUnit.SECONDS)
            .build()
        try {
            val req = Request.Builder().url(cleanUrl).get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty().take(500)
                HttpProbeResult(
                    ok = resp.isSuccessful,
                    statusCode = resp.code,
                    elapsedMs = System.currentTimeMillis() - t0,
                    bodySnippet = body,
                    error = if (resp.isSuccessful) "" else "HTTP ${resp.code}"
                )
            }
        } catch (e: Exception) {
            HttpProbeResult(
                ok = false,
                statusCode = 0,
                elapsedMs = System.currentTimeMillis() - t0,
                bodySnippet = "",
                error = PulseErrors.safeError(e)
            )
        }
    }

    internal fun cleanSshHost(raw: String): Pair<String, Int?> {
        var h = raw.trim()
        h = h.removePrefix("ssh://").removePrefix("http://").removePrefix("https://")
        h = h.substringBefore('/')
        if (h.contains('@')) h = h.substringAfterLast('@')
        val colonIdx = h.lastIndexOf(':')
        if (colonIdx > 0 && !h.startsWith("[")) {
            val maybePort = h.substring(colonIdx + 1).toIntOrNull()
            if (maybePort != null && maybePort in 1..65535) {
                return h.substring(0, colonIdx).trim() to maybePort
            }
        }
        return h.trim() to null
    }
}

/**
 * Persistent, reconnectable JSch SSH session used by the local self-bootstrap Agent.
 * Supports password, keyboard-interactive PAM, OpenSSH/PEM private keys, KeepAlive,
 * streaming stdout/stderr callbacks, coroutine cancellation, and automatic `sudo -S`.
 */
internal class SshSessionController {
    private val lock = Any()
    @Volatile private var session: Session? = null
    @Volatile private var activeChannel: ChannelExec? = null

    @Volatile var host: String = ""; private set
    @Volatile var port: Int = 22; private set
    @Volatile var username: String = "root"; private set
    @Volatile private var savedPassword: String = ""
    @Volatile private var savedPrivateKey: String = ""
    @Volatile private var savedPassphrase: String = ""

    fun isConnected(): Boolean = session?.isConnected == true

    fun summary(): String = if (host.isBlank()) "未连接" else "$username@$host:$port (${if (isConnected()) "已连接" else "待重连"})"

    fun abortRunningCommand() {
        runCatching { activeChannel?.disconnect() }
    }

    fun disconnect() {
        synchronized(lock) {
            runCatching { activeChannel?.disconnect() }
            activeChannel = null
            runCatching { session?.disconnect() }
            session = null
        }
    }

    suspend fun connect(
        hostInput: String = "",
        portInput: Int = 0,
        usernameInput: String = "",
        passwordInput: String = "",
        privateKeyInput: String = "",
        passphraseInput: String = ""
    ): SshExecResult = withContext(Dispatchers.IO) {
        val (parsedHost, embeddedPort) = if (hostInput.isNotBlank()) VpsBootstrapEngine.cleanSshHost(hostInput) else (host to null)
        val nextHost = parsedHost.ifBlank { host }.trim()
        val nextPort = when {
            portInput in 1..65535 -> portInput
            embeddedPort != null -> embeddedPort
            port in 1..65535 -> port
            else -> 22
        }
        val nextUser = usernameInput.trim().ifBlank { username.ifBlank { "root" } }
        val nextPass = if (passwordInput.isNotEmpty()) passwordInput else savedPassword
        val nextKey = if (privateKeyInput.isNotBlank()) privateKeyInput.trim() else savedPrivateKey
        val nextPassphrase = if (passphraseInput.isNotEmpty()) passphraseInput else savedPassphrase

        if (nextHost.isBlank()) {
            return@withContext SshExecResult(false, -1, "", error = "缺少服务器 IP 或域名")
        }
        if (nextPass.isEmpty() && nextKey.isBlank()) {
            return@withContext SshExecResult(false, -1, "", error = "缺少 SSH 登录密码或私钥")
        }

        host = nextHost
        port = nextPort
        username = nextUser
        savedPassword = nextPass
        savedPrivateKey = nextKey
        savedPassphrase = nextPassphrase

        try {
            openFreshSessionLocked()
            val probe = exec("uname -a 2>/dev/null || ver; whoami 2>/dev/null || true", useSudo = false, timeoutSec = 15)
            SshExecResult(
                ok = true,
                exitCode = probe.exitCode,
                output = "已连接 $nextUser@$nextHost:$nextPort\n${probe.output.trim()}"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SshExecResult(false, -1, "", error = humanizeSshError(e, nextHost, nextPort, nextUser))
        }
    }

    private fun openFreshSessionLocked(): Session {
        synchronized(lock) {
            runCatching { session?.disconnect() }
            val jsch = JSch()
            if (savedPrivateKey.isNotBlank()) {
                val privBytes = savedPrivateKey.toByteArray(StandardCharsets.UTF_8)
                val passBytes = if (savedPassphrase.isNotEmpty()) savedPassphrase.toByteArray(StandardCharsets.UTF_8) else null
                jsch.addIdentity("pulse-bootstrap", privBytes, null, passBytes)
            }
            val sess = jsch.getSession(username, host, port)
            if (savedPassword.isNotEmpty()) {
                sess.setPassword(savedPassword.toByteArray(StandardCharsets.UTF_8))
            }
            sess.userInfo = object : UserInfo, UIKeyboardInteractive {
                override fun getPassphrase(): String? = savedPassphrase.ifEmpty { null }
                override fun getPassword(): String? = savedPassword.ifEmpty { null }
                override fun promptPassword(message: String?): Boolean = savedPassword.isNotEmpty()
                override fun promptPassphrase(message: String?): Boolean = savedPassphrase.isNotEmpty()
                override fun promptYesNo(message: String?): Boolean = true
                override fun showMessage(message: String?) {}
                override fun promptKeyboardInteractive(
                    destination: String?,
                    name: String?,
                    instruction: String?,
                    prompt: Array<out String>?,
                    echo: BooleanArray?
                ): Array<String>? {
                    if (prompt == null || savedPassword.isEmpty()) return null
                    return Array(prompt.size) { savedPassword }
                }
            }
            val cfg = Properties()
            cfg["StrictHostKeyChecking"] = "no"
            cfg["PreferredAuthentications"] = "publickey,password,keyboard-interactive"
            cfg["TCPKeepAlive"] = "yes"
            sess.setConfig(cfg)
            sess.serverAliveInterval = 15_000
            sess.serverAliveCountMax = 6
            sess.connect(20_000)
            session = sess
            return sess
        }
    }

    private fun ensureSession(): Session {
        val cur = session
        if (cur != null && cur.isConnected) return cur
        if (host.isBlank()) throw IllegalStateException("尚未连接 SSH，请先调用 ssh_connect")
        return openFreshSessionLocked()
    }

    suspend fun exec(
        command: String,
        useSudo: Boolean = false,
        timeoutSec: Int = 180,
        onOutputChunk: ((String) -> Unit)? = null
    ): SshExecResult = withContext(Dispatchers.IO) {
        val cleanCmd = command.trim()
        if (cleanCmd.isEmpty()) return@withContext SshExecResult(false, -1, "", error = "命令不能为空")
        val sess = try {
            ensureSession()
        } catch (e: Exception) {
            return@withContext SshExecResult(false, -1, "", error = humanizeSshError(e, host, port, username))
        }

        val finalCmd = if (useSudo && username != "root") {
            val cmdB64 = Base64.encodeToString(cleanCmd.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
            if (savedPassword.isNotEmpty()) {
                val passB64 = Base64.encodeToString((savedPassword + "\n").toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                "printf '%s' '$passB64' | base64 -d | sudo -S -p '' sh -c \"printf '%s' '$cmdB64' | base64 -d | bash\""
            } else {
                "sudo -n sh -c \"printf '%s' '$cmdB64' | base64 -d | bash\""
            }
        } else {
            val cmdB64 = Base64.encodeToString(cleanCmd.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
            "printf '%s' '$cmdB64' | base64 -d | bash 2>&1 || printf '%s' '$cmdB64' | base64 -d | sh 2>&1"
        }

        val channel = sess.openChannel("exec") as ChannelExec
        activeChannel = channel
        val outBuf = ByteArrayOutputStream()
        try {
            channel.setCommand(finalCmd)
            channel.inputStream = null
            channel.setErrStream(outBuf)
            val stdout = channel.inputStream
            channel.connect(20_000)

            val deadline = System.currentTimeMillis() + timeoutSec.coerceIn(5, 600) * 1000L
            val buf = ByteArray(4096)
            var lastNotifyAt = 0L
            var timedOut = false
            while (true) {
                currentCoroutineContext().ensureActive()
                var readAny = false
                while (stdout.available() > 0) {
                    val n = stdout.read(buf)
                    if (n <= 0) break
                    outBuf.write(buf, 0, n)
                    readAny = true
                }
                if (readAny && onOutputChunk != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastNotifyAt >= 280L) {
                        lastNotifyAt = now
                        onOutputChunk(outBuf.toString(StandardCharsets.UTF_8.name()))
                    }
                }
                if (channel.isClosed) {
                    if (stdout.available() > 0) continue
                    break
                }
                if (System.currentTimeMillis() >= deadline) {
                    timedOut = true
                    break
                }
                Thread.sleep(120)
            }
            val text = outBuf.toString(StandardCharsets.UTF_8.name())
            onOutputChunk?.invoke(text)
            val rc = if (channel.isClosed) channel.exitStatus else -1
            SshExecResult(
                ok = !timedOut && rc == 0,
                exitCode = rc,
                output = text,
                timedOut = timedOut,
                error = when {
                    timedOut -> "命令执行超过 ${timeoutSec} 秒超时"
                    rc != 0 -> "命令退出码 $rc"
                    else -> ""
                }
            )
        } catch (e: CancellationException) {
            runCatching { channel.disconnect() }
            throw e
        } catch (e: Exception) {
            SshExecResult(false, -1, outBuf.toString(StandardCharsets.UTF_8.name()), error = humanizeSshError(e, host, port, username))
        } finally {
            runCatching { channel.disconnect() }
            if (activeChannel === channel) activeChannel = null
        }
    }

    suspend fun uploadText(
        remotePath: String,
        content: String,
        mode: String = "0644",
        useSudo: Boolean = true
    ): SshExecResult {
        val cleanPath = remotePath.trim()
        if (cleanPath.isEmpty()) return SshExecResult(false, -1, "", error = "remote_path 不能为空")
        val pathB64 = Base64.encodeToString(cleanPath.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val contentB64 = Base64.encodeToString(content.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val cleanMode = mode.trim().ifBlank { "0644" }.filter { it.isDigit() }.take(4).ifBlank { "0644" }
        val script = """
            set -eu
            TARGET=${'$'}(printf '%s' '$pathB64' | base64 -d)
            mkdir -p "${'$'}(dirname "${'$'}TARGET")"
            printf '%s' '$contentB64' | base64 -d > "${'$'}TARGET"
            chmod $cleanMode "${'$'}TARGET"
            echo "UPLOADED:${'$'}TARGET (${content.toByteArray(StandardCharsets.UTF_8).size} bytes)"
        """.trimIndent()
        return exec(script, useSudo = useSudo, timeoutSec = 30)
    }

    private fun humanizeSshError(e: Exception, h: String, p: Int, u: String): String {
        val raw = e.message.orEmpty()
        return when {
            raw.contains("Auth fail", ignoreCase = true) || raw.contains("Auth cancel", ignoreCase = true) ->
                "SSH 认证失败 ($u@$h:$p)：用户名、密码或私钥不正确，或服务器禁用了密码登录"
            raw.contains("UnknownHost", ignoreCase = true) ->
                "无法解析服务器地址「$h」，请检查 IP 或域名是否正确"
            raw.contains("Connection refused", ignoreCase = true) ->
                "连接被拒绝 ($h:$p)：请确认服务器 SSH 端口是否为 $p 且 sshd 正在运行"
            raw.contains("timed out", ignoreCase = true) || raw.contains("timeout", ignoreCase = true) ->
                "连接超时 ($h:$p)：请检查服务器公网 IP、端口及云厂商安全组是否放行 $p"
            raw.contains("invalid privatekey", ignoreCase = true) ->
                "SSH 私钥格式无法识别，请确认粘贴了完整的 BEGIN ... PRIVATE KEY 到 END ... PRIVATE KEY 内容"
            else -> PulseErrors.safeError(e)
        }
    }
}
