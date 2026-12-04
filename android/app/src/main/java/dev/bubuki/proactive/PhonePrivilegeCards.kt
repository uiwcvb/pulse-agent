package dev.bubuki.proactive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * [Module] PhonePrivilegeCards
 * [Responsibility]
 * 免 Root 獨立虛擬屏權限卡片組件：`ShizukuSettingsCard` 與 `WirelessAdbSettingsCard`，
 * 供新手引導權限步與設置中心「手機虛擬屏」二級界面共用。
 */

@Composable
internal fun ShizukuSettingsCard(model: NativePulseModel) {
    val c = LocalPulsePalette.current
    val shizuku = remember(model.activity) { ShizukuController.get(model.activity) }
    val shizukuState by shizuku.getStateFlow().collectAsState()
    val phoneState by RootPhoneHarness.changes.collectAsState()

    LaunchedEffect(Unit) {
        shizuku.refreshState()
    }

    val isShizukuConnected = (phoneState.privileged || phoneState.root) && phoneState.privilegeMode == "shizuku"
    val badgeText = when {
        isShizukuConnected -> "已就绪"
        shizukuState.granted -> "已授权"
        shizukuState.binderAlive -> "待授权"
        shizukuState.installed -> "未启动"
        else -> "未安装"
    }
    val badgeColor = when {
        isShizukuConnected || shizukuState.granted -> c.green
        shizukuState.binderAlive -> c.accent
        else -> c.amber
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("免 Root · Shizuku 无线授权（推荐）", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    shizukuState.statusText.ifBlank { "通过 Shizuku 无线启动后，关掉 Wi-Fi 切流量也不会掉线" },
                    color = if (isShizukuConnected || shizukuState.granted) c.green else c.muted,
                    fontSize = 12.sp
                )
            }
            Text(
                badgeText,
                color = badgeColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (shizukuState.lastError.isNotBlank()) {
            Text(shizukuState.lastError, color = Color(0xFFFF453A), fontSize = 11.5.sp)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                !shizukuState.installed -> {
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.accent)
                            .iosPressScale(0.96f) { shizuku.openShizukuDownloadPage(model.activity) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("下载 / 了解 Shizuku", color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.fill)
                            .iosPressScale(0.96f) { shizuku.refreshState() }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("刷新检测", color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
                !shizukuState.binderAlive -> {
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.accent)
                            .iosPressScale(0.96f) {
                                if (!shizuku.openShizukuApp(model.activity)) {
                                    model.toast("未找到 Shizuku 应用，请检查安装")
                                }
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("打开 Shizuku 启动服务", color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.fill)
                            .iosPressScale(0.96f) {
                                shizuku.refreshState()
                                if (shizuku.state.binderAlive) model.connectRootVirtualDisplay()
                                else model.toast("暂未检测到 Shizuku 后台服务，请先在 Shizuku 点启动")
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("我已启动，刷新", color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
                !shizukuState.granted -> {
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.accent)
                            .iosPressScale(0.96f) { shizuku.requestPermission() }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("一键授权 Shizuku", color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.fill)
                            .iosPressScale(0.96f) { shizuku.openShizukuApp(model.activity) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("打开 Shizuku", color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
                else -> {
                    Box(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isShizukuConnected) c.fill else c.accent)
                            .iosPressScale(0.96f) { model.connectRootVirtualDisplay() }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (isShizukuConnected) "Shizuku 虚拟屏已连接 · uid ${phoneState.uid}" else "连接 Shizuku 虚拟屏",
                            color = if (isShizukuConnected) c.green else c.userInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun WirelessAdbSettingsCard(model: NativePulseModel) {
    val c = LocalPulsePalette.current
    val scope = rememberCoroutineScope()
    val adb = remember(model.activity) { WirelessAdbController.get(model.activity) }
    val adbState by adb.getStateFlow().collectAsState()
    var pairingCode by remember { mutableStateOf("") }
    var pairingPort by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(adbState.pairingPort) {
        if (adbState.pairingPort > 0 && pairingPort.isBlank()) {
            pairingPort = adbState.pairingPort.toString()
        }
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("备用免 Root · 内置无线 ADB 虚拟屏 (uid 2000)", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    adbState.statusText.ifBlank { if (adbState.connected) "无线 ADB 已连接" else "在开发者选项打开「无线调试」并配对本机" },
                    color = if (adbState.connected) c.green else c.muted,
                    fontSize = 12.sp
                )
            }
            Text(
                when {
                    adbState.connected -> "已连接"
                    adbState.paired -> "已配对"
                    adbState.listening -> "搜寻中"
                    else -> "未配对"
                },
                color = if (adbState.connected) c.green else if (adbState.paired) c.accent else c.amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (adbState.lastError.isNotBlank()) {
            Text(adbState.lastError, color = Color(0xFFFF453A), fontSize = 11.5.sp)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (adbState.listening) c.fill else c.accent)
                    .iosPressScale(0.96f) {
                        if (adbState.listening) adb.stopDiscoveryAndCancelNotification()
                        else adb.startDiscoveryAndShowNotification()
                    }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (adbState.listening) "停止搜寻配对端口" else "开始无线配对通知",
                    color = if (adbState.listening) c.ink else c.userInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.fill)
                    .iosPressScale(0.96f) { model.connectRootVirtualDisplay() }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("连接 ADB 虚拟屏", color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) {
                PulseInputField(
                    label = "6 位配对码",
                    value = pairingCode,
                    placeholder = "123456",
                    onChange = { pairingCode = it.filter { ch -> ch.isDigit() }.take(6) }
                )
            }
            Box(Modifier.weight(1f)) {
                PulseInputField(
                    label = "配对端口",
                    value = pairingPort,
                    placeholder = if (adbState.pairingPort > 0) adbState.pairingPort.toString() else "例如 37123",
                    onChange = { pairingPort = it.filter { ch -> ch.isDigit() }.take(5) }
                )
            }
            Box(
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(if (busy) c.fill else c.accent)
                    .iosPressScale(0.96f) {
                        val port = pairingPort.toIntOrNull() ?: adbState.pairingPort
                        if (pairingCode.length < 6 || port <= 0) {
                            model.toast("请输入 6 位配对码与有效端口")
                            return@iosPressScale
                        }
                        busy = true
                        adb.submitPairingCodeAsync(pairingCode, "127.0.0.1", port) {
                            scope.launch {
                                busy = false
                                if (adb.state.paired) {
                                    model.toast("无线 ADB 配对成功，正在连接…")
                                    model.connectRootVirtualDisplay()
                                }
                            }
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(if (busy) "配对中" else "配对", color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
