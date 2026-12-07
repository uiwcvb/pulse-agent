package dev.bubuki.proactive

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.abs
import kotlin.math.hypot

/**
 * [Module] CloudComputerScreenTab
 * [Responsibility]
 * 云电脑 v2 大屏按需接管画面 Tab：彻底移除旧版冗杂底部遥控器，画布占满可用空间并支持一键横屏全屏、
 * 双指缩放平移与单击/长按右键直触，所有高级操控折叠进右下角半透明悬浮胶囊。
 */

@Composable
internal fun CloudComputerScreenTab(model: NativePulseModel, modifier: Modifier = Modifier) {
    val s = model.ui
    val c = LocalPulsePalette.current
    val focus = LocalFocusManager.current
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var tapMode by remember { mutableStateOf("click") } // click | drag | double_click | right_click
    var dragStartNorm by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var dragCurrNorm by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var capsuleExpanded by remember { mutableStateOf(false) }
    var showInputBar by remember { mutableStateOf(false) }
    var inputMode by remember { mutableStateOf("text") } // text | url
    var inputDraft by remember { mutableStateOf("") }

    // Keep latest gesture state via rememberUpdatedState so pointerInput never restarts mid-touch
    val latestTapMode by rememberUpdatedState(tapMode)
    val latestZoom by rememberUpdatedState(zoomScale)
    val latestPanX by rememberUpdatedState(panX)
    val latestPanY by rememberUpdatedState(panY)
    val latestFrame by rememberUpdatedState(s.cloudDesktopFrame)

    // Reset zoom/pan cleanly when toggling fullscreen orientation so coordinates stay aligned
    LaunchedEffect(s.cloudDesktopFullscreen) {
        zoomScale = 1f
        panX = 0f
        panY = 0f
    }

    Box(modifier.fillMaxSize().background(Color(0xFF070A0F))) {
        val frame = s.cloudDesktopFrame
        if (frame != null) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val boxW = maxWidth
                val boxH = maxHeight
                val imgAspect = frame.width.toFloat() / frame.height.coerceAtLeast(1).toFloat()
                val boxAspect = if (boxH.value > 0f) boxW.value / boxH.value else imgAspect
                val fitW = if (boxAspect > imgAspect) boxH * imgAspect else boxW
                val fitH = if (boxAspect > imgAspect) boxH else boxW / imgAspect
                val offX = (boxW - fitW) / 2f
                val offY = (boxH - fitH) / 2f

                Image(
                    bitmap = frame,
                    contentDescription = "云端电脑实时画面",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer {
                            scaleX = zoomScale
                            scaleY = zoomScale
                            translationX = panX
                            translationY = panY
                        }
                        .pointerInput(Unit) {
                            fun mapToNorm(ox: Float, oy: Float): Pair<Float, Float>? {
                                val f = latestFrame ?: return null
                                if (size.width <= 0 || size.height <= 0) return null
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val z = latestZoom.coerceAtLeast(1f)
                                val unx = (ox - cx - latestPanX) / z + cx
                                val uny = (oy - cy - latestPanY) / z + cy
                                val fAspect = f.width.toFloat() / f.height.coerceAtLeast(1).toFloat()
                                val sAspect = size.width.toFloat() / size.height.toFloat()
                                val fw = if (sAspect > fAspect) size.height * fAspect else size.width.toFloat()
                                val fh = if (sAspect > fAspect) size.height.toFloat() else size.width / fAspect
                                val fx0 = (size.width - fw) / 2f
                                val fy0 = (size.height - fh) / 2f
                                val nx = (unx - fx0) / fw
                                val ny = (uny - fy0) / fh
                                if (nx < -0.02f || nx > 1.02f || ny < -0.02f || ny > 1.02f) return null
                                return nx.coerceIn(0f, 1f) to ny.coerceIn(0f, 1f)
                            }
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val downPos = down.position
                                val downTime = down.uptimeMillis
                                var moved = false
                                var multiTouch = false
                                var gestureMode = "" // "" | "drag" | "scroll"
                                var prevPos = downPos
                                var scrollAccumY = 0f
                                var prevCentroid = Offset.Zero
                                var prevSpan = 0f

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val active = event.changes.filter { it.pressed }
                                    if (active.isEmpty()) {
                                        val upTime = event.changes.firstOrNull()?.uptimeMillis ?: downTime
                                        val elapsed = (upTime - downTime).coerceAtLeast(0L)
                                        if (gestureMode == "drag" && !multiTouch) {
                                            val startN = mapToNorm(downPos.x, downPos.y)
                                            val endN = mapToNorm(prevPos.x, prevPos.y)
                                            dragStartNorm = null
                                            dragCurrNorm = null
                                            if (startN != null && endN != null) {
                                                focus.clearFocus()
                                                model.cloudDesktopDrag(
                                                    startN.first, startN.second,
                                                    endN.first, endN.second,
                                                    elapsed.coerceIn(220L, 2400L).toInt()
                                                )
                                            }
                                        } else {
                                            dragStartNorm = null
                                            dragCurrNorm = null
                                            if (!moved && !multiTouch) {
                                                focus.clearFocus()
                                                val kind = when {
                                                    elapsed >= 460L -> "right_click"
                                                    latestTapMode == "drag" -> "click"
                                                    else -> latestTapMode
                                                }
                                                mapToNorm(downPos.x, downPos.y)?.let { (nx, ny) ->
                                                    model.cloudDesktopClick(nx, ny, kind)
                                                }
                                            }
                                        }
                                        break
                                    }
                                    if (active.size >= 2) {
                                        multiTouch = true
                                        moved = true
                                        gestureMode = ""
                                        dragStartNorm = null
                                        dragCurrNorm = null
                                        val p0 = active[0].position
                                        val p1 = active[1].position
                                        val centroid = Offset((p0.x + p1.x) / 2f, (p0.y + p1.y) / 2f)
                                        val span = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat()
                                        if (prevSpan > 10f && span > 10f) {
                                            val zoomDelta = (span / prevSpan).coerceIn(0.85f, 1.25f)
                                            val newScale = (latestZoom * zoomDelta).coerceIn(1f, 3.5f)
                                            val maxPanX = (size.width * (newScale - 1f)) / 2f
                                            val maxPanY = (size.height * (newScale - 1f)) / 2f
                                            zoomScale = newScale
                                            panX = if (newScale <= 1.02f) 0f else (latestPanX + (centroid.x - prevCentroid.x)).coerceIn(-maxPanX, maxPanX)
                                            panY = if (newScale <= 1.02f) 0f else (latestPanY + (centroid.y - prevCentroid.y)).coerceIn(-maxPanY, maxPanY)
                                        }
                                        prevCentroid = centroid
                                        prevSpan = span
                                        active.forEach { if (it.positionChanged()) it.consume() }
                                    } else if (!multiTouch) {
                                        val cur = active[0]
                                        val curPos = cur.position
                                        val totalDx = curPos.x - downPos.x
                                        val totalDy = curPos.y - downPos.y
                                        val dist = hypot(totalDx.toDouble(), totalDy.toDouble()).toFloat()
                                        if (!moved && dist > touchSlop) {
                                            moved = true
                                            if (latestZoom <= 1.05f) {
                                                // Explicit drag mode OR horizontal slider gesture (BUG-2026-12-04-01)
                                                gestureMode = if (latestTapMode == "drag" || abs(totalDx) > abs(totalDy) * 1.35f) "drag" else "scroll"
                                                if (gestureMode == "drag") {
                                                    dragStartNorm = mapToNorm(downPos.x, downPos.y)
                                                    dragCurrNorm = mapToNorm(curPos.x, curPos.y)
                                                }
                                            }
                                        }
                                        if (moved) {
                                            val dx = curPos.x - prevPos.x
                                            val dy = curPos.y - prevPos.y
                                            if (latestZoom > 1.05f) {
                                                val maxPanX = (size.width * (latestZoom - 1f)) / 2f
                                                val maxPanY = (size.height * (latestZoom - 1f)) / 2f
                                                panX = (latestPanX + dx).coerceIn(-maxPanX, maxPanX)
                                                panY = (latestPanY + dy).coerceIn(-maxPanY, maxPanY)
                                            } else if (gestureMode == "drag") {
                                                dragCurrNorm = mapToNorm(curPos.x, curPos.y)
                                            } else {
                                                scrollAccumY += dy
                                                if (abs(scrollAccumY) >= 56f) {
                                                    val dir = if (scrollAccumY > 0f) "up" else "down"
                                                    scrollAccumY = 0f
                                                    mapToNorm(curPos.x, curPos.y)?.let { (nx, ny) ->
                                                        model.cloudDesktopScroll(nx, ny, dir, 3)
                                                    }
                                                }
                                            }
                                            if (cur.positionChanged()) cur.consume()
                                        }
                                        prevPos = curPos
                                    }
                                }
                            }
                        }
                )
                val dStart = dragStartNorm
                val dCurr = dragCurrNorm
                if (dStart != null && dCurr != null) {
                    Canvas(Modifier.fillMaxSize()) {
                        val fAspect = frame.width.toFloat() / frame.height.coerceAtLeast(1).toFloat()
                        val sAspect = size.width / size.height.coerceAtLeast(1f)
                        val fw = if (sAspect > fAspect) size.height * fAspect else size.width
                        val fh = if (sAspect > fAspect) size.height else size.width / fAspect
                        val fx0 = (size.width - fw) / 2f
                        val fy0 = (size.height - fh) / 2f
                        val p1 = Offset(fx0 + fw * dStart.first, fy0 + fh * dStart.second)
                        val p2 = Offset(fx0 + fw * dCurr.first, fy0 + fh * dCurr.second)
                        drawLine(color = Color(0xCC38BDF8), start = p1, end = p2, strokeWidth = 5f, cap = StrokeCap.Round)
                        drawCircle(color = Color.White, radius = 9f, center = p1)
                        drawCircle(color = Color(0xFF38BDF8), radius = 12f, center = p2)
                    }
                }
                s.cloudDesktopTapNorm?.let { (nx, ny) ->
                    Box(
                        Modifier.offset(x = offX + fitW * nx - 7.dp, y = offY + fitH * ny - 7.dp).size(14.dp)
                            .clip(CircleShape).background(c.accent.copy(alpha = 0.55f)).border(1.5.dp, Color.White, CircleShape)
                    )
                }
            }
        } else {
            Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    if (s.cloudDesktopLoading) "正在同步云电脑画面…" else "画面待机中",
                    color = Color(0xFFE2E8F0), fontSize = 14.sp, fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "打开浏览器",
                        Modifier.clip(RoundedCornerShape(10.dp)).background(c.accent)
                            .iosPressScale(0.95f) { model.cloudDesktopLaunchApp("browser", s.cloudDesktopUrl.ifBlank { "https://www.bing.com" }) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        color = c.userInk, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "刷新画面",
                        Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E293B))
                            .iosPressScale(0.95f) { model.startCloudDesktopStreamLoop(forceFull = true) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        color = Color.White, fontSize = 12.5.sp
                    )
                }
            }
        }

        // Top-left minimal floating pill only in fullscreen mode to exit or inspect takeover state
        if (s.cloudDesktopFullscreen) {
            Row(
                Modifier.align(Alignment.TopStart).padding(12.dp)
                    .clip(CircleShape).background(Color(0xB80B1018)).border(0.5.dp, Color(0x33FFFFFF), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (s.cloudDesktopUserControl) c.green else c.accent))
                Text(if (s.cloudDesktopUserControl) "接管中" else "AI控制", color = Color.White, fontSize = 11.5.sp)
                Text(
                    "退出全屏",
                    Modifier.clip(CircleShape).background(Color(0x28FFFFFF))
                        .iosPressScale(0.94f) { model.setCloudDesktopFullscreen(false) }.padding(horizontal = 8.dp, vertical = 3.dp),
                    color = Color.White, fontSize = 11.sp
                )
            }
        }

        // On-demand slim floating input bar (only visible when user taps keyboard/URL action)
        AnimatedVisibility(
            visible = showInputBar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 68.dp).imePadding(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xEB111621))
                    .border(0.6.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp)).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    if (inputMode == "url") "网址" else "文字",
                    Modifier.clip(RoundedCornerShape(9.dp)).background(Color(0x24FFFFFF))
                        .iosPressScale(0.94f) {
                            inputMode = if (inputMode == "url") "text" else "url"
                            if (inputMode == "url" && inputDraft.isBlank()) inputDraft = s.cloudDesktopUrl
                        }.padding(horizontal = 9.dp, vertical = 7.dp),
                    color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Medium
                )
                BasicTextField(
                    value = inputDraft,
                    onValueChange = { inputDraft = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 6.dp),
                    decorationBox = { inner ->
                        Box {
                            if (inputDraft.isEmpty()) Text(
                                if (inputMode == "url") "输入网址前往…" else "输入文本发送到当前窗口…",
                                color = Color(0xFF94A3B8), fontSize = 12.5.sp
                            )
                            inner()
                        }
                    }
                )
                Text(
                    if (inputMode == "url") "前往" else "发送",
                    Modifier.clip(RoundedCornerShape(10.dp)).background(c.accent)
                        .iosPressScale(0.94f) {
                            val txt = inputDraft.trim()
                            if (txt.isNotEmpty()) {
                                inputDraft = ""
                                focus.clearFocus()
                                if (inputMode == "url") model.cloudDesktopNavigate(txt) else model.cloudDesktopType(txt, submit = true)
                                showInputBar = false
                            }
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    color = c.userInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                )
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(Color(0x24FFFFFF))
                        .iosPressScale(0.92f) { showInputBar = false },
                    contentAlignment = Alignment.Center
                ) { PulseIcon("close", Color.White, Modifier.size(13.dp)) }
            }
        }

        // Bottom-right collapsible glassmorphic capsule (zero clutter when collapsed)
        Row(
            Modifier.align(Alignment.BottomEnd).padding(12.dp)
                .clip(CircleShape).background(Color(0xCC0D131F)).border(0.6.dp, Color(0x33FFFFFF), CircleShape)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (capsuleExpanded) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        if (s.cloudDesktopUserControl) "交还" else "接管",
                        Modifier.clip(CircleShape).background(if (s.cloudDesktopUserControl) c.green.copy(alpha = 0.25f) else c.accent)
                            .iosPressScale(0.94f) {
                                if (s.cloudDesktopUserControl) model.cloudDesktopHandback() else model.cloudDesktopTakeover()
                            }.padding(horizontal = 10.dp, vertical = 5.dp),
                        color = if (s.cloudDesktopUserControl) c.green else c.userInk, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        when (tapMode) {
                            "drag" -> "拖拽"
                            "double_click" -> "双击"
                            "right_click" -> "右键"
                            else -> "左键"
                        },
                        Modifier.clip(CircleShape).background(if (tapMode == "drag") c.accent else Color(0x24FFFFFF))
                            .iosPressScale(0.94f) {
                                tapMode = when (tapMode) {
                                    "click" -> "drag"
                                    "drag" -> "double_click"
                                    "double_click" -> "right_click"
                                    else -> "click"
                                }
                            }.padding(horizontal = 9.dp, vertical = 5.dp),
                        color = if (tapMode == "drag") c.userInk else Color.White, fontSize = 11.5.sp,
                        fontWeight = if (tapMode == "drag") FontWeight.SemiBold else FontWeight.Normal
                    )
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).background(Color(0x24FFFFFF))
                            .iosPressScale(0.92f) { showInputBar = !showInputBar },
                        contentAlignment = Alignment.Center
                    ) { PulseIcon("keyboard", Color.White, Modifier.size(14.dp)) }
                    Text(
                        "浏览器",
                        Modifier.clip(CircleShape).background(Color(0x24FFFFFF))
                            .iosPressScale(0.94f) { model.cloudDesktopLaunchApp("browser", s.cloudDesktopUrl.ifBlank { "https://www.bing.com" }) }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        color = Color.White, fontSize = 11.5.sp
                    )
                    if (zoomScale > 1.05f) {
                        Text(
                            "1x",
                            Modifier.clip(CircleShape).background(Color(0x24FFFFFF))
                                .iosPressScale(0.94f) { zoomScale = 1f; panX = 0f; panY = 0f }.padding(horizontal = 8.dp, vertical = 5.dp),
                            color = Color.White, fontSize = 11.5.sp
                        )
                    }
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).background(Color(0x24FFFFFF))
                            .iosPressScale(0.92f) { model.startCloudDesktopStreamLoop(forceFull = true) },
                        contentAlignment = Alignment.Center
                    ) { PulseIcon("refresh", Color.White, Modifier.size(14.dp)) }
                }
            }
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(Color(0x26FFFFFF))
                    .iosPressScale(0.92f) { model.setCloudDesktopFullscreen(!s.cloudDesktopFullscreen) },
                contentAlignment = Alignment.Center
            ) { PulseIcon("expand", Color.White, Modifier.size(14.dp)) }
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(if (capsuleExpanded) c.accent else Color(0x26FFFFFF))
                    .iosPressScale(0.92f) { capsuleExpanded = !capsuleExpanded },
                contentAlignment = Alignment.Center
            ) { PulseIcon(if (capsuleExpanded) "close" else "tools", if (capsuleExpanded) c.userInk else Color.White, Modifier.size(14.dp)) }
        }
    }
}
