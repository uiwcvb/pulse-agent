package dev.bubuki.proactive

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/**
 * [Module] CloudComputerOps
 * [Responsibility]
 * Cloud Computer v2 网络与文件传输操作扩展（NativePulseModel）：
 * 封装原生 tmux 终端抓屏与按键/命令发送、分层工作区目录浏览、文本阅读与原子保存、
 * 7 天回收站管理、分块二进制下载保存至手机 Downloads，以及系统文件选择器上传至云电脑。
 */

internal data class CloudTerminalState(
    val available: Boolean = true,
    val session: String = "agent",
    val sessions: List<String> = listOf("agent"),
    val cwd: String = "workspace",
    val command: String = "bash",
    val screen: String = ""
)

internal data class CloudFsEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val modifiedAt: Double,
    val ext: String,
    val isText: Boolean,
    val isImage: Boolean
)

internal data class CloudTreeSnapshot(
    val dir: String = "workspace",
    val parent: String = "",
    val sort: String = "mtime",
    val entries: List<CloudFsEntry> = emptyList(),
    val diskUsedGb: Double = 0.0,
    val diskTotalGb: Double = 0.0,
    val diskUsedPct: Double = 0.0,
    val trashCount: Int = 0
)

internal data class CloudTrashItem(
    val trashId: String,
    val name: String,
    val originalPath: String,
    val isDir: Boolean,
    val deletedAt: Double
)

internal fun formatHumanBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

internal fun NativePulseModel.setCloudDesktopTab(tab: String) {
    val clean = if (tab in listOf("terminal", "files", "screen")) tab else "terminal"
    ui = ui.copy(cloudDesktopTab = clean)
    if (clean == "screen") {
        startCloudDesktopStreamLoop(forceFull = ui.cloudDesktopFrame == null)
    }
}

internal fun NativePulseModel.setCloudDesktopFullscreen(full: Boolean) {
    ui = ui.copy(cloudDesktopFullscreen = full)
}

internal fun NativePulseModel.cloudDesktopDrag(
    normX1: Float,
    normY1: Float,
    normX2: Float,
    normY2: Float,
    durationMs: Int = 420
) {
    val cx1 = normX1.coerceIn(0f, 1f)
    val cy1 = normY1.coerceIn(0f, 1f)
    val cx2 = normX2.coerceIn(0f, 1f)
    val cy2 = normY2.coerceIn(0f, 1f)
    val x1 = (cx1 * 1279f).toInt()
    val y1 = (cy1 * 799f).toInt()
    val x2 = (cx2 * 1279f).toInt()
    val y2 = (cy2 * 799f).toInt()
    val clampedDur = durationMs.coerceIn(180, 2600)
    val needAutoTakeover = !ui.cloudDesktopUserControl
    ui = ui.copy(
        cloudDesktopTapNorm = cx2 to cy2,
        cloudDesktopUserControl = true
    )
    scope.launch {
        try {
            if (needAutoTakeover) {
                runCatching { request("POST", "/api/computer/takeover") }
            }
            val payload = JSONObject()
                .put("kind", "drag")
                .put("x", x1)
                .put("y", y1)
                .put("x2", x2)
                .put("y2", y2)
                .put("duration_ms", clampedDur)
                .put("include_frame", true)
            val res = request("POST", "/api/computer/input", payload)
            applyCloudDesktopPacket(res)
            val hasImg = res.optString("image").isNotBlank() || res.optString("frame").isNotBlank() || res.optString("screenshot").isNotBlank()
            if (!hasImg) refreshCloudDesktopFrame(forceFull = true)
        } catch (err: Exception) {
            toast("云电脑拖拽失败：${err.message?.take(60) ?: "请检查网络"}")
        } finally {
            delay(260)
            ui = ui.copy(cloudDesktopTapNorm = null)
        }
    }
}

internal suspend fun NativePulseModel.fetchCloudTerminal(session: String = "agent", lines: Int = 220): CloudTerminalState {
    val res = request("GET", "/api/computer/terminal/screen", query = JSONObject().put("session", session).put("lines", lines))
    return parseCloudTerminal(res)
}

internal suspend fun NativePulseModel.sendCloudTerminal(
    text: String = "",
    enter: Boolean = true,
    key: String = "",
    session: String = "agent"
): CloudTerminalState {
    val body = JSONObject()
        .put("text", text)
        .put("enter", enter)
        .put("key", key)
        .put("session", session)
        .put("lines", 220)
    val res = request("POST", "/api/computer/terminal/send", body = body)
    return parseCloudTerminal(res)
}

private fun parseCloudTerminal(res: JSONObject): CloudTerminalState {
    val arr = res.optJSONArray("sessions")
    val sessList = buildList {
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotBlank()) add(s)
            }
        }
    }.ifEmpty { listOf(res.optString("session", "agent").ifBlank { "agent" }) }
    return CloudTerminalState(
        available = res.optBoolean("available", true),
        session = res.optString("session", "agent").ifBlank { "agent" },
        sessions = sessList,
        cwd = res.optString("cwd", "workspace").ifBlank { "workspace" },
        command = res.optString("command", "bash"),
        screen = res.optString("screen", "")
    )
}

internal suspend fun NativePulseModel.fetchCloudTree(dir: String = "workspace", sort: String = "mtime"): CloudTreeSnapshot {
    val res = request("GET", "/api/computer/workspace/tree", query = JSONObject().put("dir", dir).put("sort", sort))
    val arr = res.optJSONArray("entries")
    val list = buildList {
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    CloudFsEntry(
                        name = o.optString("name"),
                        path = o.optString("path"),
                        isDir = o.optBoolean("is_dir", false),
                        size = o.optLong("size", 0L),
                        modifiedAt = o.optDouble("modified_at", 0.0),
                        ext = o.optString("ext"),
                        isText = o.optBoolean("is_text", false),
                        isImage = o.optBoolean("is_image", false)
                    )
                )
            }
        }
    }
    return CloudTreeSnapshot(
        dir = res.optString("dir", dir),
        parent = res.optString("parent", ""),
        sort = res.optString("sort", sort),
        entries = list,
        diskUsedGb = res.optDouble("disk_used_gb", 0.0),
        diskTotalGb = res.optDouble("disk_total_gb", 0.0),
        diskUsedPct = res.optDouble("disk_used_pct", 0.0),
        trashCount = res.optInt("trash_count", 0)
    )
}

internal suspend fun NativePulseModel.readCloudTextFile(path: String): JSONObject =
    request("GET", "/api/computer/workspace/text", query = JSONObject().put("path", path))

internal suspend fun NativePulseModel.writeCloudTextFile(path: String, content: String): JSONObject =
    request("POST", "/api/computer/workspace/write", body = JSONObject().put("path", path).put("content", content))

internal suspend fun NativePulseModel.createCloudDir(path: String): JSONObject =
    request("POST", "/api/computer/workspace/mkdir", body = JSONObject().put("path", path))

internal suspend fun NativePulseModel.deleteCloudItem(path: String, permanent: Boolean = false): JSONObject =
    request("DELETE", "/api/computer/workspace/item", query = JSONObject().put("path", path).put("permanent", permanent))

internal suspend fun NativePulseModel.fetchCloudTrash(): List<CloudTrashItem> {
    val res = request("GET", "/api/computer/trash")
    val arr = res.optJSONArray("items") ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                CloudTrashItem(
                    trashId = o.optString("trash_id"),
                    name = o.optString("name"),
                    originalPath = o.optString("original_path"),
                    isDir = o.optBoolean("is_dir", false),
                    deletedAt = o.optDouble("deleted_at", 0.0)
                )
            )
        }
    }
}

internal suspend fun NativePulseModel.restoreCloudTrash(trashId: String): JSONObject =
    request("POST", "/api/computer/trash/restore", body = JSONObject().put("trash_id", trashId))

internal suspend fun NativePulseModel.emptyCloudTrash(): JSONObject =
    request("POST", "/api/computer/trash/empty")

internal suspend fun NativePulseModel.downloadCloudFileBytes(path: String, maxBytes: Long = 16_000_000L): ByteArray {
    val out = ByteArrayOutputStream()
    var offset = 0
    var version: String? = null
    while (true) {
        val q = JSONObject().put("path", path).put("offset", offset).put("size", 262144)
        if (!version.isNullOrBlank()) q.put("version", version)
        val pkt = request("GET", "/api/computer/file", query = q)
        val total = pkt.optLong("size", 0L)
        if (total > maxBytes) throw IllegalStateException("文件过大（超过 ${maxBytes / (1024 * 1024)} MB）")
        val chunk = Base64.decode(pkt.optString("data", ""), Base64.DEFAULT)
        if (chunk.isNotEmpty()) out.write(chunk)
        offset = pkt.optInt("next_offset", offset + chunk.size)
        version = pkt.optString("version").ifBlank { version }
        if (pkt.optBoolean("eof", true) || chunk.isEmpty()) break
    }
    return out.toByteArray()
}

internal suspend fun NativePulseModel.saveCloudFileToDownloads(path: String, fileName: String): String {
    val bytes = downloadCloudFileBytes(path, maxBytes = 32_000_000L)
    val safeName = fileName.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "cloud_file" }
    return withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DSB")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = activity.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法创建系统下载文件")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Downloads/DSB/$safeName"
        } else {
            val dir = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "DSB").apply { mkdirs() }
            val dst = File(dir, safeName)
            dst.writeBytes(bytes)
            dst.absolutePath
        }
    }
}

internal suspend fun NativePulseModel.uploadUriToCloudWorkspace(uri: Uri): JSONObject {
    val pair = withContext(Dispatchers.IO) {
        val resolver = activity.contentResolver
        var displayName = "upload_${System.currentTimeMillis()}"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val n = cursor.getString(idx)?.trim().orEmpty()
                    if (n.isNotBlank()) displayName = n
                }
            }
        }
        val raw = resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
        if (raw.size > 18_000_000) throw IllegalStateException("单次上传不能超过 18 MB")
        displayName to raw
    }
    val body = JSONObject()
        .put("name", pair.first)
        .put("data", Base64.encodeToString(pair.second, Base64.NO_WRAP))
        .put("sha256", "")
    return request("POST", "/api/computer/upload", body = body)
}
