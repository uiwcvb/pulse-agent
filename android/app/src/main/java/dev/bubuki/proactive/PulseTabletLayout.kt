package dev.bubuki.proactive

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * [Module] PulseTabletLayout
 * [Responsibility]
 * 平板端雙欄工作台左側導航欄 (`TabletSidebarPane`) 與寬屏空狀態佔位 (`TabletEmptyChatPlaceholder`)：
 * - 在 `width >= 720dp` 的平板/折疊屏大屏上，提供獨立、乾淨的 Apple HIG / Telegram HD 風格助手列表與工作台快捷入口，
 *   避免將手機單欄 `NativeHome` 全屏舞台強塞入側欄造成重複輸入框與佈局擠壓。
 */

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TabletSidebarPane(
    model: NativePulseModel,
    phoneState: RootPhoneState,
    selectedBotId: String?,
    modifier: Modifier = Modifier
) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val allBots = remember(s.bots, s.messages, s.workingBot, s.streamBotId, s.busyBot) {
        model.visibleBots()
    }
    var searchQuery by remember { mutableStateOf("") }
    val filteredBots = remember(allBots, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) allBots
        else allBots.filter {
            it.name.lowercase().contains(q) || it.description.lowercase().contains(q)
        }
    }
    val apiReady = s.hasApiKey && s.defaultModel.isNotBlank()
    val dateHeader = remember {
        java.text.SimpleDateFormat("M月d日 E", java.util.Locale.CHINA).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        }.format(java.util.Date())
    }

    Column(
        modifier
            .background(c.bg)
    ) {
        // 1. Clean HIG Sidebar Header: Brand + Online Dot + New Bot + Settings
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .iosPressScale(0.97f) { model.openHealthDialog() }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                !s.paired -> c.amber
                                s.online -> c.green
                                else -> c.warn
                            }
                        )
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        "Pulse Agent",
                        color = c.ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val localReady = !s.paired && model.canRunLocalBootstrap()
                    Text(
                        when {
                            localReady -> "$dateHeader · 直连自举模式"
                            !s.paired -> "$dateHeader · 未连接中枢"
                            !s.online -> "$dateHeader · 离线重连中"
                            phoneState.displayCreated -> "$dateHeader · 虚拟屏运行中"
                            else -> dateHeader
                        },
                        color = if (localReady) c.green else c.muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(c.surface)
                    .iosPressScale(0.92f) {
                        focus.clearFocus()
                        model.openBotEditor(null)
                    }
                    .semantics { contentDescription = "新建助手" },
                contentAlignment = Alignment.Center
            ) {
                PulseIcon("plus", c.ink, Modifier.size(17.dp))
            }
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (s.activePanel == "settings") c.accent else c.surface)
                    .iosPressScale(0.92f) {
                        focus.clearFocus()
                        if (s.activePanel == "settings") model.closePanel() else model.openSettings()
                    }
                    .semantics { contentDescription = "设置与工具" },
                contentAlignment = Alignment.Center
            ) {
                PulseIcon(
                    "settings",
                    if (s.activePanel == "settings") c.userInk else c.ink,
                    Modifier.size(17.dp)
                )
                if (s.memoryNeedsAttention && s.activePanel != "settings") {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 5.dp, end = 5.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF59E0B))
                    )
                }
            }
        }

        // Progressive disclosure: Setup pill only when unpaired / missing API
        if (!s.paired || !apiReady) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.accent.copy(alpha = if (c.isDark) 0.16f else 0.10f))
                    .border(0.5.dp, c.accent.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                    .iosPressScale(0.97f) {
                        focus.clearFocus()
                        model.reopenQuickGate()
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(c.amber))
                Text(
                    if (!s.paired) "打开新手引导 · 授权与 AI 搭中枢" else "尚未配置大模型 API · 点此配置",
                    Modifier.weight(1f),
                    color = c.ink,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                PulseIcon("next", c.accent, Modifier.size(14.dp))
            }
            Spacer(Modifier.height(6.dp))
        }

        // Search bar only when > 4 bots (Apple HIG progressive disclosure)
        if (allBots.size > 4) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(c.fill.copy(alpha = 0.72f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                PulseIcon("search", c.muted, Modifier.size(15.dp))
                Box(Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text("搜索助手…", color = c.faint, fontSize = 13.5.sp, maxLines = 1)
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = c.ink, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(c.muted.copy(alpha = 0.25f))
                            .iosPressScale(0.9f) { searchQuery = "" },
                        contentAlignment = Alignment.Center
                    ) {
                        PulseIcon("close", c.ink, Modifier.size(10.dp))
                    }
                }
            }
        }

        HorizontalDivider(color = c.line.copy(alpha = 0.55f), thickness = 0.5.dp)

        // 2. Scrollable Bot Roster (Clean Telegram/HIG Split-View Master List)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 6.dp)
        ) {
            items(filteredBots, key = { it.id }) { bot ->
                val isSelected = bot.id == selectedBotId && s.activePanel == null
                Column(Modifier.animateItem()) {
                    NativeBotRow(
                        model = model,
                        bot = bot,
                        isSelected = isSelected
                    )
                    HorizontalDivider(
                        Modifier.padding(start = 78.dp),
                        color = c.line.copy(alpha = 0.4f),
                        thickness = 0.5.dp
                    )
                }
            }
            if (filteredBots.isEmpty()) {
                item("empty_search") {
                    Box(
                        Modifier.fillMaxWidth().padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("未找到匹配的助手", color = c.muted, fontSize = 13.sp)
                    }
                }
            }
        }

        // 3. Compact Bottom Workspace Dock (Memory / Cloud Desktop / Schedules)
        HorizontalDivider(color = c.line.copy(alpha = 0.6f), thickness = 0.5.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .background(c.surface.copy(alpha = 0.85f))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            @Composable
            fun DockChip(icon: String, label: String, active: Boolean, badgeDot: Boolean = false, onTap: () -> Unit) {
                Row(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (active) c.accent else c.fill.copy(alpha = 0.68f))
                        .iosPressScale(0.95f) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            focus.clearFocus()
                            onTap()
                        }
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Box {
                        PulseIcon(icon, if (active) c.userInk else c.ink.copy(alpha = 0.86f), Modifier.size(15.dp))
                        if (badgeDot && !active) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 3.dp, y = (-2).dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFF59E0B))
                            )
                        }
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(
                        label,
                        color = if (active) c.userInk else c.ink,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            DockChip("vault", "记忆", s.activePanel == "vault", s.memoryNeedsAttention) {
                if (s.activePanel == "vault") model.closePanel() else model.openVault()
            }
            DockChip("cloud", "云电脑", s.activePanel == "cloud_desktop") {
                if (s.activePanel == "cloud_desktop") model.closePanel() else model.openCloudDesktop()
            }
            DockChip("clock", "日程", s.activePanel == "schedules") {
                if (s.activePanel == "schedules") model.closePanel() else model.openSchedules()
            }
        }
    }
}

@Composable
internal fun TabletEmptyChatPlaceholder(model: NativePulseModel, modifier: Modifier = Modifier) {
    val c = LocalPulsePalette.current
    Box(modifier.background(c.chatBg), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Text("选择左侧助手开始对话", color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text("或点左侧 + 创建一个专属角色", color = c.muted, fontSize = 13.5.sp)
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.accent)
                    .iosPressScale(0.96f) { model.openBotEditor(null) }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text("新建助手", color = c.userInk, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
