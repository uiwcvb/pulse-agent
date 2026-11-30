package dev.bubuki.proactive

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * [Module] CloudComputerTerminalTab
 * [Responsibility]
 * 云电脑 v2 原生交互式终端 Tab：直连云电脑无头 `tmux` 会话，实时展示可滚动可复制的等宽终端输出，
 * 提供底部高频终端快捷键与原生输入法命令行执行，零廉价 emoji。
 */

@Composable
internal fun CloudComputerTerminalTab(model: NativePulseModel, modifier: Modifier = Modifier) {
    val c = LocalPulsePalette.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var term by remember { mutableStateOf(CloudTerminalState()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf("") }
    var cmdInput by remember { mutableStateOf("") }
    var activeSession by remember { mutableStateOf("agent") }
    var sending by remember { mutableStateOf(false) }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()

    fun refreshNow() {
        scope.launch {
            runCatching { model.fetchCloudTerminal(session = activeSession, lines = 220) }
                .onSuccess {
                    term = it
                    loading = false
                    errorMsg = ""
                }
                .onFailure {
                    loading = false
                    errorMsg = it.message?.take(90) ?: "无法连接云电脑终端"
                }
        }
    }

    fun runCommand(text: String = "", enter: Boolean = true, key: String = "") {
        if (sending) return
        sending = true
        scope.launch {
            runCatching { model.sendCloudTerminal(text = text, enter = enter, key = key, session = activeSession) }
                .onSuccess {
                    term = it
                    errorMsg = ""
                    delay(40)
                    vScroll.scrollTo(vScroll.maxValue)
                }
                .onFailure {
                    model.toast("终端发送失败：${it.message?.take(60) ?: "请重试"}")
                }
            sending = false
        }
    }

    LaunchedEffect(activeSession) {
        loading = true
        while (isActive) {
            runCatching { model.fetchCloudTerminal(session = activeSession, lines = 220) }
                .onSuccess {
                    val wasAtBottom = vScroll.maxValue - vScroll.value < 120
                    val changed = it.screen != term.screen
                    term = it
                    loading = false
                    errorMsg = ""
                    if (changed && wasAtBottom) {
                        delay(30)
                        vScroll.scrollTo(vScroll.maxValue)
                    }
                }
                .onFailure {
                    loading = false
                    errorMsg = it.message?.take(90) ?: "终端连接中断"
                }
            delay(1800L)
        }
    }

    Column(modifier.fillMaxSize().background(c.bg)) {
        // Compact terminal context bar (cwd + running process + session pills + copy)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(c.surface)
                    .border(0.5.dp, c.line, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (errorMsg.isBlank()) c.green else c.warn))
                Text(
                    term.cwd.replace("/opt/proactive-agent/cloud-computer/desktop-home", "~"),
                    Modifier.weight(1f),
                    color = c.ink, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (term.command.isNotBlank()) {
                    Text(term.command, color = c.accent, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                }
            }
            if (term.sessions.size > 1) {
                Box(
                    Modifier.clip(RoundedCornerShape(10.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(10.dp))
                        .iosPressScale(0.94f) {
                            val idx = term.sessions.indexOf(activeSession)
                            activeSession = term.sessions[(idx + 1) % term.sessions.size]
                        }.padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Text(activeSession, color = c.ink, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(10.dp))
                    .iosPressScale(0.92f) {
                        if (term.screen.isNotBlank()) {
                            clipboard.setText(AnnotatedString(term.screen))
                            model.toast("已复制终端输出")
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                PulseIcon("copy", c.muted, Modifier.size(14.dp))
            }
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.surface).border(0.5.dp, c.line, RoundedCornerShape(10.dp))
                    .iosPressScale(0.92f) { refreshNow() },
                contentAlignment = Alignment.Center
            ) {
                PulseIcon("refresh", c.muted, Modifier.size(14.dp))
            }
        }

        // Full-height dark monospace terminal viewport
        Box(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0A0D12))
                .border(0.5.dp, c.line.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
        ) {
            if (loading && term.screen.isBlank()) {
                Text(
                    "正在连接云电脑终端…",
                    Modifier.align(Alignment.Center),
                    color = Color(0xFF94A3B8), fontSize = 12.5.sp, fontFamily = FontFamily.Monospace
                )
            } else if (errorMsg.isNotBlank() && term.screen.isBlank()) {
                Column(
                    Modifier.align(Alignment.Center).padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(errorMsg, color = c.warn, fontSize = 12.5.sp)
                    Text(
                        "重试连接",
                        Modifier.clip(RoundedCornerShape(10.dp)).background(c.accent)
                            .iosPressScale(0.95f) { refreshNow() }.padding(horizontal = 14.dp, vertical = 7.dp),
                        color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                    )
                }
            } else {
                SelectionContainer {
                    Box(
                        Modifier.fillMaxSize()
                            .verticalScroll(vScroll)
                            .horizontalScroll(hScroll)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = term.screen.ifBlank { "(终端已就绪，在下方输入命令回车执行)" },
                            color = Color(0xFFE2E8F0),
                            fontSize = 12.sp,
                            lineHeight = 16.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        // Compact single-row quick key strip
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                Triple("Ctrl+C", "", "C-c"),
                Triple("Tab", "", "Tab"),
                Triple("上条", "", "Up"),
                Triple("下条", "", "Down"),
                Triple("Esc", "", "Escape"),
                Triple("清屏", "", "C-l"),
                Triple("ls -la", "ls -la", ""),
                Triple("df -h", "df -h", "")
            ).forEach { (label, txt, key) ->
                Box(
                    Modifier.height(30.dp).clip(RoundedCornerShape(9.dp))
                        .background(if (key == "C-c") c.warn.copy(alpha = 0.14f) else c.surface)
                        .border(0.5.dp, if (key == "C-c") c.warn.copy(alpha = 0.45f) else c.line, RoundedCornerShape(9.dp))
                        .iosPressScale(0.94f, enabled = !sending) {
                            if (key.isNotBlank()) runCommand(key = key) else runCommand(text = txt, enter = true)
                        }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        color = if (key == "C-c") c.warn else c.ink,
                        fontSize = 11.5.sp,
                        fontFamily = if (label.startsWith("ls") || label.startsWith("df")) FontFamily.Monospace else FontFamily.Default,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Native IME command bar
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(c.surface)
                    .border(0.6.dp, c.line, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("$", color = c.accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                BasicTextField(
                    value = cmdInput,
                    onValueChange = { cmdInput = it },
                    singleLine = true,
                    textStyle = TextStyle(color = c.ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        val cmd = cmdInput
                        cmdInput = ""
                        runCommand(text = cmd, enter = true)
                    }),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (cmdInput.isEmpty()) Text("输入 Linux 命令，回车执行…", color = c.faint, fontSize = 12.5.sp)
                            inner()
                        }
                    }
                )
            }
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(c.accent)
                    .iosPressScale(0.92f, enabled = !sending) {
                        val cmd = cmdInput
                        cmdInput = ""
                        runCommand(text = cmd, enter = true)
                    },
                contentAlignment = Alignment.Center
            ) {
                PulseIcon("send", c.userInk, Modifier.size(16.dp))
            }
        }
    }
}
