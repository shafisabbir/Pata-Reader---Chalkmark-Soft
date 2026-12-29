package com.example.ui.screens

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChromeReaderMode
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.FormatColorFill
import androidx.compose.material.icons.rounded.StickyNote2
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auth.findActivity
import com.example.data.LocalReaderPrefs
import com.example.data.PageFlipStyle
import com.example.data.PdfAnnotation
import com.example.data.ReaderTool
import com.example.data.ReadingTheme
import com.example.data.UiState
import com.example.i18n.AppLanguage
import com.example.i18n.formatNumber
import com.example.i18n.stringsFor
import com.example.ui.components.KindlePageFlipCanvas
import com.example.ui.theme.AnnotationColorHexes
import com.example.ui.theme.parseHexColor
import com.example.ui.viewmodel.ReaderViewModel
import kotlin.math.roundToInt

private data class PendingNotePoint(val x: Float, val y: Float)
private data class PendingHighlightBox(val left: Float, val top: Float, val width: Float, val height: Float)

@Composable
fun ReaderScreen(
    viewModel: ReaderViewModel,
    prefs: LocalReaderPrefs,
    onSelectTheme: (ReadingTheme) -> Unit,
    onSelectFlipStyle: (PageFlipStyle) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit,
    onRelinkPdf: () -> Unit,
    onBack: () -> Unit
) {
    val book by viewModel.book.collectAsStateWithLifecycle()
    val currentPage by viewModel.currentPage.collectAsStateWithLifecycle()
    val totalPages by viewModel.totalPages.collectAsStateWithLifecycle()
    val bookmarkedPages by viewModel.bookmarkedPages.collectAsStateWithLifecycle()
    val isLoadingPdf by viewModel.isLoadingPdf.collectAsStateWithLifecycle()
    val pdfError by viewModel.pdfError.collectAsStateWithLifecycle()
    val renderedPages by viewModel.renderedPages.collectAsStateWithLifecycle()
    val annotationsState by viewModel.annotationsState.collectAsStateWithLifecycle()
    val activeTool by viewModel.activeTool.collectAsStateWithLifecycle()
    val activeColorHex by viewModel.activeColorHex.collectAsStateWithLifecycle()
    val strokeWidth by viewModel.strokeWidth.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    val strings = remember(prefs.language) { stringsFor(prefs.language) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showControls by remember { mutableStateOf(true) }
    var showDisplaySheet by remember { mutableStateOf(false) }
    var showAnnotationsSheet by remember { mutableStateOf(false) }

    var pendingNotePoint by remember { mutableStateOf<PendingNotePoint?>(null) }
    var pendingHighlightBox by remember { mutableStateOf<PendingHighlightBox?>(null) }
    var editingAnnotation by remember { mutableStateOf<PdfAnnotation?>(null) }

    val allAnnotations = remember(annotationsState) {
        (annotationsState as? UiState.Success)?.data ?: emptyList()
    }
    val annotationsByPage = remember(allAnnotations) {
        allAnnotations.groupBy { it.pageIndexInt }
    }
    val isCurrentBookmarked = bookmarkedPages.contains(currentPage)

    // Auto-save reading history immediately whenever leaving or pausing the app
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                viewModel.saveProgressNow()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.saveProgressNow()
        }
    }

    // Keep screen awake while reading if enabled
    DisposableEffect(prefs.keepScreenOn, context) {
        val window = context.findActivity()?.window
        if (prefs.keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Back press saves progress immediately before returning to Library
    BackHandler {
        if (activeTool != ReaderTool.READ) {
            viewModel.selectTool(ReaderTool.READ)
        } else {
            viewModel.saveProgressNow()
            onBack()
        }
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    val theme = prefs.readingTheme
    val progressPct = if (totalPages <= 1) 100 else (((currentPage + 1).toFloat() / totalPages) * 100f).roundToInt()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.pageBackground)
    ) {
        // Main PDF Page Flip & Annotation Canvas
        when {
            isLoadingPdf -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }

            pdfError != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = strings.pdfLoadError,
                        style = MaterialTheme.typography.titleMedium,
                        color = theme.contentTint
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onRelinkPdf) {
                        Text(strings.relinkPdf)
                    }
                }
            }

            else -> {
                KindlePageFlipCanvas(
                    currentPage = currentPage,
                    totalPages = totalPages,
                    renderedPages = renderedPages,
                    annotationsForPage = { pageIdx -> annotationsByPage[pageIdx].orEmpty() },
                    readingTheme = theme,
                    pageFlipStyle = prefs.pageFlipStyle,
                    brightness = prefs.brightness,
                    activeTool = activeTool,
                    activeColorHex = activeColorHex,
                    strokeWidth = strokeWidth,
                    onRequestPage = viewModel::goToPage,
                    onToggleControls = { showControls = !showControls },
                    onTapAddNote = { nx, ny -> pendingNotePoint = PendingNotePoint(nx, ny) },
                    onHighlightDrawn = { l, t, w, h -> pendingHighlightBox = PendingHighlightBox(l, t, w, h) },
                    onInkStrokeFinished = { coords -> viewModel.addInkAnnotation(coords) },
                    onSelectAnnotation = { ann -> editingAnnotation = ann },
                    onViewportMeasured = viewModel::updateRenderWidth,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Subtle Kindle Footer Bar when HUD is hidden (Page number & % read)
        if (!showControls && !isLoadingPdf && pdfError == null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${strings.pageLabel} ${formatNumber(currentPage + 1, prefs.language)} ${strings.ofLabel} ${formatNumber(totalPages, prefs.language)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = theme.contentTint.copy(alpha = 0.62f)
                )
                Text(
                    text = "${formatNumber(progressPct, prefs.language)}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = theme.contentTint.copy(alpha = 0.62f)
                )
            }
        }

        // Active Annotation Tool Banner Hint
        AnimatedVisibility(
            visible = activeTool != ReaderTool.READ,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = if (showControls) 68.dp else 12.dp)
        ) {
            val hintText = when (activeTool) {
                ReaderTool.HIGHLIGHT -> strings.highlightDragHint
                ReaderTool.NOTE -> strings.noteTapHint
                ReaderTool.INK -> strings.drawInkHint
                ReaderTool.READ -> ""
            }
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(50),
                shadowElevation = 4.dp
            ) {
                Text(
                    text = hintText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }

        // Top Floating Kindle HUD Bar
        AnimatedVisibility(
            visible = showControls || activeTool != ReaderTool.READ,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Surface(
                color = theme.chromeBackground.copy(alpha = 0.95f),
                shadowElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            viewModel.saveProgressNow()
                            onBack()
                        },
                        modifier = Modifier.testTag("reader_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = strings.backToLibrary,
                            tint = theme.contentTint
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = theme.contentTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${strings.pageLabel} ${formatNumber(currentPage + 1, prefs.language)} ${strings.ofLabel} ${formatNumber(totalPages, prefs.language)} • ${formatNumber(progressPct, prefs.language)}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = theme.contentTint.copy(alpha = 0.7f)
                        )
                    }

                    IconButton(
                        onClick = {
                            viewModel.toggleBookmarkCurrentPage(
                                addedMsg = strings.bookmarkAdded,
                                removedMsg = strings.bookmarkRemoved
                            )
                        },
                        modifier = Modifier.testTag("reader_bookmark_button")
                    ) {
                        Icon(
                            imageVector = if (isCurrentBookmarked) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = stringResource(id = R.string.cd_bookmark_page),
                            tint = if (isCurrentBookmarked) MaterialTheme.colorScheme.primary else theme.contentTint
                        )
                    }

                    IconButton(
                        onClick = { showAnnotationsSheet = true },
                        modifier = Modifier.testTag("reader_annotations_drawer_button")
                    ) {
                        BadgedBox(
                            badge = {
                                val count = allAnnotations.size + bookmarkedPages.size
                                if (count > 0) {
                                    Badge { Text(formatNumber(count, prefs.language)) }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Notes,
                                contentDescription = stringResource(id = R.string.cd_annotations_drawer),
                                tint = theme.contentTint
                            )
                        }
                    }

                    IconButton(
                        onClick = { showDisplaySheet = true },
                        modifier = Modifier.testTag("reader_display_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = stringResource(id = R.string.cd_display_settings),
                            tint = theme.contentTint
                        )
                    }
                }
            }
        }

        // Bottom Floating Kindle Scrubber & Annotation Toolbar
        AnimatedVisibility(
            visible = showControls || activeTool != ReaderTool.READ,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                color = theme.chromeBackground.copy(alpha = 0.96f),
                shadowElevation = 8.dp,
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Color swatches & Undo when drawing/highlighting/noting
                    if (activeTool != ReaderTool.READ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AnnotationColorHexes.forEach { hex ->
                                    val c = parseHexColor(hex)
                                    val selected = activeColorHex.equals(hex, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(c)
                                            .border(
                                                width = if (selected) 2.5.dp else 1.dp,
                                                color = if (selected) theme.contentTint else Color.Transparent,
                                                shape = CircleShape
                                            )
                                            .clickable { viewModel.selectColor(hex) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = Color(0xFF1A1610),
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            if (activeTool == ReaderTool.INK) {
                                IconButton(
                                    onClick = { viewModel.undoLastInkOnCurrentPage() },
                                    modifier = Modifier.testTag("undo_ink_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                                        contentDescription = strings.toolUndo,
                                        tint = theme.contentTint
                                    )
                                }
                            }
                        }

                        if (activeTool == ReaderTool.INK) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = strings.strokeThickness,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = theme.contentTint.copy(alpha = 0.75f)
                                )
                                Spacer(Modifier.width(10.dp))
                                Slider(
                                    value = strokeWidth,
                                    onValueChange = viewModel::setStrokeWidth,
                                    valueRange = 2f..14f,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    } else if (totalPages > 1) {
                        // Kindle Page Scrubber with Prev/Next Controls
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { viewModel.previousPage() },
                                enabled = currentPage > 0,
                                modifier = Modifier.testTag("reader_prev_page")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                    contentDescription = stringResource(id = R.string.cd_prev_page),
                                    tint = if (currentPage > 0) theme.contentTint else theme.contentTint.copy(alpha = 0.3f)
                                )
                            }

                            Slider(
                                value = currentPage.toFloat(),
                                onValueChange = { viewModel.goToPage(it.roundToInt()) },
                                valueRange = 0f..(totalPages - 1).toFloat(),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("reader_page_slider")
                            )

                            IconButton(
                                onClick = { viewModel.nextPage() },
                                enabled = currentPage < totalPages - 1,
                                modifier = Modifier.testTag("reader_next_page")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = stringResource(id = R.string.cd_next_page),
                                    tint = if (currentPage < totalPages - 1) theme.contentTint else theme.contentTint.copy(alpha = 0.3f)
                                )
                            }
                        }
                    }

                    // Annotation Mode Toolbar (Read / Highlight / Note / Ink)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        ReaderToolButton(
                            icon = Icons.Rounded.ChromeReaderMode,
                            label = strings.toolRead,
                            selected = activeTool == ReaderTool.READ,
                            contentTint = theme.contentTint,
                            testTag = "tool_read",
                            onClick = { viewModel.selectTool(ReaderTool.READ) }
                        )
                        ReaderToolButton(
                            icon = Icons.Rounded.FormatColorFill,
                            label = strings.toolHighlight,
                            selected = activeTool == ReaderTool.HIGHLIGHT,
                            contentTint = theme.contentTint,
                            testTag = "tool_highlight",
                            onClick = {
                                viewModel.selectTool(
                                    if (activeTool == ReaderTool.HIGHLIGHT) ReaderTool.READ else ReaderTool.HIGHLIGHT
                                )
                            }
                        )
                        ReaderToolButton(
                            icon = Icons.Rounded.StickyNote2,
                            label = strings.toolNote,
                            selected = activeTool == ReaderTool.NOTE,
                            contentTint = theme.contentTint,
                            testTag = "tool_note",
                            onClick = {
                                viewModel.selectTool(
                                    if (activeTool == ReaderTool.NOTE) ReaderTool.READ else ReaderTool.NOTE
                                )
                            }
                        )
                        ReaderToolButton(
                            icon = Icons.Rounded.Draw,
                            label = strings.toolDraw,
                            selected = activeTool == ReaderTool.INK,
                            contentTint = theme.contentTint,
                            testTag = "tool_ink",
                            onClick = {
                                viewModel.selectTool(
                                    if (activeTool == ReaderTool.INK) ReaderTool.READ else ReaderTool.INK
                                )
                            }
                        )
                    }
                }
            }
        }

        // Floating Snackbar Host
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 110.dp)
        )
    }

    if (showDisplaySheet) {
        DisplaySettingsSheet(
            readingTheme = prefs.readingTheme,
            pageFlipStyle = prefs.pageFlipStyle,
            brightness = prefs.brightness,
            keepScreenOn = prefs.keepScreenOn,
            language = prefs.language,
            strings = strings,
            onSelectTheme = onSelectTheme,
            onSelectFlipStyle = onSelectFlipStyle,
            onBrightnessChange = onBrightnessChange,
            onKeepScreenOnChange = onKeepScreenOnChange,
            onSelectLanguage = onSelectLanguage,
            onDismiss = { showDisplaySheet = false }
        )
    }

    if (showAnnotationsSheet) {
        AnnotationsDrawerSheet(
            annotations = allAnnotations,
            bookmarkedPages = bookmarkedPages,
            language = prefs.language,
            strings = strings,
            onJumpToPage = { page -> viewModel.goToPage(page) },
            onEditAnnotation = { ann ->
                showAnnotationsSheet = false
                editingAnnotation = ann
            },
            onDeleteAnnotation = { ann -> viewModel.deleteAnnotation(ann) },
            onRemoveBookmark = { pageIdx ->
                if (pageIdx == currentPage) {
                    viewModel.toggleBookmarkCurrentPage(strings.bookmarkAdded, strings.bookmarkRemoved)
                } else {
                    val prev = currentPage
                    viewModel.goToPage(pageIdx)
                    viewModel.toggleBookmarkCurrentPage(strings.bookmarkAdded, strings.bookmarkRemoved)
                    viewModel.goToPage(prev)
                }
            },
            onDismiss = { showAnnotationsSheet = false }
        )
    }

    pendingNotePoint?.let { pt ->
        AnnotationEditorDialog(
            title = strings.addNoteTitle,
            initialText = "",
            initialColorHex = activeColorHex,
            placeholder = strings.notePlaceholder,
            strings = strings,
            allowEmptyText = false,
            onSave = { text, color ->
                viewModel.addNoteAnnotation(pt.x, pt.y, text, color)
                pendingNotePoint = null
                viewModel.selectTool(ReaderTool.READ)
            },
            onDismiss = { pendingNotePoint = null }
        )
    }

    pendingHighlightBox?.let { box ->
        AnnotationEditorDialog(
            title = strings.toolHighlight,
            initialText = "",
            initialColorHex = activeColorHex,
            placeholder = strings.highlightCommentHint,
            strings = strings,
            allowEmptyText = true,
            onSave = { comment, color ->
                viewModel.addHighlightAnnotation(box.left, box.top, box.width, box.height, comment, color)
                pendingHighlightBox = null
            },
            onDismiss = { pendingHighlightBox = null }
        )
    }

    editingAnnotation?.let { ann ->
        AnnotationEditorDialog(
            title = strings.editNoteTitle,
            initialText = ann.text,
            initialColorHex = ann.colorHex,
            placeholder = strings.notePlaceholder,
            strings = strings,
            allowEmptyText = true,
            showDelete = true,
            onSave = { updatedText, updatedColor ->
                viewModel.updateAnnotation(ann, updatedText, updatedColor)
                editingAnnotation = null
            },
            onDelete = {
                viewModel.deleteAnnotation(ann)
                editingAnnotation = null
            },
            onDismiss = { editingAnnotation = null }
        )
    }
}

@Composable
private fun ReaderToolButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    contentTint: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = Modifier.testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else contentTint,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else contentTint
            )
        }
    }
}
