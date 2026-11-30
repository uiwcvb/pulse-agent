package dev.bubuki.proactive.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bubuki.proactive.LocalReduceMotion
import dev.bubuki.proactive.PulseTheme
import dev.bubuki.proactive.iosPressScale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * [Module] MarkdownRichBlocks
 * [Responsibility] Native zero-WebView Jetpack Compose renderers for LaTeX math (inline & display
 *                  with real stacked fractions, integrals, Greek/math symbols, superscript/subscript),
 *                  collapsible `<details><summary>` cards, and native Mermaid flowchart diagrams.
 */

private val LATEX_SYMBOLS = mapOf(
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε",
    "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
    "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "pi" to "π", "rho" to "ρ",
    "sigma" to "σ", "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "ϕ", "chi" to "χ",
    "psi" to "ψ", "omega" to "ω",
    "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
    "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    "int" to "∫", "iint" to "∬", "iiint" to "∭", "oint" to "∮",
    "sum" to "∑", "prod" to "∏", "lim" to "lim", "sin" to "sin", "cos" to "cos", "tan" to "tan",
    "log" to "log", "ln" to "ln", "exp" to "exp", "max" to "max", "min" to "min",
    "infty" to "∞", "partial" to "∂", "nabla" to "∇", "pm" to "±", "mp" to "∓",
    "times" to "×", "div" to "÷", "cdot" to "·", "cdots" to "⋯", "ldots" to "…", "dots" to "…",
    "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥", "neq" to "≠", "ne" to "≠",
    "approx" to "≈", "equiv" to "≡", "sim" to "∼", "propto" to "∝",
    "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "leftrightarrow" to "↔",
    "Rightarrow" to "⇒", "Leftarrow" to "⇐", "Leftrightarrow" to "⇔", "iff" to "⟺", "mapsto" to "↦",
    "in" to "∈", "notin" to "∉", "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃", "supseteq" to "⊇",
    "cup" to "∪", "cap" to "∩", "emptyset" to "∅", "forall" to "∀", "exists" to "∃",
    "neg" to "¬", "land" to "∧", "lor" to "∨", "therefore" to "∴", "because" to "∵",
    "deg" to "°", "angle" to "∠", "perp" to "⊥", "parallel" to "∥", "star" to "⋆",
    "quad" to "  ", "qquad" to "    ", "," to " ", ";" to " ", ":" to " ", "!" to "",
    "left" to "", "right" to "", "big" to "", "Big" to "", "bigg" to "", "Bigg" to "",
    "{" to "{", "}" to "}", "%" to "%", "_" to "_", "&" to "&", "#" to "#"
)

internal fun readLatexGroup(src: String, startIdx: Int): Pair<String, Int> {
    var i = startIdx
    while (i < src.length && src[i] == ' ') i++
    if (i >= src.length) return "" to i
    if (src[i] == '{') {
        var depth = 0
        val start = i + 1
        while (i < src.length) {
            if (src[i] == '\\' && i + 1 < src.length) {
                i += 2; continue
            }
            if (src[i] == '{') depth++
            else if (src[i] == '}') {
                depth--
                if (depth == 0) return src.substring(start, i) to (i + 1)
            }
            i++
        }
        return src.substring(start) to src.length
    }
    if (src[i] == '\\') {
        var j = i + 1
        while (j < src.length && src[j].isLetter()) j++
        if (j == i + 1 && j < src.length) j++
        return src.substring(i, j) to j
    }
    return src[i].toString() to (i + 1)
}

internal fun renderLatexInline(latex: String, baseColor: Color? = null): AnnotatedString = buildAnnotatedString {
    val clean = latex.trim()
    val mathStyle = SpanStyle(
        fontFamily = FontFamily.Serif,
        fontStyle = FontStyle.Italic,
        color = baseColor ?: Color.Unspecified
    )
    val uprightStyle = SpanStyle(
        fontFamily = FontFamily.Serif,
        fontStyle = FontStyle.Normal,
        color = baseColor ?: Color.Unspecified
    )
    fun walk(s: String, upright: Boolean = false) {
        var i = 0
        while (i < s.length) {
            when (val ch = s[i]) {
                '\\' -> {
                    if (i + 1 >= s.length) { i++; continue }
                    val next = s[i + 1]
                    if (next == '\\') { append('\n'); i += 2; continue }
                    if (!next.isLetter()) {
                        val sym = LATEX_SYMBOLS[next.toString()] ?: next.toString()
                        withStyle(uprightStyle) { append(sym) }
                        i += 2; continue
                    }
                    var j = i + 1
                    while (j < s.length && s[j].isLetter()) j++
                    val cmd = s.substring(i + 1, j)
                    when (cmd) {
                        "frac", "dfrac", "tfrac" -> {
                            val (num, p1) = readLatexGroup(s, j)
                            val (den, p2) = readLatexGroup(s, p1)
                            val needNumParen = num.trim().any { it in "+- " }
                            val needDenParen = den.trim().any { it in "+- " }
                            if (needNumParen) withStyle(uprightStyle) { append("(") }
                            walk(num, upright)
                            if (needNumParen) withStyle(uprightStyle) { append(")") }
                            withStyle(uprightStyle) { append("⁄") }
                            if (needDenParen) withStyle(uprightStyle) { append("(") }
                            walk(den, upright)
                            if (needDenParen) withStyle(uprightStyle) { append(")") }
                            i = p2
                        }
                        "sqrt" -> {
                            var p = j
                            var rootIdx = ""
                            if (p < s.length && s[p] == '[') {
                                val endB = s.indexOf(']', p + 1)
                                if (endB > p) { rootIdx = s.substring(p + 1, endB); p = endB + 1 }
                            }
                            val (inner, p2) = readLatexGroup(s, p)
                            if (rootIdx.isNotEmpty()) {
                                withStyle(uprightStyle.copy(fontSize = 10.sp, baselineShift = BaselineShift.Superscript)) { append(rootIdx) }
                            }
                            withStyle(uprightStyle) { append("√(") }
                            walk(inner, upright)
                            withStyle(uprightStyle) { append(")") }
                            i = p2
                        }
                        "text", "textrm", "mathrm", "operatorname" -> {
                            val (inner, p2) = readLatexGroup(s, j)
                            withStyle(uprightStyle) { append(inner) }
                            i = p2
                        }
                        "mathbf", "boldsymbol", "bm" -> {
                            val (inner, p2) = readLatexGroup(s, j)
                            withStyle(uprightStyle.copy(fontWeight = FontWeight.Bold)) { walk(inner, true) }
                            i = p2
                        }
                        "mathbb" -> {
                            val (inner, p2) = readLatexGroup(s, j)
                            val bb = inner.map { c ->
                                when (c) { 'R' -> 'ℝ'; 'N' -> 'ℕ'; 'Z' -> 'ℤ'; 'Q' -> 'ℚ'; 'C' -> 'ℂ'; else -> c }
                            }.joinToString("")
                            withStyle(uprightStyle.copy(fontWeight = FontWeight.SemiBold)) { append(bb) }
                            i = p2
                        }
                        "hat", "bar", "vec", "tilde" -> {
                            val (inner, p2) = readLatexGroup(s, j)
                            val comb = when (cmd) { "hat" -> "\u0302"; "bar" -> "\u0304"; "vec" -> "\u20D7"; else -> "\u0303" }
                            walk(inner, upright)
                            withStyle(uprightStyle) { append(comb) }
                            i = p2
                        }
                        "begin", "end" -> {
                            val (_, p2) = readLatexGroup(s, j)
                            i = p2
                        }
                        else -> {
                            val mapped = LATEX_SYMBOLS[cmd]
                            if (mapped != null) {
                                val bigOp = cmd in setOf("int", "iint", "oint", "sum", "prod")
                                withStyle(if (bigOp) uprightStyle.copy(fontSize = 19.sp) else uprightStyle) { append(mapped) }
                            } else {
                                withStyle(uprightStyle) { append(cmd) }
                            }
                            i = j
                        }
                    }
                }
                '^' -> {
                    val (grp, p2) = readLatexGroup(s, i + 1)
                    withStyle(uprightStyle.copy(fontSize = 11.sp, baselineShift = BaselineShift.Superscript)) {
                        walk(grp, true)
                    }
                    i = p2
                }
                '_' -> {
                    val (grp, p2) = readLatexGroup(s, i + 1)
                    withStyle(uprightStyle.copy(fontSize = 11.sp, baselineShift = BaselineShift.Subscript)) {
                        walk(grp, true)
                    }
                    i = p2
                }
                '{', '}' -> i++
                else -> {
                    val useItalic = !upright && ch in 'a'..'z' || (!upright && ch in 'A'..'Z')
                    withStyle(if (useItalic) mathStyle else uprightStyle) { append(ch) }
                    i++
                }
            }
        }
    }
    walk(clean, false)
}

private sealed interface MathDisplayNode {
    data class TextSeg(val latex: String) : MathDisplayNode
    data class Frac(val num: String, val den: String) : MathDisplayNode
}

private fun splitTopLevelFractions(latex: String): List<MathDisplayNode> {
    val out = ArrayList<MathDisplayNode>()
    val buf = StringBuilder()
    var i = 0
    while (i < latex.length) {
        if (latex.startsWith("\\frac", i) || latex.startsWith("\\dfrac", i) || latex.startsWith("\\tfrac", i)) {
            val cmdLen = when {
                latex.startsWith("\\dfrac", i) || latex.startsWith("\\tfrac", i) -> 6
                else -> 5
            }
            if (i + cmdLen >= latex.length || !latex[i + cmdLen].isLetter()) {
                if (buf.isNotEmpty()) {
                    out.add(MathDisplayNode.TextSeg(buf.toString()))
                    buf.clear()
                }
                val (num, p1) = readLatexGroup(latex, i + cmdLen)
                val (den, p2) = readLatexGroup(latex, p1)
                out.add(MathDisplayNode.Frac(num, den))
                i = p2
                continue
            }
        }
        buf.append(latex[i])
        i++
    }
    if (buf.isNotEmpty()) out.add(MathDisplayNode.TextSeg(buf.toString()))
    return out
}

@Composable
internal fun MathDisplayBlock(latex: String, style: TextStyle) {
    val c = PulseTheme.colors
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var copied by remember(latex) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { kotlinx.coroutines.delay(1400L); copied = false }
    }
    val lines = remember(latex) {
        latex.trim().split(Regex("""\\\\|\n""")).map { it.trim() }.filter { it.isNotBlank() }
    }
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.fill.copy(alpha = if (c.isDark) 0.55f else 0.72f))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Box(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(end = 36.dp)
            ) {
                lines.forEach { ln ->
                    val segs = remember(ln) { splitTopLevelFractions(ln) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        segs.forEach { node ->
                            when (node) {
                                is MathDisplayNode.TextSeg -> {
                                    Text(
                                        text = renderLatexInline(node.latex, c.ink),
                                        style = style.copy(fontSize = 17.sp, lineHeight = 24.sp, color = c.ink)
                                    )
                                }
                                is MathDisplayNode.Frac -> {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.padding(horizontal = 4.dp)
                                    ) {
                                        Text(
                                            text = renderLatexInline(node.num, c.ink),
                                            style = style.copy(fontSize = 14.5.sp, lineHeight = 18.sp, color = c.ink)
                                        )
                                        Box(
                                            Modifier.padding(vertical = 2.dp)
                                                .width(maxOf(node.num.length, node.den.length, 2).coerceAtMost(14).dp * 9)
                                                .height(1.dp)
                                                .background(c.ink.copy(alpha = 0.78f))
                                        )
                                        Text(
                                            text = renderLatexInline(node.den, c.ink),
                                            style = style.copy(fontSize = 14.5.sp, lineHeight = 18.sp, color = c.ink)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Text(
            if (copied) "已复制" else "TeX",
            Modifier.align(Alignment.TopEnd)
                .clip(RoundedCornerShape(7.dp))
                .background(c.codeHeader.copy(alpha = 0.85f))
                .iosPressScale(0.93f) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("latex", latex.trim()))
                    copied = true
                }
                .padding(horizontal = 7.dp, vertical = 3.dp),
            color = if (copied) Color(0xFF10B981) else c.ink2,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
internal fun DetailsFoldBlock(
    summary: AnnotatedString,
    blocks: List<MdBlock>,
    style: TextStyle,
    depth: Int,
    renderBlocks: @Composable (List<MdBlock>, TextStyle, Modifier, Int) -> Unit
) {
    val c = PulseTheme.colors
    val haptics = LocalHapticFeedback.current
    val reduceMotion = LocalReduceMotion.current
    var expanded by remember(summary.text) { mutableStateOf(false) }
    val chevRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.84f, stiffness = 420f),
        label = "details_chev"
    )
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.fill.copy(alpha = if (c.isDark) 0.56f else 0.74f))
            .animateContentSize(animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.84f, stiffness = 360f))
    ) {
        Row(
            Modifier.fillMaxWidth()
                .defaultMinSize(minHeight = 42.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    expanded = !expanded
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "›",
                Modifier.graphicsLayer { rotationZ = chevRot },
                color = c.accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                summary,
                Modifier.weight(1f),
                style = style.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = if (reduceMotion) fadeIn(tween(100)) else expandVertically(spring(dampingRatio = 0.84f, stiffness = 360f)) + fadeIn(tween(150)),
            exit = if (reduceMotion) fadeOut(tween(80)) else shrinkVertically(spring(dampingRatio = 0.88f, stiffness = 400f)) + fadeOut(tween(100))
        ) {
            Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, bottom = 12.dp, top = 2.dp)) {
                renderBlocks(blocks, style.copy(fontSize = 14.sp, lineHeight = 20.sp), Modifier.fillMaxWidth(), depth + 1)
            }
        }
    }
}

private data class MermaidNode(val id: String, val label: String, val shape: String)
private data class MermaidEdge(val from: String, val to: String, val label: String)
private data class MermaidGraph(val horizontal: Boolean, val nodes: List<MermaidNode>, val edges: List<MermaidEdge>)

private val MM_EDGE_RE = Regex("""^(.+?)\s*(?:-->|==>|-.->|--)\s*(?:\|([^|]+)\|\s*)?(.+)$""")
private val MM_NODE_RE = Regex("""^([A-Za-z0-9_.-]+)(?:\(\((.+)\)\)|\[(.+)\]|\((.+)\)|\{(.+)\})?$""")

private fun parseMermaidNode(raw: String, map: LinkedHashMap<String, MermaidNode>): String {
    val t = raw.trim().trimEnd(';')
    val m = MM_NODE_RE.matchEntire(t)
    val id = m?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: t.take(20)
    val label = m?.let {
        it.groupValues[2].ifBlank { it.groupValues[3] }.ifBlank { it.groupValues[4] }.ifBlank { it.groupValues[5] }
    }.orEmpty().trim('"', '\'').ifBlank { id }
    val shape = when {
        m == null -> "rect"
        m.groupValues[2].isNotEmpty() -> "circle"
        m.groupValues[5].isNotEmpty() -> "diamond"
        m.groupValues[4].isNotEmpty() -> "round"
        else -> "rect"
    }
    val existing = map[id]
    if (existing == null || (existing.label == existing.id && label != id)) {
        map[id] = MermaidNode(id, label, shape)
    }
    return id
}

private fun parseMermaidFlowchart(code: String): MermaidGraph? {
    val lines = code.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("%%") }
    if (lines.isEmpty()) return null
    val header = lines.first().lowercase()
    val horizontal = header.contains(" lr") || header.contains(" rl")
    val nodes = LinkedHashMap<String, MermaidNode>()
    val edges = ArrayList<MermaidEdge>()
    for (ln in lines.drop(1)) {
        if (ln.startsWith("subgraph", true) || ln.equals("end", true) || ln.startsWith("style ", true) || ln.startsWith("classDef", true)) continue
        val em = MM_EDGE_RE.matchEntire(ln)
        if (em != null) {
            val fromId = parseMermaidNode(em.groupValues[1], nodes)
            val edgeLabel = em.groupValues[2].trim()
            val toId = parseMermaidNode(em.groupValues[3], nodes)
            edges.add(MermaidEdge(fromId, toId, edgeLabel))
        } else {
            val nm = MM_NODE_RE.matchEntire(ln.trimEnd(';'))
            if (nm != null && (nm.groupValues[2].isNotEmpty() || nm.groupValues[3].isNotEmpty() || nm.groupValues[4].isNotEmpty() || nm.groupValues[5].isNotEmpty())) {
                parseMermaidNode(ln, nodes)
            }
        }
    }
    if (nodes.isEmpty()) return null
    return MermaidGraph(horizontal, nodes.values.toList(), edges)
}

@Composable
internal fun MermaidDiagramBlock(code: String, style: TextStyle) {
    val c = PulseTheme.colors
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val graph = remember(code) { parseMermaidFlowchart(code) }
    var showSource by remember(code) { mutableStateOf(graph == null) }
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { kotlinx.coroutines.delay(1400L); copied = false }
    }

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.codeBg)
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(c.codeHeader)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "mermaid 流程图",
                color = c.ink2,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (graph != null) {
                Text(
                    if (showSource) "看图形" else "源码",
                    Modifier.clip(RoundedCornerShape(7.dp))
                        .iosPressScale(0.94f) { showSource = !showSource }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    color = c.accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Text(
                if (copied) "已复制 ✓" else "复制",
                Modifier.clip(RoundedCornerShape(7.dp))
                    .iosPressScale(0.94f) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("mermaid", code))
                        copied = true
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                color = if (copied) Color(0xFF10B981) else c.accent,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
        if (showSource || graph == null) {
            Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp)) {
                Text(code, style = style.copy(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp), softWrap = false)
            }
        } else {
            // Layered topological layout
            val layers = remember(graph) {
                val depthMap = LinkedHashMap<String, Int>()
                graph.nodes.forEach { depthMap[it.id] = 0 }
                repeat(graph.nodes.size) {
                    var changed = false
                    for (e in graph.edges) {
                        val dFrom = depthMap[e.from] ?: 0
                        val dTo = depthMap[e.to] ?: 0
                        if (dFrom + 1 > dTo && dFrom + 1 < graph.nodes.size) {
                            depthMap[e.to] = dFrom + 1
                            changed = true
                        }
                    }
                    if (!changed) return@repeat
                }
                val grouped = depthMap.entries.groupBy({ it.value }, { it.key }).toSortedMap()
                val nodeById = graph.nodes.associateBy { it.id }
                grouped.values.map { ids -> ids.mapNotNull { nodeById[it] } }
            }
            val nodeW = 132.dp
            val nodeH = 44.dp
            val gapX = if (graph.horizontal) 52.dp else 22.dp
            val gapY = if (graph.horizontal) 20.dp else 44.dp
            val pad = 16.dp
            val maxPerLayer = max(1, layers.maxOfOrNull { it.size } ?: 1)
            val totalW = if (graph.horizontal) pad * 2 + nodeW * layers.size + gapX * (layers.size - 1).coerceAtLeast(0)
            else pad * 2 + nodeW * maxPerLayer + gapX * (maxPerLayer - 1).coerceAtLeast(0)
            val totalH = if (graph.horizontal) pad * 2 + nodeH * maxPerLayer + gapY * (maxPerLayer - 1).coerceAtLeast(0)
            else pad * 2 + nodeH * layers.size + gapY * (layers.size - 1).coerceAtLeast(0)

            val density = LocalDensity.current
            val positions = remember(graph, layers, density) {
                val map = HashMap<String, Offset>()
                with(density) {
                    val nw = nodeW.toPx(); val nh = nodeH.toPx()
                    val gx = gapX.toPx(); val gy = gapY.toPx(); val p = pad.toPx()
                    val tw = totalW.toPx(); val th = totalH.toPx()
                    layers.forEachIndexed { li, layerNodes ->
                        if (graph.horizontal) {
                            val x = p + li * (nw + gx)
                            val colH = layerNodes.size * nh + (layerNodes.size - 1) * gy
                            val startY = (th - colH) / 2f
                            layerNodes.forEachIndexed { ni, n ->
                                map[n.id] = Offset(x, startY + ni * (nh + gy))
                            }
                        } else {
                            val y = p + li * (nh + gy)
                            val rowW = layerNodes.size * nw + (layerNodes.size - 1) * gx
                            val startX = (tw - rowW) / 2f
                            layerNodes.forEachIndexed { ni, n ->
                                map[n.id] = Offset(startX + ni * (nw + gx), y)
                            }
                        }
                    }
                }
                map
            }
            val lineCol = c.ink2.copy(alpha = 0.65f)
            val nodeFill = if (c.isDark) Color(0xFF23232A) else Color(0xFFFFFFFF)
            val nodeStroke = c.accent.copy(alpha = 0.45f)
            val diamondFill = if (c.isDark) Color(0xFF2B2538) else Color(0xFFF3EEFF)

            Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                Box(Modifier.size(totalW, totalH)) {
                    Canvas(Modifier.matchParentSize()) {
                        val nw = nodeW.toPx(); val nh = nodeH.toPx()
                        // Draw edges with smooth cubic Bezier + arrowheads
                        for (e in graph.edges) {
                            val from = positions[e.from] ?: continue
                            val to = positions[e.to] ?: continue
                            val start = if (graph.horizontal) Offset(from.x + nw, from.y + nh / 2f) else Offset(from.x + nw / 2f, from.y + nh)
                            val end = if (graph.horizontal) Offset(to.x, to.y + nh / 2f) else Offset(to.x + nw / 2f, to.y)
                            val path = Path().apply {
                                moveTo(start.x, start.y)
                                if (graph.horizontal) {
                                    val midX = (start.x + end.x) / 2f
                                    cubicTo(midX, start.y, midX, end.y, end.x, end.y)
                                } else {
                                    val midY = (start.y + end.y) / 2f
                                    cubicTo(start.x, midY, end.x, midY, end.x, end.y)
                                }
                            }
                            drawPath(path, color = lineCol, style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round))
                            val angle = atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
                            val arrowLen = 7.dp.toPx()
                            val p1 = Offset((end.x - arrowLen * cos(angle - 0.52)).toFloat(), (end.y - arrowLen * sin(angle - 0.52)).toFloat())
                            val p2 = Offset((end.x - arrowLen * cos(angle + 0.52)).toFloat(), (end.y - arrowLen * sin(angle + 0.52)).toFloat())
                            drawLine(lineCol, end, p1, strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                            drawLine(lineCol, end, p2, strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                        }
                        // Draw node shapes
                        for (n in graph.nodes) {
                            val pos = positions[n.id] ?: continue
                            val fill = if (n.shape == "diamond") diamondFill else nodeFill
                            val radius = when (n.shape) {
                                "circle" -> nh / 2f
                                "round" -> 16.dp.toPx()
                                "diamond" -> 10.dp.toPx()
                                else -> 10.dp.toPx()
                            }
                            drawRoundRect(fill, topLeft = pos, size = Size(nw, nh), cornerRadius = CornerRadius(radius, radius))
                            drawRoundRect(nodeStroke, topLeft = pos, size = Size(nw, nh), cornerRadius = CornerRadius(radius, radius), style = Stroke(width = 1.dp.toPx()))
                        }
                    }
                    // Node labels
                    with(density) {
                        for (n in graph.nodes) {
                            val pos = positions[n.id] ?: continue
                            Box(
                                Modifier.padding(start = pos.x.toDp(), top = pos.y.toDp())
                                    .size(nodeW, nodeH)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    n.label,
                                    color = c.ink,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                        // Edge condition badges
                        for (e in graph.edges) {
                            if (e.label.isBlank()) continue
                            val from = positions[e.from] ?: continue
                            val to = positions[e.to] ?: continue
                            val nw = nodeW.toPx(); val nh = nodeH.toPx()
                            val mx = if (graph.horizontal) (from.x + nw + to.x) / 2f else (from.x + to.x + nw) / 2f
                            val my = if (graph.horizontal) (from.y + to.y + nh) / 2f else (from.y + nh + to.y) / 2f
                            Text(
                                e.label,
                                Modifier.padding(start = (mx - 28.dp.toPx()).coerceAtLeast(0f).toDp(), top = (my - 9.dp.toPx()).coerceAtLeast(0f).toDp())
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(c.codeHeader)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                color = c.ink2,
                                fontSize = 9.5.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
