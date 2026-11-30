package dev.bubuki.proactive

import android.graphics.Paint
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.core.graphics.PathParser
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * [Module] BotWardrobeRenderer
 * [Responsibility]
 * Open vector wardrobe models, 5-slot preset catalog, custom SVG Path parser & skeletal
 * motion-bound Canvas renderer (supports finish, hat, eyewear, accessory, aura + secondary spring lag).
 */

internal data class WardrobeLayerSpec(
    val path: String,
    val fill: String = "none",
    val stroke: String = "none",
    val strokeWidth: Float = 0f
)

internal data class WardrobeItemModel(
    val id: String,
    val name: String,
    val slot: String,
    val cost: Int = 0,
    val unlocked: Boolean = true,
    val isCustom: Boolean = false,
    val craftedAt: String = "",
    val dayMilestone: Int = 1,
    val anchor: String = "top_crown",
    val inertiaWeight: Float = 0.68f,
    val followGaze: Boolean = false,
    val idleMicroAnim: String = "none",
    val reactOnTap: String = "bounce_wiggle",
    val layers: List<WardrobeLayerSpec> = emptyList()
) {
    companion object {
        fun fromJson(j: JSONObject): WardrobeItemModel? {
            val id = j.optString("id", "").trim()
            if (id.isBlank()) return null
            val rawLayers = j.optJSONArray("layers") ?: JSONArray()
            val layers = (0 until rawLayers.length()).mapNotNull { idx ->
                val lo = rawLayers.optJSONObject(idx) ?: return@mapNotNull null
                val p = lo.optString("path", "").trim()
                if (p.isBlank()) return@mapNotNull null
                WardrobeLayerSpec(
                    path = p,
                    fill = lo.optString("fill", "none"),
                    stroke = lo.optString("stroke", "none"),
                    strokeWidth = lo.optDouble("strokeWidth", lo.optDouble("stroke_width", 0.0)).toFloat()
                )
            }
            return WardrobeItemModel(
                id = id,
                name = j.optString("name", id),
                slot = j.optString("slot", "hat"),
                cost = j.optInt("cost", 0),
                unlocked = j.optBoolean("unlocked", true),
                isCustom = j.optBoolean("is_custom", id.startsWith("custom_")),
                craftedAt = j.optString("crafted_at", ""),
                dayMilestone = j.optInt("day_milestone", 1),
                anchor = j.optString("anchor", "top_crown"),
                inertiaWeight = j.optDouble("inertia_weight", 0.68).toFloat().coerceIn(0.0f, 1.0f),
                followGaze = j.optBoolean("follow_gaze", false),
                idleMicroAnim = j.optString("idle_micro_anim", "none"),
                reactOnTap = j.optString("react_on_tap", "bounce_wiggle"),
                layers = layers
            )
        }

        fun parseList(arr: JSONArray?): List<WardrobeItemModel> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { fromJson(it) } }
        }
    }
}

internal data class WardrobeCurrencyInfo(
    val symbol: String = "✦",
    val balance: Int = 0,
    val companionDays: Int = 1,
    val customCraftCost: Int = 100,
    val customCount: Int = 0
)

internal object BotWardrobeCatalog {
    val presetItems: Map<String, WardrobeItemModel> = listOf(
        WardrobeItemModel("finish_matte", "经典哑光", "finish", 0, anchor = "orbit_aura", inertiaWeight = 0f),
        WardrobeItemModel("finish_glass", "液态果冻玻璃", "finish", 60, anchor = "orbit_aura", inertiaWeight = 0f, idleMicroAnim = "pulse"),
        WardrobeItemModel("finish_outline", "极简细线描边", "finish", 40, anchor = "orbit_aura", inertiaWeight = 0f),
        WardrobeItemModel("finish_aurora", "柔光双色渐变", "finish", 80, anchor = "orbit_aura", inertiaWeight = 0f, idleMicroAnim = "pulse"),
        WardrobeItemModel(
            "hat_fox_ears", "白狐耳发箍", "hat", 0, anchor = "top_crown", inertiaWeight = 0.72f, idleMicroAnim = "ear_twitch", reactOnTap = "twitch",
            layers = listOf(
                WardrobeLayerSpec("M22 26 L16 -4 L40 16 Z", "#F8FAFC", "#334155", 1.8f),
                WardrobeLayerSpec("M24 21 L20 3 L35 16 Z", "#FDA4AF"),
                WardrobeLayerSpec("M78 26 L84 -4 L60 16 Z", "#F8FAFC", "#334155", 1.8f),
                WardrobeLayerSpec("M76 21 L80 3 L65 16 Z", "#FDA4AF")
            )
        ),
        WardrobeItemModel(
            "hat_cat_ears", "猫耳发箍", "hat", 0, anchor = "top_crown", inertiaWeight = 0.65f, idleMicroAnim = "ear_twitch", reactOnTap = "twitch",
            layers = listOf(
                WardrobeLayerSpec("M24 24 L21 3 L41 16 Z", "#1E293B"),
                WardrobeLayerSpec("M26 20 L24 9 L36 16 Z", "#F9A8D4"),
                WardrobeLayerSpec("M76 24 L79 3 L59 16 Z", "#1E293B"),
                WardrobeLayerSpec("M74 20 L76 9 L64 16 Z", "#F9A8D4")
            )
        ),
        WardrobeItemModel(
            "hat_beret", "极简贝雷帽", "hat", 0, anchor = "top_crown", inertiaWeight = 0.68f, idleMicroAnim = "bob",
            layers = listOf(
                WardrobeLayerSpec("M18 20 C24 2 76 0 82 18 C72 24 28 24 18 20 Z", "#1F2937"),
                WardrobeLayerSpec("M48 4 L52 -3 L55 5 Z", "#1F2937")
            )
        ),
        WardrobeItemModel(
            "hat_crown", "精致小皇冠", "hat", 50, anchor = "top_crown", inertiaWeight = 0.78f, idleMicroAnim = "bob",
            layers = listOf(WardrobeLayerSpec("M32 18 L34 2 L44 11 L50 -2 L56 11 L66 2 L68 18 Z", "#FACC15", "#CA8A04", 1.4f))
        ),
        WardrobeItemModel(
            "hat_headphones", "头戴式耳机", "hat", 40, anchor = "top_crown", inertiaWeight = 0.50f, idleMicroAnim = "pulse",
            layers = listOf(
                WardrobeLayerSpec("M10 46 C10 10 90 10 90 46", "none", "#1E293B", 4.2f),
                WardrobeLayerSpec("M4 38 H14 V58 H4 Z", "#334155"),
                WardrobeLayerSpec("M86 38 H96 V58 H86 Z", "#334155")
            )
        ),
        WardrobeItemModel(
            "hat_sprout", "嫩叶小芽", "hat", 0, anchor = "top_crown", inertiaWeight = 0.85f, idleMicroAnim = "bob",
            layers = listOf(
                WardrobeLayerSpec("M50 14 L50 -2", "none", "#22C55E", 2.4f),
                WardrobeLayerSpec("M50 2 C40 -6 32 -2 38 6 C43 10 48 6 50 2 Z", "#4ADE80"),
                WardrobeLayerSpec("M50 0 C60 -8 68 -4 62 4 C57 8 52 4 50 0 Z", "#22C55E")
            )
        ),
        WardrobeItemModel(
            "hat_sleep_cap", "星夜睡帽", "hat", 0, anchor = "top_crown", inertiaWeight = 0.80f, idleMicroAnim = "bob",
            layers = listOf(
                WardrobeLayerSpec("M22 20 C34 -4 64 -2 82 14 L88 26 L68 18 C52 22 34 22 22 20 Z", "#6366F1"),
                WardrobeLayerSpec("M84 23 A5 5 0 1 0 94 23 A5 5 0 1 0 84 23 Z", "#F8FAFC")
            )
        ),
        WardrobeItemModel(
            "hat_bow", "蝴蝶结", "hat", 0, anchor = "top_crown", inertiaWeight = 0.72f, idleMicroAnim = "bob",
            layers = listOf(
                WardrobeLayerSpec("M50 12 L34 3 L36 19 Z", "#FB7185"),
                WardrobeLayerSpec("M50 12 L66 3 L64 19 Z", "#FB7185"),
                WardrobeLayerSpec("M46 9 H54 V16 H46 Z", "#E11D48")
            )
        ),
        WardrobeItemModel(
            "hat_halo", "极细光环", "hat", 80, anchor = "top_crown", inertiaWeight = 0.88f, idleMicroAnim = "bob", reactOnTap = "glow",
            layers = listOf(WardrobeLayerSpec("M26 2 A24 5 0 1 0 74 2 A24 5 0 1 0 26 2 Z", "none", "#FDE047", 2.6f))
        ),
        WardrobeItemModel(
            "eye_round", "复古圆框眼镜", "eyewear", 0, anchor = "eyes_bridge", inertiaWeight = 0.25f, followGaze = true, reactOnTap = "tilt",
            layers = listOf(
                WardrobeLayerSpec("M36 44 A9 9 0 1 0 54 44 A9 9 0 1 0 36 44 Z", "none", "#1E293B", 2.2f),
                WardrobeLayerSpec("M58 37 A9 9 0 1 0 76 37 A9 9 0 1 0 58 37 Z", "none", "#1E293B", 2.2f),
                WardrobeLayerSpec("M53 41 L59 39", "none", "#1E293B", 2.0f)
            )
        ),
        WardrobeItemModel(
            "eye_sunglasses", "酷黑墨镜", "eyewear", 30, anchor = "eyes_bridge", inertiaWeight = 0.28f, followGaze = true, reactOnTap = "tilt",
            layers = listOf(
                WardrobeLayerSpec("M34 39 L53 33 L55 46 L37 51 Z", "#0F172A"),
                WardrobeLayerSpec("M57 32 L76 26 L78 39 L60 44 Z", "#0F172A"),
                WardrobeLayerSpec("M52 36 L58 34", "none", "#0F172A", 2.4f)
            )
        ),
        WardrobeItemModel(
            "eye_monocle", "优雅单片镜", "eyewear", 50, anchor = "eyes_bridge", inertiaWeight = 0.32f, followGaze = true, reactOnTap = "tilt",
            layers = listOf(
                WardrobeLayerSpec("M57 37 A9.5 9.5 0 1 0 76 37 A9.5 9.5 0 1 0 57 37 Z", "none", "#EAB308", 2.1f),
                WardrobeLayerSpec("M75 42 C80 54 78 68 74 78", "none", "#EAB308", 1.2f)
            )
        ),
        WardrobeItemModel(
            "eye_bandaid", "元气创可贴", "eyewear", 0, anchor = "cheek_side", inertiaWeight = 0.22f, followGaze = true,
            layers = listOf(WardrobeLayerSpec("M24 58 L38 52 L41 59 L27 65 Z", "#FDE68A", "#D97706", 1.1f))
        ),
        WardrobeItemModel(
            "acc_coffee", "小咖啡杯", "accessory", 0, anchor = "side_hand", inertiaWeight = 0.60f, idleMicroAnim = "steam",
            layers = listOf(
                WardrobeLayerSpec("M78 66 H94 L92 84 H80 Z", "#F8FAFC", "#334155", 1.6f),
                WardrobeLayerSpec("M93 70 C99 70 99 79 93 79", "none", "#334155", 1.6f)
            )
        ),
        WardrobeItemModel(
            "acc_bowtie", "绅士领结", "accessory", 0, anchor = "cheek_side", inertiaWeight = 0.55f,
            layers = listOf(
                WardrobeLayerSpec("M50 86 L36 79 L36 93 Z", "#EF4444"),
                WardrobeLayerSpec("M50 86 L64 79 L64 93 Z", "#EF4444"),
                WardrobeLayerSpec("M47 83 H53 V89 H47 Z", "#B91C1C")
            )
        ),
        WardrobeItemModel(
            "acc_scarf", "暖冬围巾", "accessory", 0, anchor = "cheek_side", inertiaWeight = 0.65f, idleMicroAnim = "bob",
            layers = listOf(
                WardrobeLayerSpec("M20 76 C36 86 64 86 80 76 L78 86 C62 94 38 94 22 86 Z", "#F97316"),
                WardrobeLayerSpec("M62 84 L72 82 L75 98 L65 98 Z", "#EA580C")
            )
        ),
        WardrobeItemModel(
            "acc_laptop", "迷你代码屏", "accessory", 30, anchor = "side_hand", inertiaWeight = 0.45f, idleMicroAnim = "pulse", reactOnTap = "glow",
            layers = listOf(
                WardrobeLayerSpec("M72 64 H96 V80 H72 Z", "#0F172A", "#38BDF8", 1.4f),
                WardrobeLayerSpec("M68 81 H98 L96 85 H70 Z", "#64748B")
            )
        ),
        WardrobeItemModel(
            "acc_cloud", "随身小云朵", "accessory", 30, anchor = "side_hand", inertiaWeight = 0.85f, idleMicroAnim = "bob",
            layers = listOf(WardrobeLayerSpec("M76 26 C76 20 84 18 88 22 C93 20 98 25 96 30 H76 Z", "#E0F2FE", "#7DD3FC", 1.2f))
        ),
        WardrobeItemModel("aura_soft_glow", "极光柔晕", "aura", 60, anchor = "orbit_aura", inertiaWeight = 0.3f, idleMicroAnim = "pulse"),
        WardrobeItemModel("aura_star_orbit", "细星轨微粒", "aura", 80, anchor = "orbit_aura", inertiaWeight = 0.4f, idleMicroAnim = "spin"),
        WardrobeItemModel("aura_sun_ripple", "暖阳波纹", "aura", 60, anchor = "orbit_aura", inertiaWeight = 0.3f, idleMicroAnim = "pulse"),
        WardrobeItemModel("aura_rain", "极简小雨丝", "aura", 50, anchor = "orbit_aura", inertiaWeight = 0.4f, idleMicroAnim = "bob")
    ).associateBy { it.id }

    private val pathCache = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Path>()

    fun resolve(itemId: String, customItems: List<WardrobeItemModel>): WardrobeItemModel? {
        if (itemId.isBlank()) return null
        return presetItems[itemId] ?: customItems.firstOrNull { it.id == itemId }
    }

    fun parsedPath(pathData: String): android.graphics.Path? {
        if (pathData.isBlank()) return null
        return pathCache.getOrPut(pathData) {
            runCatching { PathParser.createPathFromPathData(pathData) }.getOrElse { android.graphics.Path() }
        }.takeIf { !it.isEmpty }
    }

    fun parseColorOrNull(hex: String): Int? {
        val clean = hex.trim()
        if (clean.isEmpty() || clean.equals("none", ignoreCase = true)) return null
        return runCatching { android.graphics.Color.parseColor(clean) }.getOrNull()
    }
}

internal fun DrawScope.drawWardrobeAura(
    auraId: String,
    baseColor: Color,
    phase: Float,
    highlightPulse: Float
) {
    if (auraId.isBlank()) return
    val r = size.minDimension * 0.5f
    val c = Offset(size.width / 2f, size.height / 2f)
    val pulse = 0.5f + 0.5f * sin(phase)
    when (auraId) {
        "aura_soft_glow" -> {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(baseColor.copy(alpha = 0.28f + 0.12f * pulse + highlightPulse * 0.14f), Color.Transparent),
                    center = c,
                    radius = r * (1.16f + 0.08f * pulse)
                ),
                radius = r * (1.16f + 0.08f * pulse),
                center = c
            )
        }
        "aura_star_orbit" -> {
            val orbitR = r * 0.96f
            drawCircle(
                color = baseColor.copy(alpha = 0.28f + highlightPulse * 0.2f),
                radius = orbitR,
                center = c,
                style = Stroke(width = (size.minDimension * 0.012f).coerceAtLeast(1.2f))
            )
            for (k in 0 until 4) {
                val ang = phase * 0.65f + (k * PI.toFloat() / 2f)
                val sx = c.x + cos(ang) * orbitR
                val sy = c.y + sin(ang) * orbitR
                drawCircle(
                    color = if (k % 2 == 0) Color(0xFFFDE047) else Color.White.copy(alpha = 0.9f),
                    radius = (size.minDimension * (0.022f + 0.008f * pulse)).coerceAtLeast(2.2f),
                    center = Offset(sx, sy)
                )
            }
        }
        "aura_sun_ripple" -> {
            for (ring in 0 until 2) {
                val prog = ((phase / (2f * PI.toFloat())) + ring * 0.5f) % 1f
                drawCircle(
                    color = Color(0xFFFBBF24).copy(alpha = (1f - prog) * 0.34f),
                    radius = r * (0.82f + prog * 0.36f),
                    center = c,
                    style = Stroke(width = (size.minDimension * 0.014f).coerceAtLeast(1.4f))
                )
            }
        }
        "aura_rain" -> {
            for (k in 0 until 5) {
                val frac = ((phase * 0.45f) + k * 0.23f) % 1f
                val rx = size.width * (0.18f + k * 0.16f)
                val ry = size.height * (0.08f + frac * 0.82f)
                drawLine(
                    color = Color(0xFF7DD3FC).copy(alpha = (1f - frac) * 0.45f),
                    start = Offset(rx, ry),
                    end = Offset(rx - size.minDimension * 0.02f, ry + size.minDimension * 0.07f),
                    strokeWidth = (size.minDimension * 0.012f).coerceAtLeast(1.2f),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

internal fun DrawScope.drawWardrobeFinishOverlay(
    finishId: String,
    baseColor: Color,
    bodyPath: android.graphics.Path,
    scale: Float,
    sheenProgress: Float
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    when (finishId) {
        "finish_outline" -> {
            paint.style = Paint.Style.FILL
            paint.color = android.graphics.Color.argb(38, (baseColor.red * 255).toInt(), (baseColor.green * 255).toInt(), (baseColor.blue * 255).toInt())
            drawIntoCanvas { c ->
                c.nativeCanvas.save(); c.nativeCanvas.scale(scale, scale)
                c.nativeCanvas.drawPath(bodyPath, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.8f
                paint.color = android.graphics.Color.argb(245, (baseColor.red * 255).toInt(), (baseColor.green * 255).toInt(), (baseColor.blue * 255).toInt())
                c.nativeCanvas.drawPath(bodyPath, paint)
                c.nativeCanvas.restore()
            }
        }
        "finish_glass" -> {
            paint.style = Paint.Style.FILL
            paint.color = android.graphics.Color.argb(232, (baseColor.red * 255).toInt(), (baseColor.green * 255).toInt(), (baseColor.blue * 255).toInt())
            drawIntoCanvas { c ->
                c.nativeCanvas.save(); c.nativeCanvas.scale(scale, scale)
                c.nativeCanvas.drawPath(bodyPath, paint)
                c.nativeCanvas.restore()
            }
            // Liquid glass specular highlight & dynamic sheen sweep
            rotate(-22f, Offset(size.width * 0.38f, size.height * 0.28f)) {
                drawOval(
                    color = Color.White.copy(alpha = 0.34f + sheenProgress * 0.18f),
                    topLeft = Offset(size.width * (0.20f + sheenProgress * 0.08f), size.height * 0.15f),
                    size = Size(size.width * 0.36f, size.height * 0.17f)
                )
            }
            drawCircle(
                color = Color.White.copy(alpha = 0.24f),
                radius = size.minDimension * 0.045f,
                center = Offset(size.width * 0.24f, size.height * 0.36f)
            )
        }
        "finish_aurora" -> {
            paint.style = Paint.Style.FILL
            paint.color = android.graphics.Color.argb(255, (baseColor.red * 255).toInt(), (baseColor.green * 255).toInt(), (baseColor.blue * 255).toInt())
            drawIntoCanvas { c ->
                c.nativeCanvas.save(); c.nativeCanvas.scale(scale, scale)
                c.nativeCanvas.drawPath(bodyPath, paint)
                c.nativeCanvas.restore()
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF38BDF8).copy(alpha = 0.42f), Color.Transparent),
                    center = Offset(size.width * 0.68f, size.height * 0.72f),
                    radius = size.minDimension * 0.48f
                ),
                radius = size.minDimension * 0.48f,
                center = Offset(size.width * 0.68f, size.height * 0.72f)
            )
        }
        else -> {
            paint.style = Paint.Style.FILL
            paint.color = android.graphics.Color.argb(
                (baseColor.alpha * 255).toInt(),
                (baseColor.red * 255).toInt(),
                (baseColor.green * 255).toInt(),
                (baseColor.blue * 255).toInt()
            )
            drawIntoCanvas { c ->
                c.nativeCanvas.save(); c.nativeCanvas.scale(scale, scale)
                c.nativeCanvas.drawPath(bodyPath, paint)
                c.nativeCanvas.restore()
            }
        }
    }
}

internal fun DrawScope.drawWardrobeItemLayers(
    item: WardrobeItemModel,
    scale: Float,
    gazeShiftX: Float,
    gazeShiftY: Float,
    lagX: Float,
    lagY: Float,
    lagRotDeg: Float,
    phase: Float,
    tapImpulse: Float
) {
    if (item.layers.isEmpty()) return
    val w = item.inertiaWeight.coerceIn(0f, 1f)
    var dx = lagX * w * scale
    var dy = lagY * w * scale
    var rot = lagRotDeg * w
    if (item.followGaze || item.anchor == "eyes_bridge") {
        dx += gazeShiftX * scale
        dy += gazeShiftY * scale
    }
    when (item.idleMicroAnim) {
        "ear_twitch" -> {
            val twitch = if (sin(phase * 1.3f) > 0.92f) sin(phase * 24f) * 4.5f else 0f
            rot += twitch + tapImpulse * 10f
        }
        "bob" -> {
            dy += sin(phase * 1.4f) * 1.6f * scale - tapImpulse * 4.5f * scale
        }
        "pulse" -> {
            rot += sin(phase * 2.2f) * 2.4f + tapImpulse * 5f
        }
        "spin" -> {
            rot += (phase * 18f) % 360f
        }
    }
    if (item.reactOnTap == "tilt") {
        rot += tapImpulse * 8f
    }

    val pivot = when (item.anchor) {
        "top_crown" -> Offset(50f * scale, 16f * scale)
        "eyes_bridge" -> Offset(56f * scale, 41f * scale)
        "side_hand" -> Offset(84f * scale, 74f * scale)
        else -> Offset(50f * scale, 50f * scale)
    }

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    withTransform({
        translate(dx, dy)
        rotate(rot, pivot)
    }) {
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.scale(scale, scale)
            item.layers.forEach { layer ->
                val p = BotWardrobeCatalog.parsedPath(layer.path) ?: return@forEach
                BotWardrobeCatalog.parseColorOrNull(layer.fill)?.let { fc ->
                    fillPaint.color = fc
                    native.drawPath(p, fillPaint)
                }
                BotWardrobeCatalog.parseColorOrNull(layer.stroke)?.let { sc ->
                    strokePaint.color = sc
                    strokePaint.strokeWidth = layer.strokeWidth.coerceAtLeast(1.0f)
                    native.drawPath(p, strokePaint)
                }
            }
            native.restore()
        }
        // Subtle animated steam wisps for coffee accessory (#52)
        if (item.idleMicroAnim == "steam") {
            val sProg = (phase * 0.4f) % 1f
            val alpha = (1f - sProg) * 0.55f
            for (idx in 0..1) {
                val sx = (83f + idx * 5f + sin(phase * 2f + idx) * 1.4f) * scale
                val sy = (62f - sProg * 12f - idx * 3f) * scale
                drawLine(
                    color = Color.White.copy(alpha = alpha),
                    start = Offset(sx, sy + 5f * scale),
                    end = Offset(sx + 1.5f * scale, sy),
                    strokeWidth = (1.6f * scale).coerceAtLeast(1.2f),
                    cap = StrokeCap.Round
                )
            }
        }
        // Minimalist headphone acoustic beat arc (#51)
        if (item.id == "hat_headphones") {
            val beat = 0.5f + 0.5f * sin(phase * 3.2f)
            drawRoundRect(
                color = Color(0xFF38BDF8).copy(alpha = 0.25f + beat * 0.4f),
                topLeft = Offset(1f * scale, (43f - beat * 3f) * scale),
                size = Size(2.2f * scale, (10f + beat * 6f) * scale),
                cornerRadius = CornerRadius(2f * scale, 2f * scale)
            )
            drawRoundRect(
                color = Color(0xFF38BDF8).copy(alpha = 0.25f + beat * 0.4f),
                topLeft = Offset(96.8f * scale, (43f - beat * 3f) * scale),
                size = Size(2.2f * scale, (10f + beat * 6f) * scale),
                cornerRadius = CornerRadius(2f * scale, 2f * scale)
            )
        }
    }
}
