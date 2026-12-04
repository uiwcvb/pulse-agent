package dev.bubuki.proactive

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser

private val nativePaths = mapOf(
    "back" to "M15 5L8 12L15 19",
    "next" to "M9 6L15 12L9 18",
    "chevron_down" to "M6 9L12 15L18 9",
    "chevron_up" to "M6 15L12 9L18 15",
    "plus" to "M12 5V19M5 12H19",
    "close" to "M6.5 6.5L17.5 17.5M17.5 6.5L6.5 17.5",
    "search" to "M16.5 10.5A6 6 0 1 1 4.5 10.5A6 6 0 1 1 16.5 10.5M15.5 15.5L20 20",
    "send" to "M12 19V5M6 11L12 5L18 11",
    "more" to "M5 12h0.1M12 12h0.1M19 12h0.1",
    "reply" to "M9 14L4 9L9 4M4 9H14.5A5.5 5.5 0 0 1 20 14.5V19",
    "check" to "M4.5 12.5L9.2 17L19.5 6.5",
    "check_double" to "M2.5 12.5L6.8 16.8L15.5 7.5M9.5 12.5L13.8 16.8L22 8",
    "attach" to "M21.4 11.1L12.2 20.3A6 6 0 0 1 3.7 11.8L12.9 2.6A4 4 0 0 1 18.6 8.3L9.4 17.5A2 2 0 0 1 6.6 14.7L15.1 6.2",
    "image" to "M4.5 6.5A2 2 0 0 1 6.5 4.5H17.5A2 2 0 0 1 19.5 6.5V17.5A2 2 0 0 1 17.5 19.5H6.5A2 2 0 0 1 4.5 17.5V6.5ZM8.5 9.5A1 1 0 1 0 8.5 9.4ZM5 17L10 12L13.5 15.5L16 13L19 16.5",
    "refresh" to "M19.5 8.5A8 8 0 1 0 20 14.5M19.5 4V8.5H15",
    "sticker" to "M12 3A9 9 0 1 0 21 12C21 10.5 20.5 9 19.5 8M15 20.5C15 16.5 16.5 15 20.5 15M9 10H9.1M15 10H15.1M9.5 15C10.8 16.3 13.2 16.3 14.5 15",
    "edit" to "M16.5 3.5A2.1 2.1 0 0 1 19.5 6.5L7 19L3 20L4 16L16.5 3.5Z",
    "broom" to "M19 5L14 10M4 20L9 15M14.5 6.5L17.5 9.5L9 18L5 19L6 15L14.5 6.5Z",
    "stop" to "M6.5 6.5H17.5V17.5H6.5Z",
    "user" to "M12 11A4 4 0 1 0 12 3A4 4 0 1 0 12 11ZM5 20C5 16.5 8.1 14 12 14C15.9 14 19 16.5 19 20",
    "cloud" to "M6.5 18H17.5A4 4 0 0 0 18 10A5.5 5.5 0 0 0 7.5 8.5A4.5 4.5 0 0 0 6.5 18Z",
    "screen" to "M4 5A2 2 0 0 1 6 3H18A2 2 0 0 1 20 5V15A2 2 0 0 1 18 17H6A2 2 0 0 1 4 15V5ZM9 21H15M12 17V21",
    "phone" to "M7.5 3.5H16.5A1.5 1.5 0 0 1 18 5V19A1.5 1.5 0 0 1 16.5 20.5H7.5A1.5 1.5 0 0 1 6 19V5A1.5 1.5 0 0 1 7.5 3.5ZM11 17.5H13",
    "camera" to "M4 8.5A2 2 0 0 1 6 6.5H8L9.5 4.5H14.5L16 6.5H18A2 2 0 0 1 20 8.5V17.5A2 2 0 0 1 18 19.5H6A2 2 0 0 1 4 17.5V8.5ZM15.5 13A3.5 3.5 0 1 1 8.5 13A3.5 3.5 0 1 1 15.5 13",
    "spark" to "M12 3L14.2 9.8L21 12L14.2 14.2L12 21L9.8 14.2L3 12L9.8 9.8Z",
    "chat" to "M20 11.5C20 15.8 16.9 18.5 12.5 18.5H7.5L4 21.5V11.5C4 7.2 7.1 4.5 11.5 4.5H12.5C16.9 4.5 20 7.2 20 11.5Z",
    "tools" to "M12 2L20.5 6.8V17.2L12 22L3.5 17.2V6.8L12 2ZM3.5 6.8L12 11.6L20.5 6.8M12 11.6V22",
    "folder" to "M3.5 7V5.5A1.5 1.5 0 0 1 5 4H9.5L12 6.5H19A1.5 1.5 0 0 1 20.5 8V18.5A1.5 1.5 0 0 1 19 20H5A1.5 1.5 0 0 1 3.5 18.5Z",
    "file" to "M14 3.5H6.5A2 2 0 0 0 4.5 5.5V18.5A2 2 0 0 0 6.5 20.5H17.5A2 2 0 0 0 19.5 18.5V9L14 3.5ZM14 3.5V9H19.5M8.5 13H15.5M8.5 16.5H13",
    "clock" to "M20.5 12A8.5 8.5 0 1 1 3.5 12A8.5 8.5 0 1 1 20.5 12M12 7V12L15.5 14",
    "settings" to "M4 7.5H7M13 7.5H20M4 16.5H11M17 16.5H20M13 7.5A3 3 0 1 1 7 7.5A3 3 0 1 1 13 7.5M17 16.5A3 3 0 1 1 11 16.5A3 3 0 1 1 17 16.5",
    "copy" to "M9.5 8.5H17.5A1.5 1.5 0 0 1 19 10V18.5A1.5 1.5 0 0 1 17.5 20H9.5A1.5 1.5 0 0 1 8 18.5V10A1.5 1.5 0 0 1 9.5 8.5ZM15.5 8.5V5.5A1.5 1.5 0 0 0 14 4H5.5A1.5 1.5 0 0 0 4 5.5V14A1.5 1.5 0 0 0 5.5 15.5H8",
    "pin" to "M8.5 3.5H15.5L14.5 9.5L18 13H6L9.5 9.5ZM12 13V20.5",
    "hide" to "M3.5 3.5L20.5 20.5M10.6 5.2L12 5C18 5 21.5 12 21.5 12L18.8 15.3M6.6 6.6C4.2 8.9 2.5 12 2.5 12C2.5 12 6 19 12 19C14.7 19 17 17.7 17 17.7",
    "vault" to "M12 3.5L20.5 8L12 12.5L3.5 8L12 3.5ZM3.5 12L12 16.5L20.5 12M3.5 16L12 20.5L20.5 16",
    "moon" to "M20.2 13.4C16.5 14.3 10.2 10.5 11.1 3.8C2.4 4.7 1.4 19.2 12.2 20.4C18.5 20.4 19.8 15.5 20.2 13.4Z",
    "bell" to "M5.5 10C5.5 2 18.5 2 18.5 10C18.5 16.2 21 16.8 21 16.8H3C3 16.8 5.5 16.2 5.5 10M9.5 19.5C9.5 22.5 14.5 22.5 14.5 19.5",
    "share" to "M7.5 8.5H17.5L14.2 5.2M16.5 15.5H6.5L9.8 18.8",
    "terminal" to "M4 6A2 2 0 0 1 6 4H18A2 2 0 0 1 20 6V18A2 2 0 0 1 18 20H6A2 2 0 0 1 4 18V6ZM8 9.5L11 12L8 14.5M12.5 14.5H16",
    "trash" to "M4.5 6.5H19.5M9.5 6.5V4.5H14.5V6.5M6.5 6.5L7.5 19.5H16.5L17.5 6.5M10 10.5V16M14 10.5V16",
    "download" to "M12 4V15.5M12 15.5L7.5 11M12 15.5L16.5 11M5 19.5H19",
    "upload" to "M12 15.5V4M12 4L7.5 8.5M12 4L16.5 8.5M5 19.5H19",
    "expand" to "M4.5 9.5V4.5H9.5M14.5 4.5H19.5V9.5M19.5 14.5V19.5H14.5M9.5 19.5H4.5V14.5",
    "image" to "M4.5 6A1.5 1.5 0 0 1 6 4.5H18A1.5 1.5 0 0 1 19.5 6V18A1.5 1.5 0 0 1 18 19.5H6A1.5 1.5 0 0 1 4.5 18V6ZM8.5 9.5A1.2 1.2 0 1 0 8.5 9.6M5 16.5L9.5 12L13 15.5L15.5 13L19 16.5",
    "edit" to "M4.5 19.5H8.5L18.5 9.5L14.5 5.5L4.5 15.5V19.5ZM12.5 7.5L16.5 11.5",
    "keyboard" to "M3.5 7A1.5 1.5 0 0 1 5 5.5H19A1.5 1.5 0 0 1 20.5 7V17A1.5 1.5 0 0 1 19 18.5H5A1.5 1.5 0 0 1 3.5 17V7ZM7 9.5H8.5M11.2 9.5H12.8M15.5 9.5H17M7 13H8.5M11.2 13H12.8M15.5 13H17M8.5 16H15.5",
    "shield" to "M12 3L19 6V11.5C19 16 15.8 19.6 12 21C8.2 19.6 5 16 5 11.5V6L12 3ZM9.2 12L11.2 14L15 10",
    "layers" to "M12 4L20 8.2L12 12.4L4 8.2L12 4ZM4 12.2L12 16.4L20 12.2M4 16.2L12 20.4L20 16.2"
)

@Composable
internal fun PulseIcon(name: String, color: Color, modifier: Modifier = Modifier.size(20.dp)) {
    val path = remember(name) { PathParser.createPathFromPathData(nativePaths[name] ?: nativePaths.getValue("next")) }
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }
    Canvas(modifier) {
        val scale = size.minDimension / 24f
        paint.color = android.graphics.Color.argb(
            (color.alpha * 255).toInt(),
            (color.red * 255).toInt(),
            (color.green * 255).toInt(),
            (color.blue * 255).toInt()
        )
        paint.strokeWidth = when (name) {
            "more" -> 3.0f
            "send", "plus", "back", "reply", "check_double" -> 2.1f
            else -> 1.8f
        }
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.translate((size.width - 24f * scale) / 2f, (size.height - 24f * scale) / 2f)
            native.scale(scale, scale)
            native.drawPath(path, paint)
            native.restore()
        }
    }
}

private val shapePaths: Map<String, String>
    get() = BotAvatarView.shapePaths

@Composable
internal fun PulseAvatar(
    bot: PulseBot,
    state: NativePulseState,
    diameter: Dp = 44.dp,
    showStatusDot: Boolean = false,
    ringColor: Color = Color(0xFF1C1C1E),
    gazeShiftX: Float = 0f,
    gazeShiftY: Float = 0f,
    enableLiveBlink: Boolean = false,
    jellySquash: Float = 0f,
    motionRig: BotMotionRig? = null
) {
    val radius = diameter * 0.36f
    val image = state.avatars[bot.id]
    val isBusy = state.streamBotId == bot.id || state.workingBot == bot.id || state.busyBot == bot.id
    val dotSize = (diameter * 0.26f).coerceIn(10.dp, 15.dp)
    val baseColor = remember(bot.color) {
        BotAvatarView.parseColorSafe(bot.color, Color(0xFFB568F7))
    }
    val useWhalechanStamp = remember(bot.id, bot.shape) {
        BotAvatarView.isWhalechanStamp(bot.id, bot.shape)
    }
    val reduceMotion = LocalReduceMotion.current
    val powerSave = LocalPowerSaveMode.current
    val lifecycleStarted = rememberLifecycleStarted()
    val blinkAnim = remember(bot.id) { androidx.compose.animation.core.Animatable(1f) }
    val breathAnim = remember(bot.id) { androidx.compose.animation.core.Animatable(0f) }
    val shouldAnimateLive = (enableLiveBlink || diameter >= 96.dp) && !reduceMotion && !powerSave && lifecycleStarted
    LaunchedEffect(shouldAnimateLive, bot.id) {
        if (!shouldAnimateLive) {
            blinkAnim.snapTo(1f)
            return@LaunchedEffect
        }
        var cycle = 0
        while (true) {
            kotlinx.coroutines.delay(if (cycle % 3 == 2) 4800L else 3200L)
            blinkAnim.animateTo(0.08f, androidx.compose.animation.core.tween(70))
            blinkAnim.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 520f))
            if (cycle % 4 == 3) {
                kotlinx.coroutines.delay(130L)
                blinkAnim.animateTo(0.10f, androidx.compose.animation.core.tween(60))
                blinkAnim.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.66f, stiffness = 540f))
            }
            cycle++
        }
    }
    LaunchedEffect(shouldAnimateLive, isBusy, bot.id) {
        if (!shouldAnimateLive) {
            breathAnim.snapTo(0f)
            return@LaunchedEffect
        }
        while (true) {
            val dur = if (isBusy) 850 else 2100
            val peak = if (isBusy) 1f else 0.65f
            breathAnim.animateTo(peak, androidx.compose.animation.core.tween(dur, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            breathAnim.animateTo(0f, androidx.compose.animation.core.tween(dur, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }
    // Continuous phase clock for wardrobe secondary micro-animations (ears/headphones/steam/orbits)
    LaunchedEffect(shouldAnimateLive, motionRig) {
        if (!shouldAnimateLive || motionRig == null) return@LaunchedEffect
        while (true) {
            motionRig.accessoryPhase = (motionRig.accessoryPhase + 0.085f) % (6.2831855f * 4f)
            kotlinx.coroutines.delay(32L)
        }
    }

    val equipped = bot.wardrobe
    val customItems = state.wardrobeCustomItems
    val finishId = equipped["finish"].orEmpty()
    val auraId = equipped["aura"].orEmpty()
    val hatItem = remember(equipped["hat"], customItems) { BotWardrobeCatalog.resolve(equipped["hat"].orEmpty(), customItems) }
    val eyeItem = remember(equipped["eyewear"], customItems) { BotWardrobeCatalog.resolve(equipped["eyewear"].orEmpty(), customItems) }
    val accItem = remember(equipped["accessory"], customItems) { BotWardrobeCatalog.resolve(equipped["accessory"].orEmpty(), customItems) }
    val customAuraItem = remember(auraId, customItems) {
        if (auraId.startsWith("custom_")) BotWardrobeCatalog.resolve(auraId, customItems) else null
    }

    val phase = motionRig?.accessoryPhase ?: 0f
    val lagX = motionRig?.secondaryLagX?.value ?: 0f
    val lagY = motionRig?.secondaryLagY?.value ?: 0f
    val lagRot = motionRig?.secondaryRotDeg?.value ?: 0f
    val tapImp = motionRig?.tapImpulse?.value ?: 0f
    val sheen = motionRig?.sheenProgress?.value ?: 0f
    val rigEyeX = ((motionRig?.gazeX?.value ?: 0f) + gazeShiftX).coerceIn(-10f, 10f)
    val rigEyeY = ((motionRig?.gazeY?.value ?: 0f) + gazeShiftY).coerceIn(-7f, 7f)

    Box(
        Modifier.size(diameter).graphicsLayer {
            val b = breathAnim.value
            val sq = jellySquash.coerceIn(-0.18f, 0.24f)
            val rigSx = motionRig?.bodyScaleX?.value ?: 1f
            val rigSy = motionRig?.bodyScaleY?.value ?: 1f
            scaleX = ((1f - b * 0.016f + sq * 0.45f) * rigSx).coerceIn(-1.24f, 1.24f)
            scaleY = ((1f + b * 0.032f - sq * 0.52f) * rigSy).coerceIn(0.74f, 1.24f)
            translationX = (motionRig?.bodyOffsetX?.value ?: 0f) * this.density
            translationY = (-b * (diameter.toPx() * 0.028f) + sq * (diameter.toPx() * 0.06f)) + ((motionRig?.bodyOffsetY?.value ?: 0f) * this.density)
            rotationZ = (motionRig?.bodyRotationDeg?.value ?: 0f) + ((motionRig?.bodySkewX?.value ?: 0f) * 18f)
        }
    ) {
        // Optional aura layer behind both custom photo & vector avatars
        if (auraId.isNotBlank() && diameter >= 56.dp) {
            Canvas(Modifier.size(diameter)) {
                drawWardrobeAura(auraId, baseColor, phase, tapImp)
                customAuraItem?.let {
                    drawWardrobeItemLayers(it, size.minDimension / 100f, rigEyeX, rigEyeY, lagX, lagY, lagRot, phase, tapImp)
                }
            }
        }
        if (image != null && bot.avatarVersion.isNotBlank()) {
            Image(
                image,
                null,
                Modifier
                    .size(diameter)
                    .clip(RoundedCornerShape(radius))
                    .border(1.5.dp, baseColor.copy(alpha = 0.85f), RoundedCornerShape(radius)),
                contentScale = ContentScale.Crop
            )
            // Custom photo avatars also support headwear & accessories!
            if ((hatItem != null || accItem != null) && diameter >= 56.dp) {
                Canvas(Modifier.size(diameter)) {
                    val s = size.minDimension / 100f
                    accItem?.let { drawWardrobeItemLayers(it, s, rigEyeX, rigEyeY, lagX, lagY, lagRot, phase, tapImp) }
                    hatItem?.let { drawWardrobeItemLayers(it, s, rigEyeX, rigEyeY, lagX, lagY, lagRot, phase, tapImp) }
                }
            }
        } else if (useWhalechanStamp) {
            Image(
                painter = painterResource(id = R.drawable.whalechan_avatar),
                contentDescription = bot.name,
                modifier = Modifier
                    .size(diameter)
                    .clip(CircleShape)
                    .background(baseColor.copy(alpha = 0.18f), CircleShape)
                    .border(2.dp, baseColor, CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            val shapeKey = remember(bot.shape, bot.id) {
                if (bot.shape.isNotBlank() && bot.shape in BotAvatarView.shapePaths) {
                    bot.shape
                } else {
                    BotAvatarView.resolveShapeKey(bot.id, bot.shape)
                }
            }
            val fill = remember(shapeKey) { BotAvatarView.createPath(shapeKey) }
            val leftEyeY = (blinkAnim.value * (motionRig?.eyeLeftScaleY?.value ?: 1f)).coerceIn(0.08f, 1.18f)
            val rightEyeY = (blinkAnim.value * (motionRig?.eyeRightScaleY?.value ?: 1f)).coerceIn(0.08f, 1.18f)
            val eyeMood = motionRig?.eyeMood ?: EyeMood.NORMAL
            val blush = motionRig?.blushAlpha?.value ?: 0f
            val workMode = motionRig?.workTheaterMode ?: ""
            Canvas(Modifier.size(diameter)) {
                val s = size.minDimension / 100f
                if (size.minDimension >= 180f && auraId.isBlank()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(baseColor.copy(alpha = 0.24f), Color.Transparent),
                            center = Offset(size.width / 2f, size.height * 0.56f),
                            radius = size.minDimension * 0.62f
                        ),
                        radius = size.minDimension * 0.62f,
                        center = Offset(size.width / 2f, size.height * 0.56f)
                    )
                }
                drawWardrobeFinishOverlay(finishId, baseColor, fill, s, sheen)
                drawLivingBotEyesAndTheater(
                    scale = s,
                    eyeShiftX = rigEyeX,
                    eyeShiftY = rigEyeY,
                    leftScaleY = leftEyeY,
                    rightScaleY = rightEyeY,
                    mood = eyeMood,
                    blushAlpha = blush,
                    workTheater = workMode,
                    phase = phase
                )
                if (diameter >= 40.dp) {
                    accItem?.let { drawWardrobeItemLayers(it, s, rigEyeX, rigEyeY, lagX, lagY, lagRot, phase, tapImp) }
                    eyeItem?.let { drawWardrobeItemLayers(it, s, rigEyeX, rigEyeY, lagX, lagY, lagRot, phase, tapImp) }
                    hatItem?.let { drawWardrobeItemLayers(it, s, rigEyeX, rigEyeY, lagX, lagY, lagRot, phase, tapImp) }
                }
            }
        }
        if (showStatusDot && (state.online || isBusy)) {
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(if (isBusy) Color(0xFF0A84FF) else Color(0xFF30D158))
                    .border(2.dp, ringColor, CircleShape)
            )
        }
    }
}
