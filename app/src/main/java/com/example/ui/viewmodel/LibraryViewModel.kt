package com.example.ui.viewmodel

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.LocalPreferencesStore
import com.example.data.LocalReaderPrefs
import com.example.data.PageFlipStyle
import com.example.data.ReaderProfile
import com.example.data.ReaderRepository
import com.example.data.ReadingBook
import com.example.data.ReadingTheme
import com.example.data.UiState
import com.example.i18n.AppLanguage
import com.example.pdf.PdfStorageManager
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LibraryFilter {
    ALL,
    READING,
    FAVORITES,
    FINISHED
}

class LibraryViewModel(
    private val repository: ReaderRepository,
    private val localPrefs: LocalPreferencesStore,
    val pdfManager: PdfStorageManager,
    private val currentUserId: String
) : ViewModel() {

    val localPrefsState: StateFlow<LocalReaderPrefs> = localPrefs.prefsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = LocalReaderPrefs()
        )

    val booksState: StateFlow<UiState<List<ReadingBook>>> = repository.observeBooks(currentUserId)
        .map<List<ReadingBook>, UiState<List<ReadingBook>>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing books", rootError)
            emit(UiState.Error(rootError.message ?: "Failed to load reading library"))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedFilter = MutableStateFlow(LibraryFilter.ALL)
    val selectedFilter: StateFlow<LibraryFilter> = _selectedFilter.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _activeBook = MutableStateFlow<ReadingBook?>(null)
    val activeBook: StateFlow<ReadingBook?> = _activeBook.asStateFlow()

    init {
        viewModelScope.launch {
            repository.observeProfile(currentUserId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    Log.w(TAG, "Profile observer error", firestoreError ?: error)
                }
                .collect { profile ->
                    if (profile != null) {
                        localPrefs.syncFromProfile(profile)
                    } else {
                        val current = localPrefsState.value
                        repository.savePreferences(
                            userId = currentUserId,
                            language = current.language,
                            readingTheme = current.readingTheme,
                            pageFlipStyle = current.pageFlipStyle,
                            brightness = current.brightness,
                            keepScreenOn = current.keepScreenOn
                        )
                    }
                }
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectFilter(filter: LibraryFilter) {
        _selectedFilter.value = filter
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun openBook(book: ReadingBook) {
        _activeBook.value = book
    }

    fun closeReader() {
        _activeBook.value = null
    }

    fun importPdf(uri: Uri) {
        if (_isImporting.value) return
        viewModelScope.launch {
            _isImporting.value = true
            try {
                val imported = pdfManager.importPdfFromUri(uri).getOrElse { err ->
                    _statusMessage.value = err.localizedMessage ?: "Failed to read PDF file"
                    return@launch
                }
                val result = repository.upsertBookFromImport(
                    userId = currentUserId,
                    bookId = imported.bookId,
                    title = imported.title,
                    author = imported.author,
                    fileName = imported.fileName,
                    fileUri = imported.fileUri,
                    localCacheName = imported.localCacheName,
                    totalPages = imported.totalPages,
                    coverTintIndex = imported.coverTintIndex,
                    languageTag = imported.languageTag
                )
                result.onSuccess { book ->
                    _activeBook.value = book
                }.onFailure { err ->
                    _statusMessage.value = err.localizedMessage ?: "Could not save book to cloud history"
                }
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun openBilingualGuide() {
        if (_isImporting.value) return
        viewModelScope.launch {
            _isImporting.value = true
            try {
                val guide = pdfManager.ensureBilingualGuidePdf().getOrElse { err ->
                    _statusMessage.value = err.localizedMessage ?: "Failed to prepare bilingual guide"
                    return@launch
                }
                val result = repository.upsertBookFromImport(
                    userId = currentUserId,
                    bookId = guide.bookId,
                    title = guide.title,
                    author = guide.author,
                    fileName = guide.fileName,
                    fileUri = guide.fileUri,
                    localCacheName = guide.localCacheName,
                    totalPages = guide.totalPages,
                    coverTintIndex = guide.coverTintIndex,
                    languageTag = guide.languageTag
                )
                result.onSuccess { book ->
                    _activeBook.value = book
                }.onFailure { err ->
                    _statusMessage.value = err.localizedMessage ?: "Could not open bilingual guide"
                }
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun toggleFavorite(book: ReadingBook) {
        viewModelScope.launch {
            repository.updateBookMeta(
                userId = currentUserId,
                bookId = book.id,
                favorite = !book.favorite
            ).onFailure { err ->
                _statusMessage.value = err.localizedMessage ?: "Update failed"
            }
        }
    }

    fun editBookInfo(book: ReadingBook, newTitle: String, newAuthor: String) {
        val trimmedTitle = newTitle.trim()
        if (trimmedTitle.isEmpty()) return
        viewModelScope.launch {
            repository.updateBookMeta(
                userId = currentUserId,
                bookId = book.id,
                title = trimmedTitle,
                author = newAuthor.trim()
            ).onFailure { err ->
                _statusMessage.value = err.localizedMessage ?: "Update failed"
            }
        }
    }

    fun deleteBook(book: ReadingBook) {
        viewModelScope.launch {
            repository.deleteBook(currentUserId, book.id)
                .onSuccess {
                    pdfManager.deleteCachedFile(book.localCacheName)
                }
                .onFailure { err ->
                    _statusMessage.value = err.localizedMessage ?: "Could not remove book"
                }
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            localPrefs.saveLanguage(language)
            val prefs = localPrefsState.value
            repository.savePreferences(
                userId = currentUserId,
                language = language,
                readingTheme = prefs.readingTheme,
                pageFlipStyle = prefs.pageFlipStyle,
                brightness = prefs.brightness,
                keepScreenOn = prefs.keepScreenOn
            )
        }
    }

    fun cycleTheme() {
        val current = localPrefsState.value.readingTheme
        val next = when (current) {
            ReadingTheme.PAPER -> ReadingTheme.SEPIA
            ReadingTheme.SEPIA -> ReadingTheme.DARK
            ReadingTheme.DARK -> ReadingTheme.AMOLED
            ReadingTheme.AMOLED -> ReadingTheme.PAPER
        }
        setReadingTheme(next)
    }

    fun setReadingTheme(theme: ReadingTheme) {
        viewModelScope.launch {
            localPrefs.saveReadingTheme(theme)
            val prefs = localPrefsState.value
            repository.savePreferences(
                userId = currentUserId,
                language = prefs.language,
                readingTheme = theme,
                pageFlipStyle = prefs.pageFlipStyle,
                brightness = prefs.brightness,
                keepScreenOn = prefs.keepScreenOn
            )
        }
    }

    fun setPageFlipStyle(style: PageFlipStyle) {
        viewModelScope.launch {
            localPrefs.savePageFlipStyle(style)
            val prefs = localPrefsState.value
            repository.savePreferences(
                userId = currentUserId,
                language = prefs.language,
                readingTheme = prefs.readingTheme,
                pageFlipStyle = style,
                brightness = prefs.brightness,
                keepScreenOn = prefs.keepScreenOn
            )
        }
    }

    fun setBrightness(brightness: Float) {
        viewModelScope.launch {
            localPrefs.saveBrightness(brightness)
            val prefs = localPrefsState.value
            repository.savePreferences(
                userId = currentUserId,
                language = prefs.language,
                readingTheme = prefs.readingTheme,
                pageFlipStyle = prefs.pageFlipStyle,
                brightness = brightness,
                keepScreenOn = prefs.keepScreenOn
            )
        }
    }

    fun setKeepScreenOn(keepOn: Boolean) {
        viewModelScope.launch {
            localPrefs.saveKeepScreenOn(keepOn)
            val prefs = localPrefsState.value
            repository.savePreferences(
                userId = currentUserId,
                language = prefs.language,
                readingTheme = prefs.readingTheme,
                pageFlipStyle = prefs.pageFlipStyle,
                brightness = prefs.brightness,
                keepScreenOn = keepOn
            )
        }
    }

    private companion object {
        const val TAG = "LibraryVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
