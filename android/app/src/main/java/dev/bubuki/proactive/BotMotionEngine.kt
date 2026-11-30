package dev.bubuki.proactive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * [Module] BotMotionEngine
 * [Responsibility]
 * 10-DOF procedural spring rig (`BotMotionRig`) with secondary-lag accessory inertia,
 * complete 56-action catalog (`BotActionId` #01..#56), priority choreographer (`BotChoreographer`),
 * accelerometer gravity parallax / shake-dizzy detector, and parametric Bézier eye morph renderer.
 */

internal enum class EyeMood { NORMAL, HAPPY, PETTED, POUT, DIZZY, WIDE, SLEEPY }

internal enum class BotActionPriority(val rank: Int) {
    CIRCADIAN_IDLE(1),
    LIVE_WORK_STATE(2),
    WARDROBE_SHOWCASE(3),
    USER_GESTURE(4)
}

/** Complete 56 living actions (#01..#56) matching the locked animation specification. */
internal enum class BotActionId(val code: Int, val priority: BotActionPriority) {
    // A. Autonomous Idle & Breathing (#01..#10)
    IDLE_BREATHE(1, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_DOUBLE_BLINK(2, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_SLOW_BLINK(3, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_LOOK_AROUND(4, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_CURIOUS_TILT(5, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_MINI_SHIVER(6, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_MINI_HOP(7, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_HUM_SWAY(8, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_DEEP_SIGH(9, BotActionPriority.CIRCADIAN_IDLE),
    IDLE_HALF_SPIN(10, BotActionPriority.CIRCADIAN_IDLE),

    // B. Home Touch & Gesture Interactions (#11..#24)
    TAP_SINGLE_EYE_WINK(11, BotActionPriority.USER_GESTURE),
    GESTURE_PET_HEAD(12, BotActionPriority.USER_GESTURE),
    GESTURE_PAT_HEAD(13, BotActionPriority.USER_GESTURE),
    GESTURE_DOUBLE_TAP_POKE(14, BotActionPriority.USER_GESTURE),
    GESTURE_POKE_3X_POUT(15, BotActionPriority.USER_GESTURE),
    GESTURE_POKE_5X_SHY_CURL(16, BotActionPriority.USER_GESTURE),
    GESTURE_PINCH_DRAG_STRETCH(17, BotActionPriority.USER_GESTURE),
    GESTURE_RELEASE_OVERSHOOT(18, BotActionPriority.USER_GESTURE),
    GESTURE_CIRCLE_RUB_DIZZY(19, BotActionPriority.USER_GESTURE),
    GESTURE_CHIN_LIFT_BLUSH(20, BotActionPriority.USER_GESTURE),
    GESTURE_TWO_FINGER_SQUEEZE(21, BotActionPriority.USER_GESTURE),
    GESTURE_TRACK_FINGER_GAZE(22, BotActionPriority.USER_GESTURE),
    GESTURE_SIDE_TAP_GLANCE(23, BotActionPriority.USER_GESTURE),
    GESTURE_LONG_PRESS_CHARGE(24, BotActionPriority.USER_GESTURE),

    // C. Sensors & Navigation Couplings (#25..#32)
    SENSOR_TILT_PARALLAX(25, BotActionPriority.CIRCADIAN_IDLE),
    SENSOR_SHAKE_DIZZY(26, BotActionPriority.USER_GESTURE),
    PAGER_EXIT_GLANCE(27, BotActionPriority.USER_GESTURE),
    PAGER_ENTER_LANDING(28, BotActionPriority.USER_GESTURE),
    IME_FOCUS_WATCH_KEYBOARD(29, BotActionPriority.LIVE_WORK_STATE),
    IME_TYPING_GAZE_SCAN(30, BotActionPriority.LIVE_WORK_STATE),
    IME_SEND_DASH_FORWARD(31, BotActionPriority.USER_GESTURE),
    SWIPE_UP_OPEN_STRETCH(32, BotActionPriority.USER_GESTURE),

    // D. Circadian Time Rhythms (#33..#38)
    CIRCADIAN_MORNING_STRETCH(33, BotActionPriority.CIRCADIAN_IDLE),
    CIRCADIAN_AFTERNOON_NOD(34, BotActionPriority.CIRCADIAN_IDLE),
    CIRCADIAN_DUSK_WARM_SWAY(35, BotActionPriority.CIRCADIAN_IDLE),
    CIRCADIAN_NIGHT_SLEEPY(36, BotActionPriority.CIRCADIAN_IDLE),
    CIRCADIAN_NIGHT_STARTLE_WAKE(37, BotActionPriority.USER_GESTURE),
    CIRCADIAN_MIDNIGHT_PULSE(38, BotActionPriority.CIRCADIAN_IDLE),

    // E. Real Work & Live Presence Theater (#39..#46)
    WORK_THINKING_ORBIT(39, BotActionPriority.LIVE_WORK_STATE),
    WORK_CLOUD_CODE_SCAN(40, BotActionPriority.LIVE_WORK_STATE),
    WORK_MEMORY_PULSE(41, BotActionPriority.LIVE_WORK_STATE),
    WORK_TASK_COMPLETE_SPIN(42, BotActionPriority.LIVE_WORK_STATE),
    WORK_UNREAD_BOUNCE(43, BotActionPriority.LIVE_WORK_STATE),
    WORK_BLACKBOARD_GLANCE(44, BotActionPriority.LIVE_WORK_STATE),
    WORK_ERROR_FROWN_TILT(45, BotActionPriority.LIVE_WORK_STATE),
    WORK_OFFLINE_RECONNECT(46, BotActionPriority.LIVE_WORK_STATE),

    // F. Wardrobe & Outfit Couplings (#47..#56)
    WARDROBE_HAT_SHAKE_TEST(47, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_SUNGLASSES_COOL(48, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_CROWN_PROUD_HOP(49, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_EARS_TWITCH(50, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_HEADPHONES_GROOVE(51, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_COFFEE_SIP_SIGH(52, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_FINISH_SHEEN(53, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_CUSTOM_CRAFT_SHOW(54, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_REMOVE_SHAKE_OFF(55, BotActionPriority.WARDROBE_SHOWCASE),
    WARDROBE_MILESTONE_CELEBRATE(56, BotActionPriority.WARDROBE_SHOWCASE)
}

/** 10-DOF continuous physical spring rig with secondary accessory lag channel. */
@Stable
internal class BotMotionRig(private val scope: CoroutineScope) {
    // 1. Volume-preserving squash & stretch
    val bodyScaleX = Animatable(1f)
    val bodyScaleY = Animatable(1f)
    // 2. Translation (hop, dodge, drag)
    val bodyOffsetX = Animatable(0f)
    val bodyOffsetY = Animatable(0f)
    // 3. Rotation (tilt, sway, spin)
    val bodyRotationDeg = Animatable(0f)
    // 4. Shear skew (pinch/pull)
    val bodySkewX = Animatable(0f)
    // 5. Independent left/right eye aperture
    val eyeLeftScaleY = Animatable(1f)
    val eyeRightScaleY = Animatable(1f)
    // 6. Parametric Bézier eye mood
    var eyeMood by mutableStateOf(EyeMood.NORMAL)
    // 7. Continuous gaze vector
    val gazeX = Animatable(0f)
    val gazeY = Animatable(0f)
    // 8. Soft blush tint
    val blushAlpha = Animatable(0f)
    // 9. Secondary low-damping spring lag for hats/ears/accessories
    val secondaryLagX = Animatable(0f)
    val secondaryLagY = Animatable(0f)
    val secondaryRotDeg = Animatable(0f)
    // 10. Continuous phase & transient impulse
    var accessoryPhase by mutableFloatStateOf(0f)
    val tapImpulse = Animatable(0f)
    val sheenProgress = Animatable(0f)
    var workTheaterMode by mutableStateOf("")
    var lastAction by mutableStateOf(BotActionId.IDLE_BREATHE)

    private val bodySpring = spring<Float>(dampingRatio = 0.48f, stiffness = 420f)
    private val moveSpring = spring<Float>(dampingRatio = 0.52f, stiffness = 380f)
    private val rotSpring = spring<Float>(dampingRatio = 0.50f, stiffness = 320f)
    private val secondarySpring = spring<Float>(dampingRatio = 0.38f, stiffness = 210f)

    fun impulseSecondary(dx: Float, dy: Float, dRot: Float) {
        scope.launch { secondaryLagX.animateTo(dx.coerceIn(-12f, 12f), spring(0.32f, 340f)); secondaryLagX.animateTo(0f, secondarySpring) }
        scope.launch { secondaryLagY.animateTo(dy.coerceIn(-12f, 12f), spring(0.32f, 340f)); secondaryLagY.animateTo(0f, secondarySpring) }
        scope.launch { secondaryRotDeg.animateTo(dRot.coerceIn(-22f, 22f), spring(0.34f, 300f)); secondaryRotDeg.animateTo(0f, secondarySpring) }
    }

    fun applyLiveDrag(dxPx: Float, dyPx: Float, diameterPx: Float) {
        val normX = (dxPx / (diameterPx.coerceAtLeast(100f))).coerceIn(-0.45f, 0.45f)
        val normY = (dyPx / (diameterPx.coerceAtLeast(100f))).coerceIn(-0.45f, 0.45f)
        lastAction = BotActionId.GESTURE_PINCH_DRAG_STRETCH
        scope.launch {
            bodyOffsetX.snapTo(normX * 26f)
            bodyOffsetY.snapTo(normY * 22f)
            bodyScaleX.snapTo((1f + abs(normX) * 0.28f - abs(normY) * 0.14f).coerceIn(0.82f, 1.24f))
            bodyScaleY.snapTo((1f + abs(normY) * 0.26f - abs(normX) * 0.14f).coerceIn(0.82f, 1.24f))
            bodySkewX.snapTo(normX * 0.28f)
            bodyRotationDeg.snapTo(normX * 14f)
            gazeX.snapTo((normX * 18f).coerceIn(-9f, 9f))
            gazeY.snapTo((normY * 14f).coerceIn(-6f, 6f))
            secondaryLagX.snapTo(-normX * 7f)
            secondaryLagY.snapTo(-normY * 6f)
            secondaryRotDeg.snapTo(-normX * 16f)
        }
    }

    fun releaseDragOvershoot() {
        lastAction = BotActionId.GESTURE_RELEASE_OVERSHOOT
        val jellySpring = spring<Float>(dampingRatio = 0.34f, stiffness = 460f)
        scope.launch { bodyOffsetX.animateTo(0f, jellySpring) }
        scope.launch { bodyOffsetY.animateTo(0f, jellySpring) }
        scope.launch { bodyScaleX.animateTo(1f, jellySpring) }
        scope.launch { bodyScaleY.animateTo(1f, jellySpring) }
        scope.launch { bodySkewX.animateTo(0f, jellySpring) }
        scope.launch { bodyRotationDeg.animateTo(0f, jellySpring) }
        scope.launch { gazeX.animateTo(0f, moveSpring) }
        scope.launch { gazeY.animateTo(0f, moveSpring) }
        scope.launch { secondaryLagX.animateTo(0f, secondarySpring) }
        scope.launch { secondaryLagY.animateTo(0f, secondarySpring) }
        scope.launch { secondaryRotDeg.animateTo(0f, secondarySpring) }
    }

    fun perform(action: BotActionId, leftEye: Boolean = true) {
        lastAction = action
        scope.launch {
            tapImpulse.snapTo(1f)
            tapImpulse.animateTo(0f, spring(0.45f, 320f))
        }
        when (action) {
            BotActionId.IDLE_DOUBLE_BLINK -> scope.launch {
                repeat(2) {
                    launch { eyeLeftScaleY.animateTo(0.08f, tween(65)); eyeLeftScaleY.animateTo(1f, spring(0.62f, 540f)) }
                    launch { eyeRightScaleY.animateTo(0.08f, tween(65)); eyeRightScaleY.animateTo(1f, spring(0.62f, 540f)) }
                    delay(140)
                }
            }
            BotActionId.IDLE_SLOW_BLINK -> scope.launch {
                launch { eyeLeftScaleY.animateTo(0.10f, tween(170)); delay(90); eyeLeftScaleY.animateTo(1f, tween(190)) }
                launch { eyeRightScaleY.animateTo(0.10f, tween(170)); delay(90); eyeRightScaleY.animateTo(1f, tween(190)) }
            }
            BotActionId.IDLE_LOOK_AROUND -> scope.launch {
                val tx = listOf(-7.5f, 7.5f, -5.5f, 6f).random()
                val ty = listOf(-4f, 2.5f, -2f, 3.5f).random()
                launch { gazeX.animateTo(tx, moveSpring) }
                launch { gazeY.animateTo(ty, moveSpring) }
                delay(1100)
                launch { gazeX.animateTo(0f, moveSpring) }
                launch { gazeY.animateTo(0f, moveSpring) }
            }
            BotActionId.IDLE_CURIOUS_TILT -> scope.launch {
                val dir = if (System.nanoTime() % 2L == 0L) 1f else -1f
                launch { bodyRotationDeg.animateTo(11f * dir, rotSpring) }
                launch { eyeLeftScaleY.animateTo(if (dir > 0) 1.12f else 0.78f, bodySpring) }
                launch { eyeRightScaleY.animateTo(if (dir > 0) 0.78f else 1.12f, bodySpring) }
                impulseSecondary(-4f * dir, 1.5f, -12f * dir)
                delay(1150)
                launch { bodyRotationDeg.animateTo(0f, rotSpring) }
                launch { eyeLeftScaleY.animateTo(1f, bodySpring) }
                launch { eyeRightScaleY.animateTo(1f, bodySpring) }
            }
            BotActionId.IDLE_MINI_SHIVER, BotActionId.WARDROBE_REMOVE_SHAKE_OFF -> scope.launch {
                for (i in 0 until 4) {
                    val s = if (i % 2 == 0) 1f else -1f
                    bodyRotationDeg.animateTo(6.5f * s, tween(45))
                    secondaryRotDeg.animateTo(-14f * s, tween(50))
                }
                bodyRotationDeg.animateTo(0f, rotSpring)
                secondaryRotDeg.animateTo(0f, secondarySpring)
            }
            BotActionId.IDLE_MINI_HOP, BotActionId.WORK_UNREAD_BOUNCE, BotActionId.GESTURE_PAT_HEAD -> scope.launch {
                launch { bodyScaleX.animateTo(1.10f, tween(80)); bodyScaleX.animateTo(0.92f, tween(110)); bodyScaleX.animateTo(1f, bodySpring) }
                launch { bodyScaleY.animateTo(0.88f, tween(80)); bodyScaleY.animateTo(1.10f, tween(110)); bodyScaleY.animateTo(1f, bodySpring) }
                launch { bodyOffsetY.animateTo(-18f, spring(0.55f, 440f)); bodyOffsetY.animateTo(0f, spring(0.42f, 380f)) }
                impulseSecondary(0f, 8f, 6f)
            }
            BotActionId.IDLE_HUM_SWAY, BotActionId.WARDROBE_HEADPHONES_GROOVE -> scope.launch {
                repeat(2) {
                    bodyRotationDeg.animateTo(6f, tween(300, easing = FastOutSlowInEasing))
                    secondaryRotDeg.animateTo(-8f, tween(320))
                    bodyRotationDeg.animateTo(-6f, tween(300, easing = FastOutSlowInEasing))
                    secondaryRotDeg.animateTo(8f, tween(320))
                }
                bodyRotationDeg.animateTo(0f, rotSpring)
                secondaryRotDeg.animateTo(0f, secondarySpring)
            }
            BotActionId.IDLE_DEEP_SIGH, BotActionId.WARDROBE_COFFEE_SIP_SIGH -> scope.launch {
                launch { bodyScaleX.animateTo(1.06f, tween(520)); bodyScaleX.animateTo(1f, tween(680)) }
                launch { bodyScaleY.animateTo(1.06f, tween(520)); bodyScaleY.animateTo(1f, tween(680)) }
                eyeMood = EyeMood.PETTED
                delay(1200)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.IDLE_HALF_SPIN, BotActionId.WORK_TASK_COMPLETE_SPIN, BotActionId.WARDROBE_CUSTOM_CRAFT_SHOW, BotActionId.WARDROBE_MILESTONE_CELEBRATE -> scope.launch {
                eyeMood = EyeMood.HAPPY
                launch { bodyOffsetY.animateTo(-16f, spring(0.5f, 420f)); bodyOffsetY.animateTo(0f, bodySpring) }
                launch { bodyScaleX.animateTo(-1f, tween(190)); bodyScaleX.animateTo(1f, spring(0.50f, 380f)) }
                launch { sheenProgress.snapTo(0f); sheenProgress.animateTo(1f, tween(450)); sheenProgress.animateTo(0f, tween(300)) }
                impulseSecondary(0f, 9f, 18f)
                delay(1100)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.TAP_SINGLE_EYE_WINK -> scope.launch {
                val target = if (leftEye) eyeLeftScaleY else eyeRightScaleY
                target.animateTo(0.10f, tween(70))
                bodyRotationDeg.animateTo(if (leftEye) -5f else 5f, rotSpring)
                delay(380)
                target.animateTo(1f, spring(0.55f, 500f))
                bodyRotationDeg.animateTo(0f, rotSpring)
            }
            BotActionId.GESTURE_PET_HEAD -> scope.launch {
                eyeMood = EyeMood.PETTED
                launch { blushAlpha.animateTo(0.68f, tween(200)) }
                launch { bodyScaleX.animateTo(1.11f, bodySpring) }
                launch { bodyScaleY.animateTo(0.89f, bodySpring) }
                launch { bodyOffsetY.animateTo(5f, bodySpring) }
                impulseSecondary(3f, 5f, 7f)
                delay(1350)
                eyeMood = EyeMood.NORMAL
                launch { blushAlpha.animateTo(0f, tween(350)) }
                launch { bodyScaleX.animateTo(1f, bodySpring) }
                launch { bodyScaleY.animateTo(1f, bodySpring) }
                launch { bodyOffsetY.animateTo(0f, bodySpring) }
            }
            BotActionId.GESTURE_DOUBLE_TAP_POKE -> scope.launch {
                eyeMood = EyeMood.HAPPY
                launch { bodyOffsetY.animateTo(-20f, spring(0.45f, 480f)); bodyOffsetY.animateTo(0f, spring(0.38f, 400f)) }
                launch { bodyRotationDeg.animateTo(9f, spring(0.45f, 420f)); bodyRotationDeg.animateTo(0f, rotSpring) }
                impulseSecondary(-6f, 8f, -15f)
                delay(900)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.GESTURE_POKE_3X_POUT -> scope.launch {
                eyeMood = EyeMood.POUT
                launch { bodyOffsetX.animateTo(16f, spring(0.45f, 460f)); delay(800); bodyOffsetX.animateTo(0f, moveSpring) }
                launch { bodyScaleX.animateTo(1.09f, bodySpring); delay(800); bodyScaleX.animateTo(1f, bodySpring) }
                launch { bodyScaleY.animateTo(1.07f, bodySpring); delay(800); bodyScaleY.animateTo(1f, bodySpring) }
                launch { blushAlpha.animateTo(0.45f, tween(150)); delay(900); blushAlpha.animateTo(0f, tween(300)) }
                impulseSecondary(-9f, 4f, -18f)
                delay(1100)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.GESTURE_POKE_5X_SHY_CURL -> scope.launch {
                eyeMood = EyeMood.POUT
                launch { bodyScaleX.animateTo(0.90f, bodySpring) }
                launch { bodyScaleY.animateTo(0.86f, bodySpring) }
                launch { gazeX.animateTo(-8f, moveSpring) }
                delay(1100)
                eyeMood = EyeMood.NORMAL
                launch { gazeX.animateTo(3f, moveSpring); delay(450); gazeX.animateTo(0f, moveSpring) }
                launch { bodyScaleX.animateTo(1f, bodySpring) }
                launch { bodyScaleY.animateTo(1f, bodySpring) }
            }
            BotActionId.GESTURE_CIRCLE_RUB_DIZZY, BotActionId.SENSOR_SHAKE_DIZZY -> scope.launch {
                eyeMood = EyeMood.DIZZY
                repeat(3) { i ->
                    val s = if (i % 2 == 0) 1f else -1f
                    bodyRotationDeg.animateTo(14f * s, tween(110))
                    secondaryRotDeg.animateTo(-22f * s, tween(120))
                }
                bodyRotationDeg.animateTo(0f, rotSpring)
                secondaryRotDeg.animateTo(0f, secondarySpring)
                delay(1450)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.GESTURE_CHIN_LIFT_BLUSH -> scope.launch {
                eyeMood = EyeMood.PETTED
                launch { bodyOffsetY.animateTo(-8f, bodySpring); delay(900); bodyOffsetY.animateTo(0f, bodySpring) }
                launch { gazeY.animateTo(-5f, moveSpring); delay(900); gazeY.animateTo(0f, moveSpring) }
                launch { blushAlpha.animateTo(0.75f, tween(180)); delay(1000); blushAlpha.animateTo(0f, tween(350)) }
                delay(1000)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.GESTURE_TWO_FINGER_SQUEEZE -> scope.launch {
                launch { bodyScaleX.animateTo(0.84f, tween(120)); bodyScaleX.animateTo(1.12f, spring(0.36f, 440f)); bodyScaleX.animateTo(1f, bodySpring) }
                launch { bodyScaleY.animateTo(1.16f, tween(120)); bodyScaleY.animateTo(0.90f, spring(0.36f, 440f)); bodyScaleY.animateTo(1f, bodySpring) }
                impulseSecondary(0f, -8f, 10f)
            }
            BotActionId.GESTURE_LONG_PRESS_CHARGE -> scope.launch {
                launch { bodyScaleX.animateTo(1.10f, tween(220)); bodyScaleX.animateTo(1f, bodySpring) }
                launch { bodyScaleY.animateTo(0.88f, tween(220)); bodyScaleY.animateTo(1f, bodySpring) }
                impulseSecondary(0f, 6f, 0f)
            }
            BotActionId.PAGER_ENTER_LANDING -> scope.launch {
                launch { bodyScaleX.snapTo(1.10f); bodyScaleX.animateTo(1f, spring(0.45f, 420f)) }
                launch { bodyScaleY.snapTo(0.90f); bodyScaleY.animateTo(1f, spring(0.45f, 420f)) }
                impulseSecondary(0f, 7f, 6f)
            }
            BotActionId.IME_SEND_DASH_FORWARD -> scope.launch {
                launch { bodyOffsetY.animateTo(-14f, tween(90)); bodyOffsetY.animateTo(0f, bodySpring) }
                launch { bodyScaleY.animateTo(1.10f, tween(90)); bodyScaleY.animateTo(1f, bodySpring) }
            }
            BotActionId.CIRCADIAN_MORNING_STRETCH -> scope.launch {
                launch { bodyScaleY.animateTo(1.16f, tween(450)); bodyScaleY.animateTo(0.94f, tween(140)); bodyScaleY.animateTo(1f, bodySpring) }
                launch { bodyScaleX.animateTo(0.90f, tween(450)); bodyScaleX.animateTo(1.06f, tween(140)); bodyScaleX.animateTo(1f, bodySpring) }
                impulseSecondary(0f, -7f, 8f)
            }
            BotActionId.CIRCADIAN_AFTERNOON_NOD -> scope.launch {
                eyeMood = EyeMood.SLEEPY
                bodyRotationDeg.animateTo(8f, tween(480))
                delay(320)
                eyeMood = EyeMood.WIDE
                bodyRotationDeg.animateTo(-3f, spring(0.45f, 520f))
                bodyRotationDeg.animateTo(0f, rotSpring)
                delay(420)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.CIRCADIAN_NIGHT_SLEEPY -> {
                eyeMood = EyeMood.SLEEPY
            }
            BotActionId.CIRCADIAN_NIGHT_STARTLE_WAKE -> scope.launch {
                eyeMood = EyeMood.WIDE
                launch { bodyOffsetY.animateTo(-18f, spring(0.42f, 560f)); bodyOffsetY.animateTo(0f, bodySpring) }
                impulseSecondary(0f, 10f, -12f)
                delay(650)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.WARDROBE_HAT_SHAKE_TEST, BotActionId.WARDROBE_EARS_TWITCH -> scope.launch {
                repeat(2) { i ->
                    val s = if (i % 2 == 0) 1f else -1f
                    bodyRotationDeg.animateTo(8f * s, tween(90))
                    secondaryRotDeg.animateTo(-18f * s, tween(110))
                }
                bodyRotationDeg.animateTo(0f, rotSpring)
                secondaryRotDeg.animateTo(0f, secondarySpring)
            }
            BotActionId.WARDROBE_SUNGLASSES_COOL -> scope.launch {
                launch { bodyOffsetY.animateTo(-6f, bodySpring); delay(800); bodyOffsetY.animateTo(0f, bodySpring) }
                launch { bodyRotationDeg.animateTo(-9f, rotSpring); delay(800); bodyRotationDeg.animateTo(0f, rotSpring) }
                impulseSecondary(4f, -3f, -10f)
            }
            BotActionId.WARDROBE_CROWN_PROUD_HOP -> scope.launch {
                eyeMood = EyeMood.HAPPY
                launch { bodyScaleY.animateTo(1.12f, bodySpring); bodyScaleY.animateTo(1f, bodySpring) }
                launch { bodyOffsetY.animateTo(-16f, spring(0.45f, 440f)); bodyOffsetY.animateTo(0f, bodySpring) }
                launch { eyeRightScaleY.animateTo(0.10f, tween(80)); delay(340); eyeRightScaleY.animateTo(1f, spring(0.55f, 500f)) }
                impulseSecondary(0f, 9f, 8f)
                delay(900)
                eyeMood = EyeMood.NORMAL
            }
            BotActionId.WARDROBE_FINISH_SHEEN -> scope.launch {
                sheenProgress.snapTo(0f)
                sheenProgress.animateTo(1f, tween(520))
                sheenProgress.animateTo(0f, tween(320))
            }
            BotActionId.WORK_ERROR_FROWN_TILT -> scope.launch {
                eyeMood = EyeMood.POUT
                bodyRotationDeg.animateTo(-10f, rotSpring)
                delay(900)
                bodyRotationDeg.animateTo(0f, rotSpring)
                eyeMood = EyeMood.NORMAL
            }
            else -> Unit
        }
    }
}

@Composable
internal fun rememberTiltAndShakeSensor(
    enabled: Boolean,
    onTilt: (Float, Float) -> Unit,
    onShake: () -> Unit
) {
    val context = LocalContext.current
    val latestTilt by rememberUpdatedState(onTilt)
    val latestShake by rememberUpdatedState(onShake)
    DisposableEffect(context, enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return@DisposableEffect onDispose {}
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return@DisposableEffect onDispose {}
        var lastShakeMs = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]
                latestTilt((-ax * 0.9f).coerceIn(-6.5f, 6.5f), ((ay - 5f) * 0.5f).coerceIn(-4.5f, 4.5f))
                val g = sqrt(ax * ax + ay * ay + az * az) / 9.81f
                val now = System.currentTimeMillis()
                if (g > 2.35f && now - lastShakeMs > 2400L) {
                    lastShakeMs = now
                    latestShake()
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }
}

/** Draw parametric Bézier eyes supporting all moods + independent L/R aperture + subtle blush & work theater. */
internal fun DrawScope.drawLivingBotEyesAndTheater(
    scale: Float,
    eyeShiftX: Float,
    eyeShiftY: Float,
    leftScaleY: Float,
    rightScaleY: Float,
    mood: EyeMood,
    blushAlpha: Float,
    workTheater: String,
    phase: Float
) {
    val s = scale
    // Soft cheek blush micro-glow (no cartoon stickers)
    if (blushAlpha > 0.01f) {
        drawOval(
            color = Color(0xFFFF8FA3).copy(alpha = blushAlpha * 0.55f),
            topLeft = Offset((31f + eyeShiftX) * s, (54f + eyeShiftY) * s),
            size = Size(13f * s, 7.5f * s)
        )
        drawOval(
            color = Color(0xFFFF8FA3).copy(alpha = blushAlpha * 0.55f),
            topLeft = Offset((64f + eyeShiftX) * s, (46f + eyeShiftY) * s),
            size = Size(13f * s, 7.5f * s)
        )
    }

    rotate(-26f, Offset((58f + eyeShiftX) * s, (44f + eyeShiftY) * s)) {
        val lx = (44.5f + eyeShiftX) * s
        val rx = (59.5f + eyeShiftX) * s
        val cy = (44f + eyeShiftY) * s
        val strokeW = (3.4f * s).coerceAtLeast(2.2f)
        when (mood) {
            EyeMood.HAPPY -> {
                for (ex in listOf(lx, rx)) {
                    val p = Path().apply {
                        moveTo(ex, cy + 3f * s)
                        quadraticTo(ex + 4.3f * s, cy - 8f * s, ex + 8.6f * s, cy + 3f * s)
                    }
                    drawPath(p, Color.White, style = Stroke(width = strokeW, cap = StrokeCap.Round))
                }
            }
            EyeMood.PETTED -> {
                for (ex in listOf(lx, rx)) {
                    val p = Path().apply {
                        moveTo(ex, cy - 2f * s)
                        quadraticTo(ex + 4.3f * s, cy + 8f * s, ex + 8.6f * s, cy - 2f * s)
                    }
                    drawPath(p, Color.White, style = Stroke(width = strokeW, cap = StrokeCap.Round))
                }
            }
            EyeMood.POUT -> {
                val lp = Path().apply {
                    moveTo(lx, cy - 5f * s); lineTo(lx + 8.2f * s, cy); lineTo(lx, cy + 5f * s)
                }
                val rp = Path().apply {
                    moveTo(rx + 8.2f * s, cy - 5f * s); lineTo(rx, cy); lineTo(rx + 8.2f * s, cy + 5f * s)
                }
                drawPath(lp, Color.White, style = Stroke(width = strokeW, cap = StrokeCap.Round))
                drawPath(rp, Color.White, style = Stroke(width = strokeW, cap = StrokeCap.Round))
            }
            EyeMood.DIZZY -> {
                for (ex in listOf(lx + 4.3f * s, rx + 4.3f * s)) {
                    drawCircle(Color.White, radius = 5.4f * s, center = Offset(ex, cy), style = Stroke(width = strokeW * 0.72f))
                    drawCircle(Color.White, radius = 2.1f * s, center = Offset(ex + cos(phase * 4f) * 1.4f * s, cy + sin(phase * 4f) * 1.4f * s))
                }
            }
            EyeMood.WIDE -> {
                drawOval(Color.White, Offset(lx - 1.5f * s, cy - 12.5f * s), Size(11.6f * s, 25f * s))
                drawOval(Color.White, Offset(rx - 1.5f * s, cy - 12.5f * s), Size(11.6f * s, 25f * s))
            }
            EyeMood.SLEEPY -> {
                drawRoundRect(Color.White, Offset(lx, cy - 2f * s), Size(8.6f * s, 4.4f * s), CornerRadius(3f * s, 3f * s))
                drawRoundRect(Color.White, Offset(rx, cy - 2f * s), Size(8.6f * s, 4.4f * s), CornerRadius(3f * s, 3f * s))
            }
            EyeMood.NORMAL -> {
                val lh = (23f * leftScaleY).coerceAtLeast(3.2f) * s
                val rh = (23f * rightScaleY).coerceAtLeast(3.2f) * s
                drawRoundRect(Color.White, Offset(lx, (32.5f * s) + (23f * s - lh) / 2f + eyeShiftY * s), Size(8.6f * s, lh), CornerRadius(5f * s, 5f * s))
                drawRoundRect(Color.White, Offset(rx, (32.5f * s) + (23f * s - rh) / 2f + eyeShiftY * s), Size(8.6f * s, rh), CornerRadius(5f * s, 5f * s))
            }
        }
    }

    // Minimalist live work theater (geometric micro-accents, zero text/emoji clutter)
    when (workTheater) {
        "thinking" -> {
            for (k in 0 until 3) {
                val a = phase * 1.4f + k * (2f * PI.toFloat() / 3f)
                val px = (50f + cos(a) * 44f) * s
                val py = (50f + sin(a) * 44f) * s
                drawCircle(Color.White.copy(alpha = 0.55f), radius = (2.0f + k * 0.4f) * s, center = Offset(px, py))
            }
        }
        "coding" -> {
            drawRoundRect(
                color = Color.White.copy(alpha = 0.16f),
                topLeft = Offset(24f * s, 72f * s),
                size = Size(52f * s, 14f * s),
                cornerRadius = CornerRadius(4f * s, 4f * s)
            )
            val barW = (18f + 16f * (0.5f + 0.5f * sin(phase * 3f))) * s
            drawLine(
                color = Color(0xFF38BDF8).copy(alpha = 0.78f),
                start = Offset(29f * s, 79f * s),
                end = Offset(29f * s + barW, 79f * s),
                strokeWidth = (2.2f * s).coerceAtLeast(1.6f),
                cap = StrokeCap.Round
            )
        }
        "sleepy" -> {
            val drift = (phase * 0.35f) % 1f
            drawCircle(
                color = Color.White.copy(alpha = (1f - drift) * 0.45f),
                radius = (2.4f + drift * 2.4f) * s,
                center = Offset((80f + drift * 8f) * s, (18f - drift * 12f) * s),
                style = Stroke(width = (1.4f * s).coerceAtLeast(1.1f))
            )
        }
    }
}

internal fun isNightCircadianHour(): Boolean {
    val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return hr >= 23 || hr < 6
}
