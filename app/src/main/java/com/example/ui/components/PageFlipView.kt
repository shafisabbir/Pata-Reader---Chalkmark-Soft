package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.StickyNote2
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.data.AnnotationType
import com.example.data.PageFlipStyle
import com.example.data.PdfAnnotation
import com.example.data.ReaderTool
import com.example.data.ReadingTheme
import com.example.ui.theme.parseHexColor
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun kindleColorFilterFor(theme: ReadingTheme): ColorFilter? {
    return when (theme) {
        ReadingTheme.PAPER -> null
        ReadingTheme.SEPIA -> ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    0.784f, 0f, 0f, 0f, 43f,
                    0f, 0.776f, 0f, 0f, 33f,
                    0f, 0f, 0.729f, 0f, 20f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        ReadingTheme.DARK -> ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    -0.8235f, 0f, 0f, 0f, 234f,
                    0f, -0.7804f, 0f, 0f, 227f,
                    0f, 0f, -0.7020f, 0f, 213f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        ReadingTheme.AMOLED -> ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    -0.8627f, 0f, 0f, 0f, 220f,
                    0f, -0.8392f, 0f, 0f, 214f,
                    0f, 0f, -0.7882f, 0f, 201f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }
}

@Composable
fun KindlePageFlipCanvas(
    currentPage: Int,
    totalPages: Int,
    renderedPages: Map<Int, Bitmap>,
    annotationsForPage: (Int) -> List<PdfAnnotation>,
    readingTheme: ReadingTheme,
    pageFlipStyle: PageFlipStyle,
    brightness: Float,
    activeTool: ReaderTool,
    activeColorHex: String,
    strokeWidth: Float,
    onRequestPage: (Int) -> Unit,
    onToggleControls: () -> Unit,
    onTapAddNote: (anchorX: Float, anchorY: Float) -> Unit,
    onHighlightDrawn: (left: Float, top: Float, width: Float, height: Float) -> Unit,
    onInkStrokeFinished: (normalizedCoords: List<Float>) -> Unit,
    onSelectAnnotation: (PdfAnnotation) -> Unit,
    onViewportMeasured: (widthPx: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    // Signed progress: 0f = resting, (0f..1f] = flipping forward to next page, [-1f..0f) = flipping back to previous page
    val flipProgress = remember { Animatable(0f) }
    var isAnimatingTurn by remember { mutableStateOf(false) }

    // Zoom & pan state (READ mode only)
    var zoomScale by remember(currentPage) { mutableFloatStateOf(1f) }
    var panOffset by remember(currentPage) { mutableStateOf(Offset.Zero) }

    // Live in-progress drawing states
    var highlightStart by remember { mutableStateOf<Offset?>(null) }
    var highlightCurrent by remember { mutableStateOf<Offset?>(null) }
    val activeInkPoints = remember { mutableStateListOf<Offset>() }

    fun animatePageTurn(direction: Int) {
        if (isAnimatingTurn) return
        val target = currentPage + direction
        if (target !in 0 until totalPages) return
        isAnimatingTurn = true
        scope.launch {
            val targetProgress = if (direction > 0) 1f else -1f
            val animSpec = when (pageFlipStyle) {
                PageFlipStyle.CURL_3D -> spring<Float>(
                    dampingRatio = 0.88f,
                    stiffness = 280f
                )
                PageFlipStyle.SLIDE -> tween<Float>(durationMillis = 260)
                PageFlipStyle.FADE -> tween<Float>(durationMillis = 220)
            }
            flipProgress.animateTo(targetProgress, animationSpec = animSpec)
            onRequestPage(target)
            flipProgress.snapTo(0f)
            isAnimatingTurn = false
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(readingTheme.pageBackground)
            .clipToBounds()
            .testTag("pdf_page_flip_canvas")
    ) {
        val viewportWidthPx = constraints.maxWidth.coerceAtLeast(1)
        val viewportHeightPx = constraints.maxHeight.coerceAtLeast(1)

        LaunchedEffect(viewportWidthPx) {
            onViewportMeasured((viewportWidthPx * 1.25f).roundToInt())
        }

        // Compute the actual fitted PDF page rect inside the viewport so annotations map 1:1 with page content
        val currentBitmap = renderedPages[currentPage]
        val pageRect = remember(currentBitmap, viewportWidthPx, viewportHeightPx) {
            computeFittedPageRect(
                bitmapWidth = currentBitmap?.width ?: 595,
                bitmapHeight = currentBitmap?.height ?: 842,
                containerW = viewportWidthPx.toFloat(),
                containerH = viewportHeightPx.toFloat()
            )
        }

        val gestureModifier = when (activeTool) {
            ReaderTool.READ -> {
                Modifier
                    .pointerInput(currentPage, totalPages, pageFlipStyle) {
                        detectTapGestures(
                            onDoubleTap = { tapPos ->
                                if (zoomScale > 1.05f) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2.15f
                                    val centerX = size.width / 2f
                                    val centerY = size.height / 2f
                                    panOffset = Offset(
                                        x = ((centerX - tapPos.x) * 1.15f).coerceIn(
                                            -size.width * 0.55f,
                                            size.width * 0.55f
                                        ),
                                        y = ((centerY - tapPos.y) * 1.15f).coerceIn(
                                            -size.height * 0.55f,
                                            size.height * 0.55f
                                        )
                                    )
                                }
                            },
                            onTap = { tapPos ->
                                if (zoomScale > 1.05f) {
                                    onToggleControls()
                                } else {
                                    val ratioX = tapPos.x / size.width.toFloat().coerceAtLeast(1f)
                                    when {
                                        ratioX < 0.22f && currentPage > 0 -> animatePageTurn(-1)
                                        ratioX > 0.78f && currentPage < totalPages - 1 -> animatePageTurn(+1)
                                        else -> onToggleControls()
                                    }
                                }
                            }
                        )
                    }
                    .pointerInput(currentPage, totalPages, pageFlipStyle) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var cumulativeDragX = 0f
                            var isMultiTouch = false
                            var dragStarted = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount == 0) break

                                if (pressedCount >= 2 || zoomScale > 1.05f) {
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    if (pressedCount >= 2) isMultiTouch = true
                                    if (isMultiTouch || zoomScale > 1.05f) {
                                        val newScale = (zoomScale * zoomChange).coerceIn(1f, 3.2f)
                                        zoomScale = newScale
                                        if (newScale <= 1.02f) {
                                            zoomScale = 1f
                                            panOffset = Offset.Zero
                                        } else {
                                            val maxPanX = size.width * (newScale - 1f) * 0.52f
                                            val maxPanY = size.height * (newScale - 1f) * 0.52f
                                            panOffset = Offset(
                                                x = (panOffset.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                                                y = (panOffset.y + panChange.y).coerceIn(-maxPanY, maxPanY)
                                            )
                                        }
                                        event.changes.forEach { it.consume() }
                                    }
                                } else if (!isAnimatingTurn) {
                                    val pan = event.calculatePan()
                                    if (abs(pan.x) > 1.5f || dragStarted) {
                                        dragStarted = true
                                        cumulativeDragX += pan.x
                                        // Drag left (negative X) = forward (+progress), drag right = backward (-progress)
                                        val rawProgress = (-cumulativeDragX / (size.width * 0.72f))
                                        val clamped = when {
                                            rawProgress > 0f && currentPage >= totalPages - 1 -> rawProgress.coerceIn(0f, 0.14f)
                                            rawProgress < 0f && currentPage <= 0 -> rawProgress.coerceIn(-0.14f, 0f)
                                            else -> rawProgress.coerceIn(-1f, 1f)
                                        }
                                        scope.launch { flipProgress.snapTo(clamped) }
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                            if (dragStarted && !isMultiTouch && zoomScale <= 1.05f) {
                                val currentVal = flipProgress.value
                                scope.launch {
                                    when {
                                        currentVal > 0.24f && currentPage < totalPages - 1 -> {
                                            isAnimatingTurn = true
                                            flipProgress.animateTo(
                                                1f,
                                                animationSpec = spring(dampingRatio = 0.88f, stiffness = 320f)
                                            )
                                            onRequestPage(currentPage + 1)
                                            flipProgress.snapTo(0f)
                                            isAnimatingTurn = false
                                        }
                                        currentVal < -0.24f && currentPage > 0 -> {
                                            isAnimatingTurn = true
                                            flipProgress.animateTo(
                                                -1f,
                                                animationSpec = spring(dampingRatio = 0.88f, stiffness = 320f)
                                            )
                                            onRequestPage(currentPage - 1)
                                            flipProgress.snapTo(0f)
                                            isAnimatingTurn = false
                                        }
                                        else -> {
                                            flipProgress.animateTo(
                                                0f,
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                                    stiffness = 420f
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
            }

            ReaderTool.NOTE -> {
                Modifier.pointerInput(currentPage, pageRect) {
                    detectTapGestures { tapOffset ->
                        val normX = ((tapOffset.x - pageRect.left) / pageRect.width).coerceIn(0.02f, 0.98f)
                        val normY = ((tapOffset.y - pageRect.top) / pageRect.height).coerceIn(0.02f, 0.98f)
                        onTapAddNote(normX, normY)
                    }
                }
            }

            ReaderTool.HIGHLIGHT -> {
                Modifier.pointerInput(currentPage, pageRect) {
                    detectDragGestures(
                        onDragStart = { start ->
                            highlightStart = start
                            highlightCurrent = start
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            highlightCurrent = change.position
                        },
                        onDragEnd = {
                            val s = highlightStart
                            val e = highlightCurrent
                            if (s != null && e != null) {
                                val leftPx = min(s.x, e.x)
                                val topPx = min(s.y, e.y)
                                val rightPx = max(s.x, e.x)
                                val bottomPx = max(s.y, e.y)
                                val normLeft = ((leftPx - pageRect.left) / pageRect.width).coerceIn(0f, 0.95f)
                                val normTop = ((topPx - pageRect.top) / pageRect.height).coerceIn(0f, 0.95f)
                                val normW = ((rightPx - leftPx) / pageRect.width).coerceIn(0.05f, 1f - normLeft)
                                val normH = ((bottomPx - topPx) / pageRect.height).coerceIn(0.022f, 1f - normTop)
                                onHighlightDrawn(normLeft, normTop, normW, normH)
                            }
                            highlightStart = null
                            highlightCurrent = null
                        },
                        onDragCancel = {
                            highlightStart = null
                            highlightCurrent = null
                        }
                    )
                }
            }

            ReaderTool.INK -> {
                Modifier.pointerInput(currentPage, pageRect, activeColorHex, strokeWidth) {
                    detectDragGestures(
                        onDragStart = { start ->
                            activeInkPoints.clear()
                            activeInkPoints.add(start)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val last = activeInkPoints.lastOrNull()
                            if (last == null || (change.position - last).getDistance() >= 4f) {
                                activeInkPoints.add(change.position)
                            }
                        },
                        onDragEnd = {
                            if (activeInkPoints.size >= 2) {
                                val normalized = ArrayList<Float>(activeInkPoints.size * 2)
                                for (pt in activeInkPoints) {
                                    normalized.add(((pt.x - pageRect.left) / pageRect.width).coerceIn(0f, 1f))
                                    normalized.add(((pt.y - pageRect.top) / pageRect.height).coerceIn(0f, 1f))
                                }
                                onInkStrokeFinished(normalized)
                            }
                            activeInkPoints.clear()
                        },
                        onDragCancel = {
                            activeInkPoints.clear()
                        }
                    )
                }
            }
        }

        val progress = flipProgress.value
        val colorFilter = remember(readingTheme) { kindleColorFilterFor(readingTheme) }
        val activeColor = remember(activeColorHex) { parseHexColor(activeColorHex) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
                .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                    translationX = panOffset.x
                    translationY = panOffset.y
                }
        ) {
            // Layer 1: Underlying revealed page when dragging/flipping
            val underPageIndex = when {
                progress > 0.001f && currentPage + 1 < totalPages -> currentPage + 1
                progress < -0.001f && currentPage - 1 >= 0 -> currentPage - 1
                else -> null
            }

            if (underPageIndex != null) {
                val revealFraction = abs(progress).coerceIn(0f, 1f)
                val underModifier = when (pageFlipStyle) {
                    PageFlipStyle.CURL_3D -> Modifier.graphicsLayer {
                        val subtleScale = 0.975f + 0.025f * revealFraction
                        scaleX = subtleScale
                        scaleY = subtleScale
                    }
                    PageFlipStyle.SLIDE -> Modifier.graphicsLayer {
                        translationX = if (progress > 0f) {
                            (1f - revealFraction) * viewportWidthPx * 0.25f
                        } else {
                            -(1f - revealFraction) * viewportWidthPx * 0.25f
                        }
                        alpha = 0.7f + 0.3f * revealFraction
                    }
                    PageFlipStyle.FADE -> Modifier.graphicsLayer {
                        alpha = revealFraction
                    }
                }

                Box(modifier = Modifier.fillMaxSize().then(underModifier)) {
                    PdfPageSheet(
                        bitmap = renderedPages[underPageIndex],
                        annotations = annotationsForPage(underPageIndex),
                        readingTheme = readingTheme,
                        colorFilter = colorFilter,
                        onSelectAnnotation = {},
                        interactiveNotes = false
                    )
                    // Dynamic cast shadow from the lifting upper leaf onto the revealed page
                    if (pageFlipStyle == PageFlipStyle.CURL_3D) {
                        val shadowAlpha = (0.48f * (1f - revealFraction)).coerceIn(0f, 0.5f)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.horizontalGradient(
                                        colors = listOf(
                                            Color.Black.copy(alpha = shadowAlpha),
                                            Color.Black.copy(alpha = shadowAlpha * 0.35f),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                    }
                }
            }

            // Layer 2: Active Top Page Leaf with 3D Curl / Slide / Fade Transform
            val topLeafModifier = when (pageFlipStyle) {
                PageFlipStyle.CURL_3D -> Modifier.graphicsLayer {
                    cameraDistance = 14f * density.density
                    if (progress >= 0f) {
                        // Forward flip: hinged at left spine, page curls smoothly over to the left
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        rotationY = -progress * 108f
                        translationX = -progress * viewportWidthPx * 0.12f
                        alpha = (1f - (progress - 0.72f).coerceAtLeast(0f) / 0.28f).coerceIn(0f, 1f)
                    } else {
                        // Backward flip: page lifts cleanly from left to right revealing previous page
                        val back = abs(progress)
                        transformOrigin = TransformOrigin(1f, 0.5f)
                        rotationY = back * 108f
                        translationX = back * viewportWidthPx * 0.12f
                        alpha = (1f - (back - 0.72f).coerceAtLeast(0f) / 0.28f).coerceIn(0f, 1f)
                    }
                }
                PageFlipStyle.SLIDE -> Modifier.graphicsLayer {
                    translationX = -progress * viewportWidthPx
                }
                PageFlipStyle.FADE -> Modifier.graphicsLayer {
                    alpha = (1f - abs(progress)).coerceIn(0f, 1f)
                }
            }

            Box(modifier = Modifier.fillMaxSize().then(topLeafModifier)) {
                PdfPageSheet(
                    bitmap = currentBitmap,
                    annotations = annotationsForPage(currentPage),
                    readingTheme = readingTheme,
                    colorFilter = colorFilter,
                    onSelectAnnotation = onSelectAnnotation,
                    interactiveNotes = (activeTool == ReaderTool.READ)
                )

                // Realistic paper crease specular light & edge shadow during 3D curl
                if (pageFlipStyle == PageFlipStyle.CURL_3D && abs(progress) > 0.01f) {
                    val curlStrength = abs(progress).coerceIn(0f, 1f)
                    val sheenColors = if (progress > 0f) {
                        listOf(
                            Color.Black.copy(alpha = 0.22f * curlStrength),
                            Color.Transparent,
                            Color.White.copy(alpha = 0.14f * curlStrength),
                            Color.Black.copy(alpha = 0.28f * curlStrength)
                        )
                    } else {
                        listOf(
                            Color.Black.copy(alpha = 0.28f * curlStrength),
                            Color.White.copy(alpha = 0.14f * curlStrength),
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.22f * curlStrength)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brush.horizontalGradient(sheenColors))
                    )
                }

                // Live in-progress highlight box or ink stroke preview
                if (highlightStart != null && highlightCurrent != null || activeInkPoints.isNotEmpty()) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val s = highlightStart
                        val e = highlightCurrent
                        if (s != null && e != null) {
                            val left = min(s.x, e.x)
                            val top = min(s.y, e.y)
                            val rectSize = Size(
                                width = max(abs(e.x - s.x), 18f),
                                height = max(abs(e.y - s.y), 14f)
                            )
                            drawRoundRect(
                                color = activeColor.copy(alpha = 0.38f),
                                topLeft = Offset(left, top),
                                size = rectSize,
                                cornerRadius = CornerRadius(8f, 8f)
                            )
                            drawRoundRect(
                                color = activeColor.copy(alpha = 0.85f),
                                topLeft = Offset(left, top),
                                size = rectSize,
                                cornerRadius = CornerRadius(8f, 8f),
                                style = Stroke(width = 2.5f)
                            )
                        }

                        if (activeInkPoints.size >= 2) {
                            val path = Path().apply {
                                moveTo(activeInkPoints.first().x, activeInkPoints.first().y)
                                for (i in 1 until activeInkPoints.size) {
                                    lineTo(activeInkPoints[i].x, activeInkPoints[i].y)
                                }
                            }
                            drawPath(
                                path = path,
                                color = activeColor.copy(alpha = 0.9f),
                                style = Stroke(
                                    width = strokeWidth * density.density * 0.65f,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                        }
                    }
                }
            }
        }

        // Reading Brightness Dimmer Overlay
        val dimAlpha = (1f - brightness.coerceIn(0.15f, 1f)) * 0.78f
        if (dimAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = dimAlpha))
            )
        }
    }
}

@Composable
private fun PdfPageSheet(
    bitmap: Bitmap?,
    annotations: List<PdfAnnotation>,
    readingTheme: ReadingTheme,
    colorFilter: ColorFilter?,
    onSelectAnnotation: (PdfAnnotation) -> Unit,
    interactiveNotes: Boolean
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(readingTheme.pageBackground),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap == null || bitmap.isRecycled) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp
            )
        } else {
            val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val rect = remember(bitmap.width, bitmap.height, containerW, containerH) {
                computeFittedPageRect(bitmap.width, bitmap.height, containerW, containerH)
            }
            val density = LocalDensity.current

            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "PDF page content",
                contentScale = ContentScale.Fit,
                colorFilter = colorFilter,
                modifier = Modifier.fillMaxSize()
            )

            // Saved Highlights & Freehand Ink Overlay
            val highlightsAndInk = remember(annotations) {
                annotations.filter { it.parsedType == AnnotationType.HIGHLIGHT || it.parsedType == AnnotationType.INK }
            }
            if (highlightsAndInk.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    for (ann in highlightsAndInk) {
                        val tint = parseHexColor(ann.colorHex)
                        when (ann.parsedType) {
                            AnnotationType.HIGHLIGHT -> {
                                val left = rect.left + ann.anchorX.toFloat() * rect.width
                                val top = rect.top + ann.anchorY.toFloat() * rect.height
                                val w = ann.width.toFloat().coerceAtLeast(0.03f) * rect.width
                                val h = ann.height.toFloat().coerceAtLeast(0.018f) * rect.height
                                drawRoundRect(
                                    color = tint.copy(alpha = if (readingTheme.isDark) 0.34f else 0.36f),
                                    topLeft = Offset(left, top),
                                    size = Size(w, h),
                                    cornerRadius = CornerRadius(6f, 6f)
                                )
                                drawRoundRect(
                                    color = tint.copy(alpha = 0.72f),
                                    topLeft = Offset(left, top),
                                    size = Size(w, h),
                                    cornerRadius = CornerRadius(6f, 6f),
                                    style = Stroke(width = 1.6f)
                                )
                            }
                            AnnotationType.INK -> {
                                val coords = ann.strokeCoords
                                if (coords.size >= 4) {
                                    val path = Path().apply {
                                        moveTo(
                                            rect.left + coords[0].toFloat() * rect.width,
                                            rect.top + coords[1].toFloat() * rect.height
                                        )
                                        var i = 2
                                        while (i + 1 < coords.size) {
                                            lineTo(
                                                rect.left + coords[i].toFloat() * rect.width,
                                                rect.top + coords[i + 1].toFloat() * rect.height
                                            )
                                            i += 2
                                        }
                                    }
                                    drawPath(
                                        path = path,
                                        color = tint.copy(alpha = 0.88f),
                                        style = Stroke(
                                            width = ann.strokeWidth.toFloat() * density.density * 0.65f,
                                            cap = StrokeCap.Round,
                                            join = StrokeJoin.Round
                                        )
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }

            // Interactive Sticky Note Pins & Highlight Comment Badges
            val pinAnnotations = remember(annotations) {
                annotations.filter {
                    it.parsedType == AnnotationType.NOTE ||
                        (it.parsedType == AnnotationType.HIGHLIGHT && it.text.isNotBlank())
                }
            }
            for (ann in pinAnnotations) {
                val pinTint = parseHexColor(ann.colorHex)
                val pinX = (rect.left + ann.anchorX.toFloat() * rect.width).roundToInt()
                val pinY = (rect.top + ann.anchorY.toFloat() * rect.height).roundToInt()
                val halfTouchPx = with(density) { 24.dp.roundToPx() }
                val clampedX = (pinX - halfTouchPx).coerceIn(0, (containerW.toInt() - halfTouchPx * 2).coerceAtLeast(0))
                val clampedY = (pinY - halfTouchPx).coerceIn(0, (containerH.toInt() - halfTouchPx * 2).coerceAtLeast(0))

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset { IntOffset(clampedX, clampedY) }
                        .minimumInteractiveComponentSize()
                ) {
                    Surface(
                        onClick = { if (interactiveNotes) onSelectAnnotation(ann) },
                        enabled = interactiveNotes,
                        shape = CircleShape,
                        color = pinTint,
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(50))
                            .testTag("annotation_pin_${ann.id}")
                    ) {
                        Box(
                            modifier = Modifier.padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.StickyNote2,
                                contentDescription = ann.text.ifBlank { "Margin note" },
                                tint = Color(0xFF1A1610),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun computeFittedPageRect(
    bitmapWidth: Int,
    bitmapHeight: Int,
    containerW: Float,
    containerH: Float
): Rect {
    val bmpRatio = bitmapWidth.toFloat() / bitmapHeight.toFloat().coerceAtLeast(1f)
    val viewRatio = containerW / containerH.coerceAtLeast(1f)
    return if (bmpRatio > viewRatio) {
        val fittedH = containerW / bmpRatio
        val top = (containerH - fittedH) / 2f
        Rect(0f, top, containerW, top + fittedH)
    } else {
        val fittedW = containerH * bmpRatio
        val left = (containerW - fittedW) / 2f
        Rect(left, 0f, left + fittedW, containerH)
    }
}
