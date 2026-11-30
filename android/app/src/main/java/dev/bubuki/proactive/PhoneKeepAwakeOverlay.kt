package dev.bubuki.proactive

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * [Module] PhoneKeepAwakeOverlay
 * [Responsibility] Maintains a 1x1 transparent, non-touchable `FLAG_KEEP_SCREEN_ON` overlay window
 *                  plus a `PARTIAL_WAKE_LOCK` whenever the AI is actively controlling the phone
 *                  (both VirtualDisplay and rootless Accessibility modes), preventing mid-task screen-off
 *                  even when the VirtualDisplay floating preview is minimized or closed.
 */
object PhoneKeepAwakeOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var keeperView: View? = null
    private var wmRef: WindowManager? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var activeLease = false
    private val autoExpireRunnable = Runnable { release() }

    @JvmStatic
    fun acquire(context: Context, maxDurationMs: Long = 180_000L) {
        val appCtx = context.applicationContext
        activeLease = true
        mainHandler.removeCallbacks(autoExpireRunnable)
        mainHandler.postDelayed(autoExpireRunnable, maxDurationMs.coerceIn(30_000L, 900_000L))
        mainHandler.post {
            runCatching {
                val pm = appCtx.getSystemService(PowerManager::class.java)
                val wl = cpuWakeLock ?: pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Pulse:PhoneControlAwake")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { cpuWakeLock = it }
                wl?.acquire(maxDurationMs.coerceIn(30_000L, 900_000L))
            }
            if (!Settings.canDrawOverlays(appCtx)) return@post
            if (keeperView != null) return@post
            runCatching {
                val wm = appCtx.getSystemService(WindowManager::class.java) ?: return@post
                val v = View(appCtx).apply {
                    isClickable = false
                    isFocusable = false
                    alpha = 0f
                }
                val lp = WindowManager.LayoutParams(
                    1,
                    1,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 0
                    y = 0
                }
                wm.addView(v, lp)
                wmRef = wm
                keeperView = v
            }
        }
    }

    @JvmStatic
    fun release() {
        activeLease = false
        mainHandler.removeCallbacks(autoExpireRunnable)
        mainHandler.post {
            keeperView?.let { v ->
                runCatching { wmRef?.removeViewImmediate(v) }
            }
            keeperView = null
            runCatching {
                cpuWakeLock?.let { if (it.isHeld) it.release() }
            }
        }
    }

    @JvmStatic
    fun isHeld(): Boolean = activeLease
}
