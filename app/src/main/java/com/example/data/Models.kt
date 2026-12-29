package com.example.data

import androidx.annotation.Keep
import androidx.compose.ui.graphics.Color
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class ReadingTheme(
    val key: String,
    val pageBackground: Color,
    val chromeBackground: Color,
    val contentTint: Color,
    val isDark: Boolean
) {
    PAPER(
        key = "PAPER",
        pageBackground = Color(0xFFFAF7F0),
        chromeBackground = Color(0xFFF3ECE0),
        contentTint = Color(0xFF1C1A16),
        isDark = false
    ),
    SEPIA(
        key = "SEPIA",
        pageBackground = Color(0xFFF3E7CE),
        chromeBackground = Color(0xFFE8D8B9),
        contentTint = Color(0xFF332615),
        isDark = false
    ),
    DARK(
        key = "DARK",
        pageBackground = Color(0xFF181C22),
        chromeBackground = Color(0xFF12161C),
        contentTint = Color(0xFFEAE3D5),
        isDark = true
    ),
    AMOLED(
        key = "AMOLED",
        pageBackground = Color(0xFF000000),
        chromeBackground = Color(0xFF0A0C0F),
        contentTint = Color(0xFFDCD6C9),
        isDark = true
    );

    companion object {
        fun fromKey(raw: String?): ReadingTheme =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: DARK
    }
}

enum class PageFlipStyle(val key: String) {
    CURL_3D("CURL_3D"),
    SLIDE("SLIDE"),
    FADE("FADE");

    companion object {
        fun fromKey(raw: String?): PageFlipStyle =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: CURL_3D
    }
}

enum class AnnotationType(val key: String) {
    NOTE("NOTE"),
    HIGHLIGHT("HIGHLIGHT"),
    INK("INK");

    companion object {
        fun fromKey(raw: String?): AnnotationType =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: NOTE
    }
}

enum class ReaderTool {
    READ,
    HIGHLIGHT,
    NOTE,
    INK
}

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

@Keep
@IgnoreExtraProperties
data class ReaderProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val language: String = "en",
    val readingTheme: String = ReadingTheme.DARK.key,
    val pageFlipStyle: String = PageFlipStyle.CURL_3D.key,
    val brightness: Double = 1.0,
    val keepScreenOn: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ReadingBook(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val author: String = "",
    val fileName: String = "",
    val fileUri: String = "",
    val localCacheName: String = "",
    val totalPages: Long = 1L,
    val currentPage: Long = 0L,
    val progressPercent: Double = 0.0,
    val readingTimeSeconds: Long = 0L,
    val bookmarkedPages: List<Long> = emptyList(),
    val coverTintIndex: Long = 0L,
    val languageTag: String = "bilingual",
    val favorite: Boolean = false,
    val finished: Boolean = false,
    @ServerTimestamp val lastOpenedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val totalPagesInt: Int get() = totalPages.toInt().coerceAtLeast(1)
    val currentPageInt: Int get() = currentPage.toInt().coerceIn(0, (totalPagesInt - 1).coerceAtLeast(0))
    val bookmarkedPageInts: List<Int> get() = bookmarkedPages.map { it.toInt() }.distinct().sorted()
}

@Keep
@IgnoreExtraProperties
data class PdfAnnotation(
    @DocumentId val id: String = "",
    val userId: String = "",
    val bookId: String = "",
    val pageIndex: Long = 0L,
    val annotationType: String = AnnotationType.NOTE.key,
    val colorHex: String = "#F5C542",
    val text: String = "",
    val anchorX: Double = 0.5,
    val anchorY: Double = 0.5,
    val width: Double = 0.0,
    val height: Double = 0.0,
    val strokeWidth: Double = 4.0,
    val strokeCoords: List<Double> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val pageIndexInt: Int get() = pageIndex.toInt().coerceAtLeast(0)
    val parsedType: AnnotationType get() = AnnotationType.fromKey(annotationType)
}
