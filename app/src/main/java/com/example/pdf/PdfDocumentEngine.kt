package com.example.pdf

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.abs

data class ImportedPdfInfo(
    val bookId: String,
    val title: String,
    val author: String,
    val fileName: String,
    val fileUri: String,
    val localCacheName: String,
    val totalPages: Int,
    val coverTintIndex: Int,
    val languageTag: String
)

class PdfStorageManager(private val context: Context) {

    private val pdfDir: File
        get() = File(context.filesDir, "pdfs").apply { if (!exists()) mkdirs() }

    private val thumbCache = object : LruCache<String, Bitmap>(24) {}

    fun cachedFileFor(localCacheName: String): File? {
        if (localCacheName.isBlank()) return null
        val file = File(pdfDir, localCacheName)
        return if (file.exists() && file.length() > 0L) file else null
    }

    suspend fun importPdfFromUri(uri: Uri): Result<ImportedPdfInfo> = withContext(Dispatchers.IO) {
        runCatching {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Some transient providers don't support persistable grants; local cache copy guarantees access.
            }

            val rawName = queryDisplayName(uri) ?: "Document_${System.currentTimeMillis()}.pdf"
            val safeFileName = if (rawName.endsWith(".pdf", ignoreCase = true)) rawName else "$rawName.pdf"
            val tempFile = File(pdfDir, "tmp_${System.currentTimeMillis()}.pdf")

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: error("Unable to open selected PDF stream")

            val hashPrefix = sha256Prefix(tempFile)
            val bookId = "pdf_$hashPrefix"
            val cacheFileName = "$bookId.pdf"
            val finalFile = File(pdfDir, cacheFileName)
            if (finalFile.exists()) {
                tempFile.delete()
            } else {
                tempFile.renameTo(finalFile)
            }

            val pageCount = inspectPageCount(finalFile)
            require(pageCount > 0) { "PDF has no readable pages" }

            val cleanTitle = safeFileName
                .removeSuffix(".pdf")
                .removeSuffix(".PDF")
                .replace('_', ' ')
                .replace('-', ' ')
                .trim()
                .ifBlank { "Untitled Book" }

            val hasBangla = cleanTitle.any { it in '\u0980'..'\u09FF' }
            val tint = abs(hashPrefix.hashCode()) % 8

            ImportedPdfInfo(
                bookId = bookId,
                title = cleanTitle.take(180),
                author = "",
                fileName = safeFileName.take(180),
                fileUri = uri.toString().take(950),
                localCacheName = cacheFileName,
                totalPages = pageCount,
                coverTintIndex = tint,
                languageTag = if (hasBangla) "bn" else "en"
            )
        }
    }

    suspend fun ensureBilingualGuidePdf(): Result<ImportedPdfInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val bookId = "pata_bilingual_guide_v1"
            val cacheFileName = "$bookId.pdf"
            val targetFile = File(pdfDir, cacheFileName)
            if (!targetFile.exists() || targetFile.length() == 0L) {
                generateBilingualGuidePdf(targetFile)
            }
            val pageCount = inspectPageCount(targetFile)
            ImportedPdfInfo(
                bookId = bookId,
                title = "Pata Reader Guide • পাতা পাঠ নির্দেশিকা",
                author = "English & বাংলা Edition",
                fileName = "Pata_Reader_Bilingual_Guide.pdf",
                fileUri = "internal://pata_bilingual_guide_v1",
                localCacheName = cacheFileName,
                totalPages = pageCount,
                coverTintIndex = 0,
                languageTag = "bilingual"
            )
        }
    }

    suspend fun renderCoverThumbnail(localCacheName: String, fileUri: String): Bitmap? =
        withContext(Dispatchers.IO) {
            val key = localCacheName.ifBlank { fileUri }
            thumbCache.get(key)?.let { return@withContext it }

            val pfd = openParcelFileDescriptor(localCacheName, fileUri) ?: return@withContext null
            pfd.use { descriptor ->
                try {
                    PdfRenderer(descriptor).use { renderer ->
                        if (renderer.pageCount <= 0) return@withContext null
                        renderer.openPage(0).use { page ->
                            val targetW = 240
                            val ratio = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                            val targetH = (targetW * ratio).toInt().coerceIn(240, 380)
                            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            val canvas = Canvas(bmp)
                            canvas.drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            thumbCache.put(key, bmp)
                            bmp
                        }
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }

    fun openParcelFileDescriptor(localCacheName: String, fileUri: String): ParcelFileDescriptor? {
        val cached = cachedFileFor(localCacheName)
        if (cached != null) {
            return try {
                ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: Exception) {
                null
            }
        }
        if (fileUri.startsWith("internal://")) {
            val file = File(pdfDir, "pata_bilingual_guide_v1.pdf")
            if (!file.exists()) {
                generateBilingualGuidePdf(file)
            }
            return try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: Exception) {
                null
            }
        }
        return try {
            context.contentResolver.openFileDescriptor(Uri.parse(fileUri), "r")
        } catch (_: Exception) {
            null
        }
    }

    fun deleteCachedFile(localCacheName: String) {
        if (localCacheName.isNotBlank() && !localCacheName.startsWith("pata_bilingual_guide")) {
            File(pdfDir, localCacheName).delete()
        }
    }

    private fun inspectPageCount(file: File): Int {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                return renderer.pageCount
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256Prefix(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var read: Int
            while (input.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().take(10).joinToString("") { "%02x".format(it) }
    }

    private fun generateBilingualGuidePdf(targetFile: File) {
        val englishSerif = ResourcesCompat.getFont(context, R.font.newsreader) ?: Typeface.SERIF
        val englishSans = ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) ?: Typeface.SANS_SERIF
        val banglaSerif = ResourcesCompat.getFont(context, R.font.noto_serif_bengali) ?: Typeface.SERIF
        val banglaSans = ResourcesCompat.getFont(context, R.font.noto_sans_bengali) ?: Typeface.SANS_SERIF

        val doc = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val margin = 52f
        val contentWidth = (pageWidth - margin * 2).toInt()

        data class GuidePage(
            val chapterLabel: String,
            val enTitle: String,
            val bnTitle: String,
            val enBody: String,
            val bnBody: String,
            val quoteEn: String,
            val quoteBn: String
        )

        val pages = listOf(
            GuidePage(
                chapterLabel = "CHAPTER I  •  অধ্যায় ১",
                enTitle = "Welcome to Pata Reader",
                bnTitle = "পাতা রিডারে আপনাকে স্বাগতম",
                enBody = "Pata Reader transforms your Android phone into a calm, Kindle-inspired sanctuary for PDF books. Every page is rendered at high resolution so fine English serifs and intricate Bangla conjuncts remain razor sharp—whether you read under bright sunlight or beside a midnight lamp.",
                bnBody = "পাতা রিডার আপনার অ্যান্ড্রয়েড ফোনকে একটি শান্ত, কিন্ডল-স্টাইল বই পড়ার জগতে পরিণত করে। প্রতিটি পৃষ্ঠা উচ্চ রেজোলিউশনে রেন্ডার হয়, ফলে ইংরেজি ও বাংলার যুক্তাক্ষরগুলো দিনের আলোয় কিংবা রাতের ডার্ক মোডেও থাকে ঝকঝকে ও আরামদায়ক।",
                quoteEn = "“A room without books is like a body without a soul.”",
                quoteBn = "“বই কিনে কেউ কখনো দেউলিয়া হয় না।” — প্রমথ চৌধুরী"
            ),
            GuidePage(
                chapterLabel = "CHAPTER II  •  অধ্যায় ২",
                enTitle = "Kindle Dark, Sepia & Midnight Modes",
                bnTitle = "ডার্ক মোড, সেপিয়া ও রাত্রিকালীন পাঠ",
                enBody = "Tap the center of this page to reveal the reading bar, then open Display Settings (Aa). Switch effortlessly between crisp Paper, warm Sepia parchment, soothing Kindle Dark mode, and battery-saving Midnight AMOLED black. Adjust the built-in dimmer slider for late-night comfort.",
                bnBody = "পাতার মাঝখানে ট্যাপ করে রিডিং মেনু খুলুন এবং ডিসপ্লে সেটিংস (Aa) থেকে পছন্দের পাতার রঙ বেছে নিন। কাগজের সাদা, চোখের আরামের জন্য সেপিয়া, রাতের পড়ার জন্য ডার্ক মোড অথবা সম্পূর্ণ কালো অ্যামোলেড মোড ব্যবহার করুন।",
                quoteEn = "Tip: Even standard white-background PDFs invert gently in Dark Mode.",
                quoteBn = "টিপস: সাধারণ সাদা ব্যাকগ্রাউন্ডের পিডিএফও ডার্ক মোডে চোখের জন্য আরামদায়ক হয়ে যায়।"
            ),
            GuidePage(
                chapterLabel = "CHAPTER III  •  অধ্যায় ৩",
                enTitle = "Tactile 3D Page Flip Animations",
                bnTitle = "৩ডি পাতা উল্টানোর অভিজ্ঞতা",
                enBody = "Drag from the right or left edge—or tap the outer margins—to turn pages with realistic 3D book-spine curl physics and soft page shadows. Prefer a classic slide or zero-distraction E-Ink crossfade? Choose your favorite page turn style anytime in Display Settings.",
                bnBody = "পাতার ডান বা বাম দিক থেকে আঙুল টানুন অথবা প্রান্তে ট্যাপ করুন—আসল বইয়ের মতোই ৩ডি কার্ল অ্যানিমেশন ও ছায়ার অনুভূতি পাবেন। চাইলে সেটিংস থেকে স্লাইড বা ই-ইঙ্ক ফেড অ্যানিমেশনও বেছে নিতে পারেন।",
                quoteEn = "Try dragging this page gently toward the left to feel the 3D curl!",
                quoteBn = "এই পাতাটি আস্তে করে বাম দিকে টেনে ৩ডি পাতা উল্টানো পরীক্ষা করে দেখুন!"
            ),
            GuidePage(
                chapterLabel = "CHAPTER IV  •  অধ্যায় ৪",
                enTitle = "Highlights, Margin Notes & Freehand Ink",
                bnTitle = "হাইলাইট, নোট এবং কলমের দাগ",
                enBody = "Use the bottom annotation toolbar to mark up any PDF:\n• Highlight: Drag across a passage to paint a luminous translucent marker and attach a comment.\n• Note: Tap anywhere on a page to pin a Bangla or English sticky note.\n• Ink: Sketch underlines, brackets, or margin diagrams freely with your finger.",
                bnBody = "নিচের অ্যানোটেশন টুলবার ব্যবহার করে যেকোনো পিডিএফ পাতায় দাগ বা নোট রাখুন:\n• হাইলাইট: গুরুত্বপূর্ণ লাইনের ওপর আঙুল টেনে রঙিন হাইলাইট করুন।\n• নোট: পাতার যেকোনো স্থানে ট্যাপ করে বাংলা বা ইংরেজিতে নোট লিখুন।\n• কলম: আঙুল দিয়ে পাতায় আঁকুন বা আন্ডারলাইন করুন।",
                quoteEn = "Every annotation is saved in the cloud and listed in your Notes drawer.",
                quoteBn = "আপনার প্রতিটি নোট ও হাইলাইট ক্লাউডে সংরক্ষিত থাকবে এবং যেকোনো সময় নোট তালিকা থেকে দেখা যাবে।"
            ),
            GuidePage(
                chapterLabel = "CHAPTER V  •  অধ্যায় ৫",
                enTitle = "Automatic Reading History & Resume",
                bnTitle = "স্বয়ংক্রিয় পড়ার ইতিহাস ও বুকমার্ক",
                enBody = "Whenever you flip a page, add a bookmark, or leave the app mid-chapter, Pata Reader automatically saves your exact page number, percentage progress, and reading duration. Next time you open the app, your book waits at the top of your shelf—ready to resume with a single tap.",
                bnBody = "আপনি যখনই পাতা উল্টান, বুকমার্ক যোগ করেন বা মাঝপথে পড়া ছেড়ে বেরিয়ে যান, পাতা রিডার আপনার ঠিক সেই পৃষ্ঠা, অগ্রগতি ও পড়ার সময় স্বয়ংক্রিয়ভাবে সংরক্ষণ করে রাখে। পরেরবার অ্যাপ খুললেই এক ট্যাপে ঠিক সেখান থেকেই পড়া শুরু করতে পারবেন।",
                quoteEn = "“Where the mind is without fear and the head is held high...”",
                quoteBn = "“চিত্ত যেথা ভয়শূন্য, উচ্চ যেথা শির, জ্ঞান যেথা মুক্ত...” — রবীন্দ্রনাথ ঠাকুর"
            )
        )

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D5C7AE")
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
        }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9C631C")
            style = Paint.Style.FILL
        }
        val quoteBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F5EFE2")
            style = Paint.Style.FILL
        }
        val chapterPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8E5410")
            textSize = 11f
            typeface = banglaSans
            letterSpacing = 0.08f
        }
        val enTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1B1916")
            textSize = 24f
            typeface = Typeface.create(englishSerif, Typeface.BOLD)
        }
        val bnTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3B3124")
            textSize = 20f
            typeface = Typeface.create(banglaSerif, Typeface.BOLD)
        }
        val enBodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2A2620")
            textSize = 13.5f
            typeface = englishSerif
        }
        val bnBodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2A2620")
            textSize = 13.5f
            typeface = banglaSerif
        }
        val quoteEnPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4B3A24")
            textSize = 12.5f
            typeface = Typeface.create(englishSerif, Typeface.ITALIC)
        }
        val quoteBnPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4B3A24")
            textSize = 12.5f
            typeface = banglaSerif
        }
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7D7160")
            textSize = 10.5f
            typeface = englishSans
        }

        pages.forEachIndexed { idx, pageData ->
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, idx + 1).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            // Subtle classic book frame
            canvas.drawRect(30f, 30f, pageWidth - 30f, pageHeight - 30f, borderPaint)

            var y = 64f
            canvas.drawText(pageData.chapterLabel, margin, y, chapterPaint)
            y += 14f
            canvas.drawRect(margin, y, margin + 44f, y + 2.5f, accentPaint)
            y += 28f

            y = drawParagraph(canvas, pageData.enTitle, enTitlePaint, margin, y, contentWidth, 1.25f)
            y += 8f
            y = drawParagraph(canvas, pageData.bnTitle, bnTitlePaint, margin, y, contentWidth, 1.3f)
            y += 24f

            y = drawParagraph(canvas, pageData.enBody, enBodyPaint, margin, y, contentWidth, 1.55f)
            y += 22f

            canvas.drawLine(margin, y, pageWidth - margin, y, borderPaint)
            y += 22f

            y = drawParagraph(canvas, pageData.bnBody, bnBodyPaint, margin, y, contentWidth, 1.65f)
            y += 28f

            val boxTop = y
            val qEnLayout = StaticLayout.Builder.obtain(
                pageData.quoteEn, 0, pageData.quoteEn.length, quoteEnPaint, contentWidth - 36
            ).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.4f).build()
            val qBnLayout = StaticLayout.Builder.obtain(
                pageData.quoteBn, 0, pageData.quoteBn.length, quoteBnPaint, contentWidth - 36
            ).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.45f).build()

            val boxHeight = qEnLayout.height + qBnLayout.height + 42f
            canvas.drawRoundRect(
                RectF(margin, boxTop, pageWidth - margin, boxTop + boxHeight),
                10f,
                10f,
                quoteBgPaint
            )
            canvas.drawRect(margin, boxTop + 10f, margin + 4f, boxTop + boxHeight - 10f, accentPaint)

            canvas.save()
            canvas.translate(margin + 18f, boxTop + 16f)
            qEnLayout.draw(canvas)
            canvas.translate(0f, qEnLayout.height + 10f)
            qBnLayout.draw(canvas)
            canvas.restore()

            val footerText = "Pata Reader • Page ${idx + 1} of ${pages.size}"
            val textWidth = footerPaint.measureText(footerText)
            canvas.drawText(footerText, (pageWidth - textWidth) / 2f, pageHeight - 48f, footerPaint)

            doc.finishPage(page)
        }

        FileOutputStream(targetFile).use { out ->
            doc.writeTo(out)
        }
        doc.close()
    }

    private fun drawParagraph(
        canvas: Canvas,
        text: String,
        paint: TextPaint,
        x: Float,
        y: Float,
        width: Int,
        lineSpacingMult: Float
    ): Float {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, lineSpacingMult)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return y + layout.height
    }
}

class PdfPageRendererSession(
    private val pfd: ParcelFileDescriptor
) : AutoCloseable {

    private val mutex = Mutex()
    private val renderer = PdfRenderer(pfd)
    private var closed = false

    val pageCount: Int get() = renderer.pageCount

    private val bitmapCache = object : LruCache<String, Bitmap>(10) {}

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed || pageIndex !in 0 until renderer.pageCount) return@withLock null
            val safeWidth = targetWidthPx.coerceIn(480, 1800)
            val cacheKey = "${pageIndex}_$safeWidth"
            bitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return@withLock it }

            try {
                renderer.openPage(pageIndex).use { page ->
                    val aspect = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                    val targetHeight = (safeWidth * aspect).toInt().coerceIn(480, 2800)
                    val bitmap = Bitmap.createBitmap(safeWidth, targetHeight, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmapCache.put(cacheKey, bitmap)
                    bitmap
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun close() {
        if (!closed) {
            closed = true
            try {
                bitmapCache.evictAll()
                renderer.close()
            } catch (_: Exception) {
            }
            try {
                pfd.close()
            } catch (_: Exception) {
            }
        }
    }
}
