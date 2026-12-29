package com.example.ui.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AnnotationType
import com.example.data.PdfAnnotation
import com.example.data.ReaderRepository
import com.example.data.ReaderTool
import com.example.data.ReadingBook
import com.example.data.UiState
import com.example.pdf.PdfPageRendererSession
import com.example.pdf.PdfStorageManager
import com.example.ui.theme.AnnotationColorHexes
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReaderViewModel(
    private val repository: ReaderRepository,
    private val pdfManager: PdfStorageManager,
    private val currentUserId: String,
    initialBook: ReadingBook
) : ViewModel() {

    private var rendererSession: PdfPageRendererSession? = null
    private var lastRenderWidthPx: Int = 1080
    private var progressSaveJob: Job? = null

    private val _book = MutableStateFlow(initialBook)
    val book: StateFlow<ReadingBook> = _book.asStateFlow()

    private val _currentPage = MutableStateFlow(initialBook.currentPageInt)
    val currentPage: StateFlow<Int> = _currentPage.asStateFlow()

    private val _totalPages = MutableStateFlow(initialBook.totalPagesInt)
    val totalPages: StateFlow<Int> = _totalPages.asStateFlow()

    private val _bookmarkedPages = MutableStateFlow(initialBook.bookmarkedPageInts)
    val bookmarkedPages: StateFlow<List<Int>> = _bookmarkedPages.asStateFlow()

    private val _readingTimeSeconds = MutableStateFlow(initialBook.readingTimeSeconds)
    val readingTimeSeconds: StateFlow<Long> = _readingTimeSeconds.asStateFlow()

    private val _isLoadingPdf = MutableStateFlow(true)
    val isLoadingPdf: StateFlow<Boolean> = _isLoadingPdf.asStateFlow()

    private val _pdfError = MutableStateFlow<String?>(null)
    val pdfError: StateFlow<String?> = _pdfError.asStateFlow()

    private val _renderedPages = MutableStateFlow<Map<Int, Bitmap>>(emptyMap())
    val renderedPages: StateFlow<Map<Int, Bitmap>> = _renderedPages.asStateFlow()

    private val _activeTool = MutableStateFlow(ReaderTool.READ)
    val activeTool: StateFlow<ReaderTool> = _activeTool.asStateFlow()

    private val _activeColorHex = MutableStateFlow(AnnotationColorHexes.first())
    val activeColorHex: StateFlow<String> = _activeColorHex.asStateFlow()

    private val _strokeWidth = MutableStateFlow(5f)
    val strokeWidth: StateFlow<Float> = _strokeWidth.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    val annotationsState: StateFlow<UiState<List<PdfAnnotation>>> =
        repository.observeAnnotations(currentUserId, initialBook.id)
            .map<List<PdfAnnotation>, UiState<List<PdfAnnotation>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                Log.w(TAG, "Error observing annotations", firestoreError ?: error)
                emit(UiState.Error((firestoreError ?: error).message ?: "Failed to load annotations"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Loading
            )

    init {
        openPdfDocument(initialBook)
        startReadingTimer()
    }

    private fun startReadingTimer() {
        viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                if (!_isLoadingPdf.value && _pdfError.value == null) {
                    _readingTimeSeconds.value += 1L
                }
            }
        }
    }

    fun openPdfDocument(targetBook: ReadingBook = _book.value) {
        viewModelScope.launch {
            _isLoadingPdf.value = true
            _pdfError.value = null
            val session = withContext(Dispatchers.IO) {
                rendererSession?.close()
                rendererSession = null
                val pfd = pdfManager.openParcelFileDescriptor(
                    targetBook.localCacheName,
                    targetBook.fileUri
                ) ?: return@withContext null
                try {
                    PdfPageRendererSession(pfd)
                } catch (_: Exception) {
                    try {
                        pfd.close()
                    } catch (_: Exception) {
                    }
                    null
                }
            }
            if (session == null) {
                _pdfError.value = "PDF_UNAVAILABLE"
                _isLoadingPdf.value = false
                return@launch
            }
            rendererSession = session
            val actualCount = session.pageCount.coerceAtLeast(1)
            _totalPages.value = actualCount
            val clampedPage = _currentPage.value.coerceIn(0, actualCount - 1)
            _currentPage.value = clampedPage
            _isLoadingPdf.value = false
            preloadAdjacentPages(clampedPage, lastRenderWidthPx)
        }
    }

    fun relinkPdf(uri: Uri) {
        viewModelScope.launch {
            _isLoadingPdf.value = true
            val imported = pdfManager.importPdfFromUri(uri).getOrElse { err ->
                _toastMessage.value = err.localizedMessage ?: "Failed to open PDF"
                _isLoadingPdf.value = false
                return@launch
            }
            val current = _book.value
            val updated = current.copy(
                fileUri = imported.fileUri,
                localCacheName = imported.localCacheName,
                totalPages = imported.totalPages.toLong()
            )
            _book.value = updated
            repository.upsertBookFromImport(
                userId = currentUserId,
                bookId = current.id,
                title = current.title,
                author = current.author,
                fileName = imported.fileName,
                fileUri = imported.fileUri,
                localCacheName = imported.localCacheName,
                totalPages = imported.totalPages,
                coverTintIndex = current.coverTintIndex.toInt(),
                languageTag = current.languageTag
            )
            openPdfDocument(updated)
        }
    }

    fun updateRenderWidth(widthPx: Int) {
        val clamped = widthPx.coerceIn(720, 1600)
        if (kotlin.math.abs(clamped - lastRenderWidthPx) > 120) {
            lastRenderWidthPx = clamped
            preloadAdjacentPages(_currentPage.value, clamped)
        }
    }

    fun goToPage(targetPage: Int) {
        val maxPage = (_totalPages.value - 1).coerceAtLeast(0)
        val clamped = targetPage.coerceIn(0, maxPage)
        if (clamped == _currentPage.value) return
        _currentPage.value = clamped
        preloadAdjacentPages(clamped, lastRenderWidthPx)
        scheduleProgressSave()
    }

    fun nextPage() = goToPage(_currentPage.value + 1)

    fun previousPage() = goToPage(_currentPage.value - 1)

    private fun preloadAdjacentPages(centerPage: Int, widthPx: Int) {
        val session = rendererSession ?: return
        viewModelScope.launch {
            val pagesToKeep = listOf(centerPage, centerPage + 1, centerPage - 1)
                .filter { it in 0 until session.pageCount }
            val updatedMap = _renderedPages.value.toMutableMap()
            for (idx in pagesToKeep) {
                if (!updatedMap.containsKey(idx) || updatedMap[idx]?.isRecycled == true) {
                    val bmp = session.renderPage(idx, widthPx)
                    if (bmp != null) {
                        updatedMap[idx] = bmp
                        _renderedPages.value = updatedMap.toMap()
                    }
                }
            }
            // Keep memory tidy around active page window
            val keepSet = (centerPage - 2..centerPage + 2).toSet()
            val trimmed = updatedMap.filterKeys { it in keepSet }
            if (trimmed.size != updatedMap.size) {
                _renderedPages.value = trimmed
            }
        }
    }

    private fun scheduleProgressSave() {
        progressSaveJob?.cancel()
        progressSaveJob = viewModelScope.launch {
            delay(550L)
            persistProgressInternal()
        }
    }

    fun saveProgressNow() {
        progressSaveJob?.cancel()
        viewModelScope.launch {
            withContext(NonCancellable) {
                persistProgressInternal()
            }
        }
    }

    private suspend fun persistProgressInternal() {
        val currentBook = _book.value
        if (currentBook.id.isBlank()) return
        repository.saveReadingProgress(
            userId = currentUserId,
            bookId = currentBook.id,
            currentPage = _currentPage.value,
            totalPages = _totalPages.value,
            readingTimeSeconds = _readingTimeSeconds.value
        )
    }

    fun toggleBookmarkCurrentPage(addedMsg: String, removedMsg: String) {
        val page = _currentPage.value
        val current = _bookmarkedPages.value.toMutableList()
        val added = if (current.contains(page)) {
            current.remove(page)
            false
        } else {
            current.add(page)
            true
        }
        val sorted = current.distinct().sorted()
        _bookmarkedPages.value = sorted
        _toastMessage.value = if (added) addedMsg else removedMsg

        viewModelScope.launch {
            repository.toggleBookmark(currentUserId, _book.value.id, sorted)
                .onFailure { err ->
                    _toastMessage.value = err.localizedMessage ?: "Bookmark sync failed"
                }
        }
    }

    fun selectTool(tool: ReaderTool) {
        _activeTool.value = tool
    }

    fun selectColor(hex: String) {
        _activeColorHex.value = hex
    }

    fun setStrokeWidth(width: Float) {
        _strokeWidth.value = width.coerceIn(1.5f, 18f)
    }

    fun addNoteAnnotation(anchorX: Float, anchorY: Float, text: String, colorHex: String = _activeColorHex.value) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            repository.addAnnotation(
                userId = currentUserId,
                bookId = _book.value.id,
                pageIndex = _currentPage.value,
                type = AnnotationType.NOTE,
                colorHex = colorHex,
                text = cleaned,
                anchorX = anchorX,
                anchorY = anchorY
            ).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Could not save note"
            }
        }
    }

    fun addHighlightAnnotation(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        comment: String,
        colorHex: String = _activeColorHex.value
    ) {
        viewModelScope.launch {
            repository.addAnnotation(
                userId = currentUserId,
                bookId = _book.value.id,
                pageIndex = _currentPage.value,
                type = AnnotationType.HIGHLIGHT,
                colorHex = colorHex,
                text = comment.trim(),
                anchorX = left,
                anchorY = top,
                width = width.coerceAtLeast(0.03f),
                height = height.coerceAtLeast(0.018f)
            ).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Could not save highlight"
            }
        }
    }

    fun addInkAnnotation(normalizedCoords: List<Float>) {
        if (normalizedCoords.size < 4) return
        // Downsample smoothly to stay well within 400 coordinate limit (200 points)
        val downsampled = downsampleCoords(normalizedCoords, maxPairs = 160)
        val startX = downsampled.getOrElse(0) { 0.5f }
        val startY = downsampled.getOrElse(1) { 0.5f }
        viewModelScope.launch {
            repository.addAnnotation(
                userId = currentUserId,
                bookId = _book.value.id,
                pageIndex = _currentPage.value,
                type = AnnotationType.INK,
                colorHex = _activeColorHex.value,
                text = "",
                anchorX = startX,
                anchorY = startY,
                strokeWidth = _strokeWidth.value,
                strokeCoords = downsampled
            ).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Could not save ink stroke"
            }
        }
    }

    fun updateAnnotation(annotation: PdfAnnotation, newText: String, newColorHex: String) {
        viewModelScope.launch {
            repository.updateAnnotation(
                userId = currentUserId,
                bookId = _book.value.id,
                annotationId = annotation.id,
                text = newText,
                colorHex = newColorHex
            ).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Could not update annotation"
            }
        }
    }

    fun deleteAnnotation(annotation: PdfAnnotation) {
        viewModelScope.launch {
            repository.deleteAnnotation(
                userId = currentUserId,
                bookId = _book.value.id,
                annotationId = annotation.id
            ).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Could not delete annotation"
            }
        }
    }

    fun undoLastInkOnCurrentPage() {
        val currentList = (annotationsState.value as? UiState.Success)?.data ?: return
        val lastInk = currentList
            .filter { it.pageIndexInt == _currentPage.value && it.parsedType == AnnotationType.INK }
            .lastOrNull() ?: return
        deleteAnnotation(lastInk)
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    private fun downsampleCoords(coords: List<Float>, maxPairs: Int): List<Float> {
        val pairCount = coords.size / 2
        if (pairCount <= maxPairs) return coords
        val step = pairCount.toFloat() / maxPairs.toFloat()
        val result = ArrayList<Float>(maxPairs * 2)
        var cursor = 0f
        while (cursor < pairCount - 1 && result.size < (maxPairs - 1) * 2) {
            val idx = cursor.toInt() * 2
            result.add(coords[idx])
            result.add(coords[idx + 1])
            cursor += step
        }
        result.add(coords[(pairCount - 1) * 2])
        result.add(coords[(pairCount - 1) * 2 + 1])
        return result
    }

    override fun onCleared() {
        super.onCleared()
        rendererSession?.close()
        rendererSession = null
    }

    private companion object {
        const val TAG = "ReaderVM"
    }
}
