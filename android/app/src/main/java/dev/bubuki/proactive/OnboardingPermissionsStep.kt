package dev.bubuki.proactive

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * [Module] OnboardingPermissionsStep
 * [Responsibility]
 * 統一設備權限狀態模型與可復用授權卡片組件：
 * 1. 供首次啟動引導 Step 1（先給手機/平板授予固定核心權限）調用；
 * 2. 供設置頁「系統權限中心」二級界面復用，確保兩處權限檢測與一鍵跳轉 100% 單一數據源、返回即自動刷新。
 */

internal data class DevicePermissionsSnapshot(
    val notifications: Boolean,
    val overlay: Boolean,
    val accessibility: Boolean,
    val notificationListener: Boolean,
    val virtualDisplayReady: Boolean,
    val privilegeMode: String
) {
    val essentialGrantedCount: Int
        get() = listOf(notifications, overlay, accessibility, notificationListener).count { it }
    val allEssentialReady: Boolean
        get() = essentialGrantedCount == 4
}

@Composable
internal fun rememberLiveDevicePermissions(
    model: NativePulseModel,
    phoneState: RootPhoneState
): Pair<DevicePermissionsSnapshot, () -> Unit> {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
                runCatching { RootPhoneHarness.status(ctx) }
                runCatching { ShizukuController.get(model.activity).refreshState() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val snapshot = remember(
        refreshTick,
        phoneState.notifications,
        phoneState.overlay,
        phoneState.privileged,
        phoneState.root,
        phoneState.privilegeMode
    ) {
        val overlayOk = runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(phoneState.overlay)
        val notifOk = runCatching {
            androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        }.getOrDefault(phoneState.notifications)
        DevicePermissionsSnapshot(
            notifications = notifOk,
            overlay = overlayOk,
            accessibility = PulseAccessibilityService.isConnected(),
            notificationListener = AgentNotificationListener.isConnected(),
            virtualDisplayReady = phoneState.privileged || phoneState.root,
            privilegeMode = phoneState.privilegeMode
        )
    }

    val refreshNow: () -> Unit = {
        refreshTick++
        runCatching { RootPhoneHarness.status(ctx) }
        runCatching { ShizukuController.get(model.activity).refreshState() }
    }
    return snapshot to refreshNow
}

@Composable
internal fun CorePermissionsChecklistCard(
    model: NativePulseModel,
    snapshot: DevicePermissionsSnapshot,
    showVirtualDisplayRow: Boolean = true,
    onRefresh: () -> Unit = {}
) {
    val c = LocalPulsePalette.current
    var showShizukuDetail by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.surface)
            .border(0.5.dp, c.line.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("本机固定核心权限", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "已授予 ${snapshot.essentialGrantedCount} / 4 项基础权限 · 授权后返回自动刷新",
                    color = if (snapshot.allEssentialReady) c.green else c.muted,
                    fontSize = 11.5.sp
                )
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.fill)
                    .iosPressScale(0.95f) { onRefresh() }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text("刷新", color = c.ink, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
            }
        }

        PermissionItemRow(
            title = "通知权限",
            subtitle = "接收 AI 主动提醒、任务进度与后台保活状态",
            granted = snapshot.notifications,
            actionLabel = "去开启",
            onClick = { model.requestPhonePermission("notifications") }
        )
        HorizontalDivider(color = c.line.copy(alpha = 0.45f), thickness = 0.5.dp)

        PermissionItemRow(
            title = "悬浮窗权限",
            subtitle = "显示强提醒浮窗与手机独立虚拟屏小窗",
            granted = snapshot.overlay,
            actionLabel = "去开启",
            onClick = { model.requestPhonePermission("overlay") }
        )
        HorizontalDivider(color = c.line.copy(alpha = 0.45f), thickness = 0.5.dp)

        PermissionItemRow(
            title = "无障碍服务",
            subtitle = "免 Root 识别界面控件与输入框，让 AI 准确操控手机",
            granted = snapshot.accessibility,
            actionLabel = "去开启",
            onClick = { model.openAccessibilitySettings() }
        )
        HorizontalDivider(color = c.line.copy(alpha = 0.45f), thickness = 0.5.dp)

        PermissionItemRow(
            title = "通知使用权",
            subtitle = "允许读取系统通知验证码与静默快捷回复",
            granted = snapshot.notificationListener,
            actionLabel = "去开启",
            onClick = {
                runCatching {
                    model.activity.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        )

        if (showVirtualDisplayRow) {
            HorizontalDivider(color = c.line.copy(alpha = 0.45f), thickness = 0.5.dp)
            val vdSubtitle = when {
                snapshot.virtualDisplayReady && snapshot.privilegeMode == "shizuku" -> "Shizuku 独立虚拟屏已就绪（切流量不断连）"
                snapshot.virtualDisplayReady && snapshot.privilegeMode == "wireless_adb" -> "无线 ADB 独立虚拟屏已就绪"
                snapshot.virtualDisplayReady -> "Root 独立虚拟屏已就绪"
                else -> "可选增强：通过 Shizuku / 无线 ADB 开启后台独立屏幕"
            }
            PermissionItemRow(
                title = "免 Root 虚拟屏",
                subtitle = vdSubtitle,
                granted = snapshot.virtualDisplayReady,
                optional = true,
                actionLabel = if (showShizukuDetail) "收起" else "去配置",
                onClick = { showShizukuDetail = !showShizukuDetail }
            )
            AnimatedVisibility(visible = showShizukuDetail) {
                Column(
                    Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ShizukuSettingsCard(model)
                    WirelessAdbSettingsCard(model)
                }
            }
        }
    }
}

@Composable
private fun PermissionItemRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    optional: Boolean = false,
    actionLabel: String,
    onClick: () -> Unit
) {
    val c = LocalPulsePalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .iosPressScale(0.98f) { onClick() }
            .padding(vertical = 9.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(
                    when {
                        granted -> c.green.copy(alpha = 0.18f)
                        optional -> c.fill
                        else -> c.amber.copy(alpha = 0.18f)
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (granted) "✓" else if (optional) "·" else "!",
                color = when {
                    granted -> c.green
                    optional -> c.muted
                    else -> c.amber
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = c.muted, fontSize = 11.5.sp, lineHeight = 15.5.sp)
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(
                    when {
                        granted -> c.green.copy(alpha = 0.14f)
                        optional -> c.fill
                        else -> c.accent
                    }
                )
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                if (granted) "已开启" else actionLabel,
                color = when {
                    granted -> c.green
                    optional -> c.ink
                    else -> c.userInk
                },
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
