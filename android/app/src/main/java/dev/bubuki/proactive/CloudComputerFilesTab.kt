package dev.bubuki.proactive

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [Module] CloudComputerFilesTab
 * [Responsibility]
 * 云电脑 v2 原生文件与产物工作台：支持 workspace/downloads 分层浏览、按时间/大小/名称排序、
 * 文本与代码在线阅读编辑保存、图片高清预览、手机文件上传与下载保存，以及 7 天回收站还原/清空。
 */

@Composable
internal fun CloudComputerFilesTab(model: NativePulseModel, modifier: Modifier = Modifier) {
    val c = LocalPulsePalette.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf("workspace") } // workspace | downloads | trash
    var currentDir by remember { mutableStateOf("workspace") }
    var sortBy by remember { mutableStateOf("mtime") } // mtime | size | name
    var tree by remember { mutableStateOf(CloudTreeSnapshot()) }
    var trashItems by remember { mutableStateOf<List<CloudTrashItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf("") }

    // Text viewer/editor overlay state
    var viewerPath by remember { mutableStateOf<String?>(null) }
    var viewerName by remember { mutableStateOf("") }
    var viewerText by remember { mutableStateOf("") }
    var viewerEditing by remember { mutableStateOf(false) }
    var viewerSaving by remember { mutableStateOf(false) }

    // Image viewer overlay state
    var imageTitle by remember { mutableStateOf<String?>(null) }
    var imagePath by remember { mutableStateOf("") }
    var imageBmp by remember { mutableStateOf<ImageBitmap?>(null) }

    // Mkdir dialog state
    var showMkdir by remember { mutableStateOf(false) }
    var newDirName by remember { mutableStateOf("") }

    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    fun loadCurrent() {
        loading = true
        scope.launch {
            if (mode == "trash") {
                runCatching { model.fetchCloudTrash() }
                    .onSuccess { trashItems = it; errorMsg = ""; loading = false }
                    .onFailure { errorMsg = it.message?.take(80) ?: "加载回收站失败"; loading = false }
            } else {
                runCatching { model.fetchCloudTree(dir = currentDir, sort = sortBy) }
                    .onSuccess { tree = it; errorMsg = ""; loading = false }
                    .onFailure { errorMsg = it.message?.take(80) ?: "加载目录失败"; loading = false }
            }
        }
    }

    val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                model.toast("正在上传文件至云电脑…")
                runCatching { model.uploadUriToCloudWorkspace(uri) }
                    .onSuccess { res ->
                        model.toast("已上传至 ${res.optString("path", "workspace/uploads")}")
                        if (mode != "trash") loadCurrent()
                    }
                    .onFailure { model.toast("上传失败：${it.message?.take(60) ?: "请重试"}") }
            }
        }
    }

    LaunchedEffect(mode, currentDir, sortBy) { loadCurrent() }

    Box(modifier.fillMaxSize().background(c.bg)) {
        Column(Modifier.fillMaxSize()) {
            // Root tabs: 工作区 / 下载 / 回收站 + actions
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    Triple("workspace", "工作区", "workspace"),
                    Triple("downloads", "下载", "downloads"),
                    Triple("trash", if (tree.trashCount > 0) "回收站(${tree.trashCount})" else "回收站", "trash")
                ).forEach { (key, label, rootDir) ->
                    val sel = mode == key
                    Box(
                        Modifier.clip(RoundedCornerShape(10.dp))
                            .background(if (sel) c.accent.copy(alpha = 0.16f) else c.surface)
                            .border(0.5.dp, if (sel) c.accent else c.line, RoundedCornerShape(10.dp))
                            .iosPressScale(0.95f) {
                                mode = key
                                if (key != "trash") currentDir = rootDir
                            }.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(label, color = if (sel) c.accent else c.ink, fontSize = 12.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (mode != "trash") {
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(10.dp))
                            .iosPressScale(0.92f) { uploadPicker.launch("*/*") },
                        contentAlignment = Alignment.Center
                    ) { PulseIcon("upload", c.ink, Modifier.size(15.dp)) }
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(10.dp))
                            .iosPressScale(0.92f) { showMkdir = true; newDirName = "" },
                        contentAlignment = Alignment.Center
                    ) { PulseIcon("plus", c.ink, Modifier.size(15.dp)) }
                } else if (trashItems.isNotEmpty()) {
                    Box(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(c.warn.copy(alpha = 0.14f))
                            .border(0.5.dp, c.warn.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .iosPressScale(0.94f) {
                                scope.launch {
                                    runCatching { model.emptyCloudTrash() }
                                        .onSuccess { model.toast("已清空回收站"); loadCurrent() }
                                        .onFailure { model.toast("清空失败") }
                                }
                            }.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("清空", color = c.warn, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold) }
                }
                Box(
                    Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(10.dp))
                        .iosPressScale(0.92f) { loadCurrent() },
                    contentAlignment = Alignment.Center
                ) { PulseIcon("refresh", c.muted, Modifier.size(14.dp)) }
            }

            // Breadcrumb + Sort bar (workspace/downloads)
            if (mode != "trash") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (tree.parent.isNotBlank()) {
                        Row(
                            Modifier.clip(RoundedCornerShape(8.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(8.dp))
                                .iosPressScale(0.94f) { currentDir = tree.parent }.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            PulseIcon("back", c.ink, Modifier.size(12.dp))
                            Text("上级", color = c.ink, fontSize = 11.5.sp)
                        }
                    }
                    Text(
                        tree.dir,
                        Modifier.weight(1f),
                        color = c.muted, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    listOf("mtime" to "最新", "size" to "大小", "name" to "名称").forEach { (k, lbl) ->
                        val activeSort = sortBy == k
                        Text(
                            lbl,
                            Modifier.clip(RoundedCornerShape(8.dp))
                                .background(if (activeSort) c.fill else Color.Transparent)
                                .iosPressScale(0.94f) { sortBy = k }.padding(horizontal = 7.dp, vertical = 4.dp),
                            color = if (activeSort) c.ink else c.faint,
                            fontSize = 11.sp, fontWeight = if (activeSort) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }

            // Disk bar
            if (tree.diskTotalGb > 0) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val ratio = (tree.diskUsedPct / 100.0).toFloat().coerceIn(0f, 1f)
                    val barColor = if (tree.diskUsedPct >= 75.0) c.warn else c.accent
                    Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(c.fill)) {
                        Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(barColor))
                    }
                    Text(
                        "${String.format(Locale.US, "%.1f", tree.diskUsedGb)}/${String.format(Locale.US, "%.0f", tree.diskTotalGb)} GB (${String.format(Locale.US, "%.0f", tree.diskUsedPct)}%)",
                        color = c.faint, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace
                    )
                }
            }

            // Content list
            if (loading && tree.entries.isEmpty() && trashItems.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("正在读取目录…", color = c.muted, fontSize = 13.sp)
                }
            } else if (errorMsg.isNotBlank()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(errorMsg, color = c.warn, fontSize = 12.5.sp)
                }
            } else if (mode == "trash") {
                if (trashItems.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text("回收站为空（删除文件默认保留 7 天）", color = c.faint, fontSize = 12.5.sp)
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(trashItems, key = { it.trashId }) { item ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface)
                                    .border(0.5.dp, c.line, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                PulseIcon(if (item.isDir) "folder" else "file", c.muted, Modifier.size(18.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(item.originalPath, color = c.faint, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    "还原",
                                    Modifier.clip(RoundedCornerShape(8.dp)).background(c.accent.copy(alpha = 0.14f))
                                        .iosPressScale(0.94f) {
                                            scope.launch {
                                                runCatching { model.restoreCloudTrash(item.trashId) }
                                                    .onSuccess { model.toast("已还原 ${item.name}"); loadCurrent() }
                                                    .onFailure { model.toast("还原失败：${it.message?.take(50)}") }
                                            }
                                        }.padding(horizontal = 10.dp, vertical = 5.dp),
                                    color = c.accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            } else if (tree.entries.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("当前目录为空", color = c.faint, fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(tree.entries, key = { it.path }) { entry ->
                        val iconName = when {
                            entry.isDir -> "folder"
                            entry.isImage -> "image"
                            else -> "file"
                        }
                        val iconTint = when {
                            entry.isDir -> c.accent
                            entry.isImage -> c.green
                            else -> c.muted
                        }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface)
                                .border(0.5.dp, c.line, RoundedCornerShape(12.dp))
                                .iosPressScale(0.985f) {
                                    when {
                                        entry.isDir -> currentDir = entry.path
                                        entry.isImage -> {
                                            scope.launch {
                                                model.toast("正在加载图片…")
                                                runCatching {
                                                    val raw = model.downloadCloudFileBytes(entry.path, maxBytes = 12_000_000L)
                                                    withContext(Dispatchers.Default) {
                                                        BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap()
                                                    }
                                                }.onSuccess { bmp ->
                                                    if (bmp != null) {
                                                        imageBmp = bmp
                                                        imagePath = entry.path
                                                        imageTitle = entry.name
                                                    } else model.toast("图片解码失败")
                                                }.onFailure { model.toast("读取失败：${it.message?.take(50)}") }
                                            }
                                        }
                                        entry.isText -> {
                                            scope.launch {
                                                runCatching { model.readCloudTextFile(entry.path) }
                                                    .onSuccess { res ->
                                                        if (res.optBoolean("is_binary", false)) {
                                                            model.toast("该文件为二进制，请点右侧下载图标保存")
                                                        } else {
                                                            viewerPath = entry.path
                                                            viewerName = entry.name
                                                            viewerText = res.optString("content", "")
                                                            viewerEditing = false
                                                        }
                                                    }
                                                    .onFailure { model.toast("读取失败：${it.message?.take(50)}") }
                                            }
                                        }
                                        else -> {
                                            scope.launch {
                                                model.toast("正在下载 ${entry.name}…")
                                                runCatching { model.saveCloudFileToDownloads(entry.path, entry.name) }
                                                    .onSuccess { dst -> model.toast("已保存到 $dst") }
                                                    .onFailure { model.toast("下载失败：${it.message?.take(50)}") }
                                            }
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PulseIcon(iconName, iconTint, Modifier.size(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(entry.name, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = if (entry.isDir) "目录 · ${dateFmt.format(Date((entry.modifiedAt * 1000).toLong()))}"
                                else "${formatHumanBytes(entry.size)} · ${dateFmt.format(Date((entry.modifiedAt * 1000).toLong()))}"
                                Text(sub, color = c.faint, fontSize = 11.sp)
                            }
                            if (!entry.isDir) {
                                Box(
                                    Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(c.fill)
                                        .iosPressScale(0.92f) {
                                            scope.launch {
                                                model.toast("正在下载 ${entry.name}…")
                                                runCatching { model.saveCloudFileToDownloads(entry.path, entry.name) }
                                                    .onSuccess { dst -> model.toast("已保存到 $dst") }
                                                    .onFailure { model.toast("下载失败：${it.message?.take(50)}") }
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) { PulseIcon("download", c.muted, Modifier.size(14.dp)) }
                            }
                            Box(
                                Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(c.fill)
                                    .iosPressScale(0.92f) {
                                        scope.launch {
                                            runCatching { model.deleteCloudItem(entry.path, permanent = false) }
                                                .onSuccess { model.toast("已移入 7 天回收站"); loadCurrent() }
                                                .onFailure { model.toast("删除失败：${it.message?.take(60)}") }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) { PulseIcon("trash", c.muted, Modifier.size(14.dp)) }
                        }
                    }
                }
            }
        }

        // Inline Text / Code Viewer & Editor overlay
        viewerPath?.let { path ->
            Column(Modifier.fillMaxSize().background(c.bg).padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(c.surface).border(0.5.dp, c.line, CircleShape)
                            .iosPressScale(0.92f) { viewerPath = null },
                        contentAlignment = Alignment.Center
                    ) { PulseIcon("back", c.ink, Modifier.size(15.dp)) }
                    Column(Modifier.weight(1f)) {
                        Text(viewerName, color = c.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(path, color = c.faint, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!viewerEditing) {
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(10.dp))
                                .iosPressScale(0.94f) { viewerEditing = true }.padding(horizontal = 11.dp, vertical = 7.dp)
                        ) { Text("编辑", color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
                    } else {
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp)).background(c.accent)
                                .iosPressScale(0.94f, enabled = !viewerSaving) {
                                    viewerSaving = true
                                    scope.launch {
                                        runCatching { model.writeCloudTextFile(path, viewerText) }
                                            .onSuccess { model.toast("已保存 $viewerName"); viewerEditing = false; loadCurrent() }
                                            .onFailure { model.toast("保存失败：${it.message?.take(50)}") }
                                        viewerSaving = false
                                    }
                                }.padding(horizontal = 12.dp, vertical = 7.dp)
                        ) { Text(if (viewerSaving) "保存中…" else "保存", color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp))
                        .background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(14.dp)).padding(12.dp)
                ) {
                    if (viewerEditing) {
                        BasicTextField(
                            value = viewerText,
                            onValueChange = { viewerText = it },
                            textStyle = TextStyle(color = c.ink, fontSize = 12.5.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        )
                    } else {
                        Text(
                            viewerText.ifBlank { "(空文件)" },
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            color = c.ink, fontSize = 12.5.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        // Inline Image Viewer overlay
        if (imageTitle != null && imageBmp != null) {
            Column(Modifier.fillMaxSize().background(Color(0xF2080A0E)).padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(Color(0x33FFFFFF))
                            .iosPressScale(0.92f) { imageTitle = null; imageBmp = null },
                        contentAlignment = Alignment.Center
                    ) { PulseIcon("close", Color.White, Modifier.size(15.dp)) }
                    Text(imageTitle.orEmpty(), Modifier.weight(1f), color = Color.White, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(c.accent)
                            .iosPressScale(0.94f) {
                                val title = imageTitle.orEmpty()
                                scope.launch {
                                    runCatching { model.saveCloudFileToDownloads(imagePath, title) }
                                        .onSuccess { dst -> model.toast("已保存到 $dst") }
                                        .onFailure { model.toast("保存失败") }
                                }
                            }.padding(horizontal = 12.dp, vertical = 7.dp)
                    ) { Text("保存图片", color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Image(bitmap = imageBmp!!, contentDescription = imageTitle, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
            }
        }

        // Inline Mkdir modal
        if (showMkdir) {
            Box(Modifier.fillMaxSize().background(Color(0x88000000)).clickable { showMkdir = false }, contentAlignment = Alignment.Center) {
                Column(
                    Modifier.fillMaxWidth(0.84f).clip(RoundedCornerShape(18.dp)).background(c.surface)
                        .border(0.6.dp, c.line, RoundedCornerShape(18.dp)).clickable(enabled = false) {}.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("新建文件夹", color = c.ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    BasicTextField(
                        value = newDirName,
                        onValueChange = { newDirName = it },
                        singleLine = true,
                        textStyle = TextStyle(color = c.ink, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.bg)
                            .border(0.5.dp, c.line, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                        decorationBox = { inner -> Box { if (newDirName.isEmpty()) Text("输入目录名…", color = c.faint, fontSize = 13.sp); inner() } }
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        Text("取消", Modifier.iosPressScale(0.95f) { showMkdir = false }.padding(horizontal = 12.dp, vertical = 7.dp), color = c.muted, fontSize = 13.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "创建",
                            Modifier.clip(RoundedCornerShape(10.dp)).background(c.accent)
                                .iosPressScale(0.95f) {
                                    val clean = newDirName.trim().trim('/')
                                    if (clean.isNotBlank()) {
                                        showMkdir = false
                                        scope.launch {
                                            runCatching { model.createCloudDir("$currentDir/$clean") }
                                                .onSuccess { model.toast("已创建目录 $clean"); loadCurrent() }
                                                .onFailure { model.toast("创建失败：${it.message?.take(50)}") }
                                        }
                                    }
                                }.padding(horizontal = 14.dp, vertical = 7.dp),
                            color = c.userInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
