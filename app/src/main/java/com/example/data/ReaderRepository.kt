package com.example.data

import android.content.Context
import com.example.R
import com.example.i18n.AppLanguage
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlin.math.roundToInt

class ReaderRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        }
        return uid
    }

    private fun sanitizeDocId(raw: String): String {
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(120)
        return cleaned.ifBlank { "doc_${System.currentTimeMillis()}" }
    }

    fun observeProfile(userId: String): Flow<ReaderProfile?> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId"
        emitAll(
            db.collection("users").document(userId)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            ReaderProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun savePreferences(
        userId: String,
        language: AppLanguage,
        readingTheme: ReadingTheme,
        pageFlipStyle: PageFlipStyle,
        brightness: Float,
        keepScreenOn: Boolean
    ): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val safeBrightness = brightness.toDouble().coerceIn(0.15, 1.0)
            val docRef = db.collection("users").document(uid)
            val existing = docRef.get().await()
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "language" to language.code,
                        "readingTheme" to readingTheme.key,
                        "pageFlipStyle" to pageFlipStyle.key,
                        "brightness" to safeBrightness,
                        "keepScreenOn" to keepScreenOn,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "language" to language.code,
                        "readingTheme" to readingTheme.key,
                        "pageFlipStyle" to pageFlipStyle.key,
                        "brightness" to safeBrightness,
                        "keepScreenOn" to keepScreenOn,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeBooks(userId: String): Flow<List<ReadingBook>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/books"
        emitAll(
            db.collection("users").document(userId).collection("books")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ReadingBook::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.lastOpenedAt ?: it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun upsertBookFromImport(
        userId: String,
        bookId: String,
        title: String,
        author: String,
        fileName: String,
        fileUri: String,
        localCacheName: String,
        totalPages: Int,
        coverTintIndex: Int,
        languageTag: String
    ): Result<ReadingBook> {
        val safeId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val safeTotalPages = totalPages.coerceIn(1, 50000)
            val safeTitle = title.trim().ifBlank { "Untitled PDF" }.take(200)
            val safeAuthor = author.trim().take(120)
            val safeFileName = fileName.trim().ifBlank { "document.pdf" }.take(200)
            val safeFileUri = fileUri.trim().ifBlank { "local://$safeId" }.take(1000)
            val safeCache = localCacheName.trim().take(200)
            val safeTint = coverTintIndex.coerceIn(0, 7)
            val safeLang = if (languageTag in listOf("en", "bn", "bilingual")) languageTag else "bilingual"

            val docRef = db.collection("users").document(uid).collection("books").document(safeId)
            val snapshot = docRef.get().await()

            if (snapshot.exists()) {
                val existing = snapshot.toObject(
                    ReadingBook::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                val restoredPage = (existing?.currentPageInt ?: 0).coerceIn(0, safeTotalPages - 1)
                val progress = computeProgressPercent(restoredPage, safeTotalPages)
                docRef.update(
                    mapOf(
                        "totalPages" to safeTotalPages.toLong(),
                        "currentPage" to restoredPage.toLong(),
                        "progressPercent" to progress,
                        "fileUri" to safeFileUri,
                        "localCacheName" to safeCache,
                        "lastOpenedAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                val updated = (existing ?: ReadingBook(id = safeId, userId = uid)).copy(
                    id = safeId,
                    totalPages = safeTotalPages.toLong(),
                    currentPage = restoredPage.toLong(),
                    progressPercent = progress,
                    fileUri = safeFileUri,
                    localCacheName = safeCache
                )
                Result.success(updated)
            } else {
                val initialProgress = computeProgressPercent(0, safeTotalPages)
                val payload = mapOf(
                    "userId" to uid,
                    "title" to safeTitle,
                    "author" to safeAuthor,
                    "fileName" to safeFileName,
                    "fileUri" to safeFileUri,
                    "localCacheName" to safeCache,
                    "totalPages" to safeTotalPages.toLong(),
                    "currentPage" to 0L,
                    "progressPercent" to initialProgress,
                    "readingTimeSeconds" to 0L,
                    "bookmarkedPages" to emptyList<Long>(),
                    "coverTintIndex" to safeTint.toLong(),
                    "languageTag" to safeLang,
                    "favorite" to false,
                    "finished" to (safeTotalPages == 1),
                    "lastOpenedAt" to FieldValue.serverTimestamp(),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(payload).await()
                Result.success(
                    ReadingBook(
                        id = safeId,
                        userId = uid,
                        title = safeTitle,
                        author = safeAuthor,
                        fileName = safeFileName,
                        fileUri = safeFileUri,
                        localCacheName = safeCache,
                        totalPages = safeTotalPages.toLong(),
                        currentPage = 0L,
                        progressPercent = initialProgress,
                        readingTimeSeconds = 0L,
                        bookmarkedPages = emptyList(),
                        coverTintIndex = safeTint.toLong(),
                        languageTag = safeLang,
                        favorite = false,
                        finished = (safeTotalPages == 1)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun saveReadingProgress(
        userId: String,
        bookId: String,
        currentPage: Int,
        totalPages: Int,
        readingTimeSeconds: Long
    ): Result<Unit> {
        val safeId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val safeTotal = totalPages.coerceIn(1, 50000)
            val safePage = currentPage.coerceIn(0, safeTotal - 1)
            val progress = computeProgressPercent(safePage, safeTotal)
            val safeSeconds = readingTimeSeconds.coerceIn(0L, 100_000_000L)
            val finished = safePage >= safeTotal - 1

            db.collection("users").document(uid).collection("books").document(safeId)
                .update(
                    mapOf(
                        "currentPage" to safePage.toLong(),
                        "totalPages" to safeTotal.toLong(),
                        "progressPercent" to progress,
                        "readingTimeSeconds" to safeSeconds,
                        "finished" to finished,
                        "lastOpenedAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleBookmark(
        userId: String,
        bookId: String,
        updatedPages: List<Int>
    ): Result<Unit> {
        val safeId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val bounded = updatedPages
                .map { it.coerceIn(0, 50000).toLong() }
                .distinct()
                .sorted()
                .take(500)
            db.collection("users").document(uid).collection("books").document(safeId)
                .update(
                    mapOf(
                        "bookmarkedPages" to bounded,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateBookMeta(
        userId: String,
        bookId: String,
        title: String? = null,
        author: String? = null,
        favorite: Boolean? = null,
        languageTag: String? = null
    ): Result<Unit> {
        val safeId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val updates = mutableMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (title != null) {
                val safeTitle = title.trim().take(200)
                require(safeTitle.isNotEmpty()) { "Title cannot be empty" }
                updates["title"] = safeTitle
            }
            if (author != null) {
                updates["author"] = author.trim().take(120)
            }
            if (favorite != null) {
                updates["favorite"] = favorite
            }
            if (languageTag != null && languageTag in listOf("en", "bn", "bilingual")) {
                updates["languageTag"] = languageTag
            }
            db.collection("users").document(uid).collection("books").document(safeId)
                .update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteBook(userId: String, bookId: String): Result<Unit> {
        val safeId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val bookRef = db.collection("users").document(uid).collection("books").document(safeId)
            val annotations = bookRef.collection("annotations").get().await()
            for (doc in annotations.documents) {
                doc.reference.delete().await()
            }
            bookRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    fun observeAnnotations(userId: String, bookId: String): Flow<List<PdfAnnotation>> = flow {
        require(userId.isNotBlank() && bookId.isNotBlank()) { "userId and bookId must not be blank" }
        val safeId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeId/annotations"
        emitAll(
            db.collection("users").document(userId)
                .collection("books").document(safeId)
                .collection("annotations")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        PdfAnnotation::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedWith(
                        compareBy<PdfAnnotation> { it.pageIndex }
                            .thenBy { it.createdAt ?: Timestamp(0, 0) }
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun addAnnotation(
        userId: String,
        bookId: String,
        pageIndex: Int,
        type: AnnotationType,
        colorHex: String,
        text: String,
        anchorX: Float,
        anchorY: Float,
        width: Float = 0f,
        height: Float = 0f,
        strokeWidth: Float = 4f,
        strokeCoords: List<Float> = emptyList()
    ): Result<String> {
        val safeBookId = sanitizeDocId(bookId)
        var docPath = "users/$userId/books/$safeBookId/annotations"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val safeColor = if (colorHex.matches(Regex("^#[0-9a-fA-F]{3,8}$"))) colorHex else "#F5C542"
            val safeText = text.trim().take(2000)
            val safeCoords = strokeCoords
                .take(400)
                .map { it.toDouble().coerceIn(0.0, 1.0) }
            val docRef = db.collection("users").document(uid)
                .collection("books").document(safeBookId)
                .collection("annotations").document()
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "bookId" to safeBookId,
                "pageIndex" to pageIndex.coerceIn(0, 50000).toLong(),
                "annotationType" to type.key,
                "colorHex" to safeColor,
                "text" to safeText,
                "anchorX" to anchorX.toDouble().coerceIn(0.0, 1.0),
                "anchorY" to anchorY.toDouble().coerceIn(0.0, 1.0),
                "width" to width.toDouble().coerceIn(0.0, 1.0),
                "height" to height.toDouble().coerceIn(0.0, 1.0),
                "strokeWidth" to strokeWidth.toDouble().coerceIn(0.5, 30.0),
                "strokeCoords" to safeCoords,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateAnnotation(
        userId: String,
        bookId: String,
        annotationId: String,
        text: String,
        colorHex: String
    ): Result<Unit> {
        val safeBookId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeBookId/annotations/$annotationId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            require(annotationId.isNotBlank()) { "Annotation ID must not be blank" }
            val safeColor = if (colorHex.matches(Regex("^#[0-9a-fA-F]{3,8}$"))) colorHex else "#F5C542"
            val safeText = text.trim().take(2000)

            db.collection("users").document(uid)
                .collection("books").document(safeBookId)
                .collection("annotations").document(annotationId)
                .update(
                    mapOf(
                        "text" to safeText,
                        "colorHex" to safeColor,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteAnnotation(
        userId: String,
        bookId: String,
        annotationId: String
    ): Result<Unit> {
        val safeBookId = sanitizeDocId(bookId)
        val path = "users/$userId/books/$safeBookId/annotations/$annotationId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            require(annotationId.isNotBlank()) { "Annotation ID must not be blank" }
            db.collection("users").document(uid)
                .collection("books").document(safeBookId)
                .collection("annotations").document(annotationId)
                .delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    companion object {
        fun computeProgressPercent(currentPage: Int, totalPages: Int): Double {
            if (totalPages <= 1) return 100.0
            val pct = ((currentPage + 1).toDouble() / totalPages.toDouble()) * 100.0
            return ((pct * 10.0).roundToInt() / 10.0).coerceIn(0.0, 100.0)
        }
    }
}
