package dev.bubuki.proactive

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

/**
 * [Module] PulseScreenCloudPanel
 * [Responsibility]
 * 云电脑 v2 原生三工作台主壳 (NativeCloudDesktopPanel)：
 * 彻底告别旧版“迷你小电视 + 底部遥控器”，提供 `终端`（直连 tmux PTY）、
 * `文件`（分层浏览/在线编辑/上传下载/7天回收站）、`画面`（大屏 + 一键横屏全屏 + 折叠悬浮胶囊）
 * 三大原生工作台，统一使用线性矢量图标，零廉价 emoji。
 */

@Composable
internal fun NativeCloudDesktopPanel(model: NativePulseModel, modifier: Modifier) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    val botName = remember(s.cloudDesktopLiveBotId, s.botId, s.bots) {
        model.bot(s.cloudDesktopLiveBotId ?: s.botId)?.name ?: "助理"
    }
    val isAiBusy = s.cloudDesktopTaskRunning || s.workingBot != null || s.streamBotId != null
    val activeTab = s.cloudDesktopTab.ifBlank { "terminal" }
    val fullscreen = s.cloudDesktopFullscreen && activeTab == "screen"

    Column(modifier.background(c.bg).imePadding()) {
        if (!fullscreen) {
            // Minimal native top bar
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(c.surface).border(0.5.dp, c.line, CircleShape)
                        .iosPressScale(0.92f) {
                            focus.clearFocus()
                            model.setCloudDesktopFullscreen(false)
                            model.closePanel()
                        }
                        .semantics { contentDescription = "关闭云电脑面板" },
                    contentAlignment = Alignment.Center
                ) {
                    PulseIcon("back", c.ink, Modifier.size(16.dp))
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val dotColor = when {
                            s.cloudDesktopUserControl -> c.green
                            isAiBusy -> c.amber
                            else -> c.accent
                        }
                        Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                        Text(
                            "$botName 的云端电脑",
                            color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (s.cloudDesktopQuota.isNotBlank()) {
                        Text(
                            s.cloudDesktopQuota,
                            color = c.faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (isAiBusy || s.cloudDesktopTaskRunning) {
                    Row(
                        Modifier.height(34.dp).clip(RoundedCornerShape(10.dp)).background(c.warn)
                            .iosPressScale(0.92f) { focus.clearFocus(); model.cloudDesktopStop() }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PulseIcon("stop", Color.White, Modifier.size(11.dp))
                        Text("停止", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Clean 3-tab native segmented switch: 终端 | 文件 | 画面
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(12.dp)).background(c.surface)
                    .border(0.5.dp, c.line, RoundedCornerShape(12.dp)).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    Triple("terminal", "terminal", "终端"),
                    Triple("files", "folder", "文件"),
                    Triple("screen", "screen", "画面")
                ).forEach { (tabKey, iconName, label) ->
                    val selected = activeTab == tabKey
                    Row(
                        Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(9.dp))
                            .background(if (selected) c.accent.copy(alpha = 0.16f) else Color.Transparent)
                            .iosPressScale(0.96f) {
                                focus.clearFocus()
                                if (tabKey != "screen" && s.cloudDesktopFullscreen) {
                                    model.setCloudDesktopFullscreen(false)
                                }
                                model.setCloudDesktopTab(tabKey)
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        PulseIcon(iconName, if (selected) c.accent else c.muted, Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            label,
                            color = if (selected) c.accent else c.muted,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Main workspace body
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (!s.cloudDesktopConfigured && !s.cloudDesktopLoading && activeTab == "screen" && s.cloudDesktopFrame == null) {
                Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("尚未配置 24 小时云电脑", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Box(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(c.accent)
                            .iosPressScale(0.96f) {
                                model.closePanel()
                                model.open(model.ui.primary)
                                model.sendQuickPrompt("我想配置 24 小时常驻云电脑，请用云电脑自动部署向导帮我一步步连接并部署。")
                            }.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text("对话一键部署云电脑", color = c.userInk, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                when (activeTab) {
                    "files" -> CloudComputerFilesTab(model, Modifier.fillMaxSize())
                    "screen" -> CloudComputerScreenTab(model, Modifier.fillMaxSize())
                    else -> CloudComputerTerminalTab(model, Modifier.fillMaxSize())
                }
            }
        }
    }
}
