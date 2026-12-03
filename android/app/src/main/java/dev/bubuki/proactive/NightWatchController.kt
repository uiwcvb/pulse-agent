package dev.bubuki.proactive

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * [Module] NightWatchController
 * [Responsibility] Rootless Plugged-In Night Watch Mode (OLED Fake Screen-Off + Whitelist Auto-Reply).
 * - Renders a full-screen pure-black (`#FF000000`) OLED overlay with `FLAG_KEEP_SCREEN_ON` & minimum brightness
 *   (`0.01f`) so the phone stays unlocked and responsive while looking/feeling completely dark at bedside.
 * - Strictly bound to charging status (`BATTERY_PLUGGED_*`) and battery thermal guard (`< 40.0°C`);
 *   unplugging or overheating immediately removes the curtain and allows normal screen-off.
 * - Listens to incoming notifications via `AgentNotificationListener`: when a whitelisted contact/keyword
 *   arrives, dispatches a guarded turn to the cloud brain (preferring silent `phone(op="reply_notification")`,
 *   falling back to VirtualDisplay if needed, and strictly forbidding unauthorized financial/urgent commitments).
 */
object NightWatchController {
    private const val PREFS_NAME = "pulse_night_watch"
    private const val KEY_WHITELIST = "whitelist"
    private const val KEY_REQUIRE_CHARGING = "require_charging"
    private const val KEY_AUTO_REPLY = "auto_reply"
    private const val MAX_SAFE_TEMP_TENTHS_C = 400 // 40.0°C
    private const val CONTACT_COOLDOWN_MS = 20_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newSingleThreadExecutor()
    private val lastDispatchByContact = ConcurrentHashMap<String, Long>()

    @Volatile
    private var active = false
    private var curtainView: FrameLayout? = null
    private var hintLabel: TextView? = null
    private var wmRef: WindowManager? = null
    private var powerReceiver: BroadcastReceiver? = null
    private var appCtxRef: Context? = null
    private var burnInStep = 0

    private val burnInShiftRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            hintLabel?.let { tv ->
                burnInStep = (burnInStep + 1) % 6
                val dx = ((burnInStep % 3) - 1) * 18f
                val dy = ((burnInStep / 3) - 0.5f) * 24f
                tv.translationX = dx
                tv.translationY = dy
            }
            mainHandler.postDelayed(this, 180_000L)
        }
    }

    @JvmStatic
    fun isActive(): Boolean = active

    fun getWhitelistRaw(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_WHITELIST, "") ?: ""

    fun getWhitelistTerms(ctx: Context): List<String> =
        getWhitelistRaw(ctx)
            .split(',', '，', '\n', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun isRequireCharging(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_REQUIRE_CHARGING, true)

    fun isAutoReplyEnabled(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_REPLY, true)

    fun saveSettings(ctx: Context, whitelist: String, requireCharging: Boolean, autoReply: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_WHITELIST, whitelist.trim())
            .putBoolean(KEY_REQUIRE_CHARGING, requireCharging)
            .putBoolean(KEY_AUTO_REPLY, autoReply)
            .apply()
    }

    private fun readBatteryInfo(ctx: Context): Pair<Boolean, Int> {
        val intent = runCatching {
            ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        return (plugged != 0) to tempTenths
    }

    @JvmStatic
    fun openConfigOrStart(activity: Activity) {
        val ctx = activity.applicationContext
        if (active) {
            stop("已手动关闭夜间值守")
            Toast.makeText(activity, "已退出插电夜间值守（假熄屏）", Toast.LENGTH_SHORT).show()
            return
        }
        val (charging, tempTenths) = readBatteryInfo(ctx)
        val tempStr = String.format("%.1f°C", tempTenths / 10.0)
        val notifOk = AgentNotificationListener.isConnected()
        val overlayOk = Settings.canDrawOverlays(ctx)

        val pad = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 18f, activity.resources.displayMetrics).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val statusTv = TextView(activity).apply {
            textSize = 13f
            text = buildString {
                append("充电状态：").append(if (charging) "已插电 ✅" else "未插电 ⚠️").append(" · 电池温度：").append(tempStr).append('\n')
                append("悬浮窗权限：").append(if (overlayOk) "已开 ✅" else "未开 ❌")
                append(" · 通知监听：").append(if (notifOk) "已连 ✅" else "未连 ⚠️").append("\n\n")
                append("白名单联系人 / 群名（逗号或换行分隔，留空则仅值守不自动代回）：")
            }
        }
        val editWhitelist = EditText(activity).apply {
            setText(getWhitelistRaw(ctx))
            hint = "例如：妈妈, 室友, 工作群"
            minLines = 2
            maxLines = 4
        }
        val cbCharging = CheckBox(activity).apply {
            text = "仅插电时保持假熄屏（拔电/高温 ≥40°C 自动退出）"
            isChecked = isRequireCharging(ctx)
        }
        val cbAutoReply = CheckBox(activity).apply {
            text = "白名单消息自动静默代回（优先通知栏直回，严禁擅自答应转账/验证码/重要决定）"
            isChecked = isAutoReplyEnabled(ctx)
        }
        container.addView(statusTv)
        if (!overlayOk || !notifOk) {
            val permRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, pad / 3)
            }
            if (!overlayOk) {
                val btnOverlay = android.widget.Button(activity).apply {
                    text = "去开悬浮窗权限"
                    textSize = 12f
                    setOnClickListener {
                        runCatching {
                            activity.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${ctx.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
                permRow.addView(btnOverlay)
            }
            if (!notifOk) {
                val btnNotif = android.widget.Button(activity).apply {
                    text = "去开通知监听"
                    textSize = 12f
                    setOnClickListener {
                        runCatching {
                            activity.startActivity(
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
                permRow.addView(btnNotif)
            }
            container.addView(permRow)
        }
        container.addView(editWhitelist)
        container.addView(cbCharging)
        container.addView(cbAutoReply)

        AlertDialog.Builder(activity)
            .setTitle("插电夜间值守（OLED 假熄屏）")
            .setView(container)
            .setPositiveButton("开启假熄屏值守") { _, _ ->
                saveSettings(ctx, editWhitelist.text.toString(), cbCharging.isChecked, cbAutoReply.isChecked)
                val err = start(ctx)
                if (err != null) {
                    Toast.makeText(activity, err, Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("仅保存设置") { _, _ ->
                saveSettings(ctx, editWhitelist.text.toString(), cbCharging.isChecked, cbAutoReply.isChecked)
                Toast.makeText(activity, "夜间值守白名单已保存", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @JvmStatic
    fun start(context: Context): String? {
        val appCtx = context.applicationContext
        if (!Settings.canDrawOverlays(appCtx)) {
            return "请先授予「显示在其他应用上层（悬浮窗）」权限"
        }
        val (charging, tempTenths) = readBatteryInfo(appCtx)
        if (isRequireCharging(appCtx) && !charging) {
            return "当前未插电，请先插上充电线再开启假熄屏值守"
        }
        if (tempTenths >= MAX_SAFE_TEMP_TENTHS_C) {
            return "当前电池温度偏高 (${tempTenths / 10.0}°C)，暂不开启值守"
        }
        appCtxRef = appCtx
        active = true
        registerBatteryGuard(appCtx)
        mainHandler.post { showBlackCurtain(appCtx) }
        return null
    }

    @JvmStatic
    fun stop(reason: String = "") {
        active = false
        mainHandler.removeCallbacks(burnInShiftRunnable)
        unregisterBatteryGuard()
        mainHandler.post {
            curtainView?.let { v -> runCatching { wmRef?.removeViewImmediate(v) } }
            curtainView = null
            hintLabel = null
            if (reason.isNotBlank()) {
                appCtxRef?.let { runCatching { Toast.makeText(it, reason, Toast.LENGTH_SHORT).show() } }
            }
        }
    }

    private fun showBlackCurtain(appCtx: Context) {
        if (curtainView != null) return
        val wm = appCtx.getSystemService(WindowManager::class.java) ?: return
        wmRef = wm
        var longPressTriggered = false
        val exitRunnable = Runnable {
            longPressTriggered = true
            stop("已退出插电夜间值守")
        }
        val root = FrameLayout(appCtx).apply {
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
            setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        longPressTriggered = false
                        mainHandler.removeCallbacks(exitRunnable)
                        mainHandler.postDelayed(exitRunnable, 1_200L)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(exitRunnable)
                    }
                }
                true
            }
        }
        val wlCount = getWhitelistTerms(appCtx).size
        val tv = TextView(appCtx).apply {
            text = if (wlCount > 0) "夜间值守 · 白名单 $wlCount 项 · 长按屏幕退出" else "假熄屏值守中 · 长按屏幕退出"
            setTextColor(Color.argb(38, 255, 255, 255))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
        }
        val tvLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = 88 }
        root.addView(tv, tvLp)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        ).apply {
            screenBrightness = 0.01f
            gravity = Gravity.TOP or Gravity.START
        }
        runCatching {
            wm.addView(root, lp)
            curtainView = root
            hintLabel = tv
            mainHandler.postDelayed(burnInShiftRunnable, 180_000L)
        }.onFailure {
            active = false
            unregisterBatteryGuard()
        }
    }

    private fun registerBatteryGuard(appCtx: Context) {
        unregisterBatteryGuard()
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (!active || intent == null) return
                when (intent.action) {
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        if (isRequireCharging(appCtx)) {
                            stop("充电线已断开，自动退出假熄屏值守")
                        }
                    }
                    Intent.ACTION_BATTERY_CHANGED -> {
                        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300)
                        if (isRequireCharging(appCtx) && plugged == 0) {
                            stop("已停止充电，自动退出假熄屏值守")
                        } else if (tempTenths >= MAX_SAFE_TEMP_TENTHS_C) {
                            stop("电池温度偏高 (${tempTenths / 10.0}°C)，已自动退出假熄屏")
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        runCatching {
            appCtx.registerReceiver(rx, filter)
            powerReceiver = rx
        }
    }

    private fun unregisterBatteryGuard() {
        val ctx = appCtxRef ?: return
        val rx = powerReceiver ?: return
        powerReceiver = null
        runCatching { ctx.unregisterReceiver(rx) }
    }

    @JvmStatic
    fun onIncomingNotification(context: Context, item: JSONObject) {
        if (!active) return
        val appCtx = context.applicationContext
        if (!isAutoReplyEnabled(appCtx)) return
        val whitelist = getWhitelistTerms(appCtx)
        if (whitelist.isEmpty()) return

        val appName = item.optString("app").trim()
        val title = item.optString("title").trim()
        val text = item.optString("text").trim()
        val sbnKey = item.optString("sbn_key").trim()
        val canReply = item.optBoolean("can_reply", false)
        if (title.isEmpty() && text.isEmpty()) return

        val hay = "$appName $title $text".lowercase()
        val matched = whitelist.any { term -> hay.contains(term.lowercase()) }
        if (!matched) return

        val contactKey = "$appName::$title"
        val nowMs = System.currentTimeMillis()
        val prevMs = lastDispatchByContact[contactKey] ?: 0L
        if (nowMs - prevMs < CONTACT_COOLDOWN_MS) return
        lastDispatchByContact[contactKey] = nowMs

        ioExec.execute {
            runCatching {
                val prompt = buildString {
                    append("[插电夜间值守 · 白名单消息自动研判]\n")
                    append("主人当前已睡着（手机处于插电 OLED 假熄屏值守状态）。收到白名单通知：\n")
                    append("- 应用：").append(appName).append('\n')
                    append("- 联系人/标题：").append(title).append('\n')
                    append("- 内容：").append(text.take(400)).append('\n')
                    append("- sbn_key：").append(sbnKey).append(" (can_reply=").append(canReply).append(")\n\n")
                    append("执行铁律：\n")
                    append("1. 若涉及转账、借钱、验证码、重要约会/决定或明显冒充，**严禁擅自答应**，只礼貌回复“主人休息了，醒来第一时间联系你”；若属十万火急大事可调 `reply(op=\"alarm\")` 叫醒主人。\n")
                    append("2. 若 `can_reply=true` 且无需翻历史，**优先直接调 `phone(op=\"reply_notification\", target=\"$sbnKey\", text=\"...\")`** 零切屏静默回复；若不支持直回且有必要，再通过隔离虚拟屏查看并回复。\n")
                    append("3. 普通寒暄/告知简短礼貌替主人回复即可，并将本次代回记入简要总结留给主人醒来看。")
                }
                val payload = JSONObject()
                    .put("text", prompt)
                    .put("bot_id", "companion")
                    .put("mode", "auto")
                    .put("async_ack", true)
                    .put("client_msg_id", "nightwatch-${nowMs}-${UUID.randomUUID().toString().take(6)}")
                SecureTransport(appCtx).request("POST", "/api/chat", payload, null)
            }
        }
    }
}
