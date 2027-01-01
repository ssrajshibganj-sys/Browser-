package com.example.bot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class ExtractedPdfPagesResult(
    val file: File,
    val contentUri: Uri,
    val displayName: String,
    val includedPages: List<Int>,
    val totalSourcePages: Int,
    val sizeBytes: Long
)

data class ExtractedPageImagesResult(
    val files: List<File>,
    val contentUris: List<Uri>,
    val displayNames: List<String>,
    val includedPages: List<Int>,
    val totalSourcePages: Int,
    val totalSizeBytes: Long
)

/**
 * Parses page numbers referenced in Claude's generated video scripts (English or Bengali digits,
 * ranges like "1-4" / "1 to 4" / "১ থেকে ৪", lists like "1, 2, 5-7", and multi-video headings
 * like "Video 1: Pages 1-4"), and renders ONLY those exact pages out of the user's source PDF
 * into crisp JPEG images stored in a persistent in-app Arena Page Images folder for 100% reliable
 * Arena.ai image uploads.
 */
object BotPdfPageHelper {

    private const val MAX_PAGES_PER_SLICE = 20
    private const val MAX_RENDER_DIMENSION_PX = 1600
    private const val IMAGE_JPEG_QUALITY = 88
    private const val EXTRACTED_DIR_NAME = "bot_extracted_pdfs"
    private const val EXTRACTED_IMAGES_DIR_NAME = "bot_extracted_page_images"
    private const val PERSISTENT_ARENA_IMAGES_DIR_NAME = "bot_arena_page_images"

    private val PAGE_KEYWORD_REGEX = Regex(
        """(?i)(?:pdf[ \t]*pages?|book[ \t]*pages?|source[ \t]*pages?|pages?|pg\.?|pp\.?|p\.|পৃষ্ঠা(?:[ \t]*নম্বর|[ \t]*নং)?|পেজ(?:[ \t]*নম্বর|[ \t]*নং)?|পাতা)[ \t]*[:=\-#–—]?[ \t]*([0-9][0-9, \t&+\-–—]*(?:(?:to|and|থেকে|ও)[0-9, \t&+\-–—]*)*[0-9]|[0-9])"""
    )

    private val PAGE_RANGE_TOKEN_REGEX = Regex("""(\d{1,4})\s*(?:-|to)\s*(\d{1,4})""")
    private val SINGLE_NUMBER_REGEX = Regex("""\b(\d{1,4})\b""")

    /**
     * Converts Bengali numerals (০-৯) to ASCII (0-9) and normalizes dashes/range connectors.
     */
    fun normalizeNumeralsAndSeparators(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '০' -> sb.append('0')
                '১' -> sb.append('1')
                '২' -> sb.append('2')
                '৩' -> sb.append('3')
                '৪' -> sb.append('4')
                '৫' -> sb.append('5')
                '৬' -> sb.append('6')
                '৭' -> sb.append('7')
                '৮' -> sb.append('8')
                '৯' -> sb.append('9')
                '–', '—', '−', '~' -> sb.append('-')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
            .replace("থেকে", "-")
            .replace("হতে", "-")
            .replace(Regex("""(?i)\bto\b"""), "-")
    }

    /**
     * Parses a manual or extracted page specification string such as:
     * "1-4", "1, 2, 5-7", "Pages 3 to 6", "পৃষ্ঠা ১-৩, ৫" -> [1, 2, 3, 5]
     */
    fun parsePageSpec(spec: String, maxPageCount: Int? = null): List<Int> {
        val normalized = normalizeNumeralsAndSeparators(spec)
        if (normalized.isBlank()) return emptyList()

        val pages = LinkedHashSet<Int>()
        val upperLimit = maxPageCount ?: 1500

        // First consume explicit ranges like "1-4" or "5 - 8"
        val withoutRanges = PAGE_RANGE_TOKEN_REGEX.replace(normalized) { match ->
            val start = match.groupValues[1].toIntOrNull()
            val end = match.groupValues[2].toIntOrNull()
            if (start != null && end != null && start >= 1 && end >= start && end <= upperLimit) {
                val span = end - start + 1
                if (span <= MAX_PAGES_PER_SLICE) {
                    for (p in start..end) {
                        if (pages.size < MAX_PAGES_PER_SLICE) {
                            pages.add(p)
                        }
                    }
                }
            }
            " "
        }

        // Then consume remaining single page numbers (ignoring 4-digit years like 2025/2026)
        for (match in SINGLE_NUMBER_REGEX.findAll(withoutRanges)) {
            val num = match.groupValues[1].toIntOrNull() ?: continue
            if (num < 1 || num > upperLimit) continue
            if (maxPageCount == null && num >= 1900) continue
            if (pages.size < MAX_PAGES_PER_SLICE) {
                pages.add(num)
            }
        }

        return pages.sorted()
    }

    /**
     * Formats [1, 2, 3, 5, 6, 9] into compact human-readable form "1-3, 5-6, 9".
     */
    fun formatPageList(pages: List<Int>): String {
        val sorted = pages.filter { it > 0 }.distinct().sorted()
        if (sorted.isEmpty()) return ""
        val parts = mutableListOf<String>()
        var rangeStart = sorted[0]
        var prev = sorted[0]
        for (i in 1 until sorted.size) {
            val cur = sorted[i]
            if (cur == prev + 1) {
                prev = cur
            } else {
                parts.add(if (rangeStart == prev) "$rangeStart" else "$rangeStart-$prev")
                rangeStart = cur
                prev = cur
            }
        }
        parts.add(if (rangeStart == prev) "$rangeStart" else "$rangeStart-$prev")
        return parts.joinToString(", ")
    }

    /**
     * Automatically detects the PDF page numbers mentioned in Claude's reply for the given [videoNumber].
     * Checks video-specific headers first (e.g. "Video 1: Pages 1-4" / "ভিডিও ১ — পৃষ্ঠা ১-৪"),
     * then scans the top metadata section of the script for general page references ("Pages: 1-4", "পৃষ্ঠা: ১, ২, ৩").
     */
    fun extractPagesFromClaudeResponse(rawResponse: String, videoNumber: Int = 1): List<Int> {
        if (rawResponse.isBlank()) return emptyList()
        val normalized = normalizeNumeralsAndSeparators(rawResponse)
        val lines = normalized.lines()

        // Pass 1: Look for a line explicitly referencing this Video / Part / Episode number + pages
        val targetVideoRegex = Regex(
            """(?i)(?:video|ভিডিও|part|পর্ব|episode|chapter\s*video)\s*#?\s*0*$videoNumber\b"""
        )
        val anyOtherVideoRegex = Regex(
            """(?i)(?:video|ভিডিও|part|পর্ব|episode)\s*#?\s*(\d+)\b"""
        )

        for (i in lines.indices) {
            val line = lines[i]
            if (!targetVideoRegex.containsMatchIn(line)) continue

            // Check same line first
            val sameLineMatch = PAGE_KEYWORD_REGEX.find(line)
            if (sameLineMatch != null) {
                val parsed = parsePageSpec(sameLineMatch.groupValues[1])
                if (parsed.isNotEmpty()) return parsed
            }

            // Check next 4 lines immediately under the Video N heading (stopping if another Video heading starts)
            val endIdx = minOf(lines.size - 1, i + 4)
            for (j in (i + 1)..endIdx) {
                val nextLine = lines[j]
                val otherMatch = anyOtherVideoRegex.find(nextLine)
                if (otherMatch != null && otherMatch.groupValues[1].toIntOrNull() != videoNumber) {
                    break
                }
                val nextPageMatch = PAGE_KEYWORD_REGEX.find(nextLine)
                if (nextPageMatch != null) {
                    val parsed = parsePageSpec(nextPageMatch.groupValues[1])
                    if (parsed.isNotEmpty()) return parsed
                }
            }
        }

        // Pass 2: Scan the top 30 lines (header / metadata section above the script) for page numbers
        val headerWindow = lines.take(30)
        for (line in headerWindow) {
            val match = PAGE_KEYWORD_REGEX.find(line)
            if (match != null) {
                val parsed = parsePageSpec(match.groupValues[1])
                if (parsed.isNotEmpty()) return parsed
            }
        }

        // Pass 3: Fallback scan across the full response for explicit "PDF Pages: ..." / "পৃষ্ঠা: ..." lines
        for (line in lines.drop(30)) {
            val match = PAGE_KEYWORD_REGEX.find(line)
            if (match != null) {
                val parsed = parsePageSpec(match.groupValues[1])
                if (parsed.isNotEmpty()) return parsed
            }
        }

        return emptyList()
    }

    /**
     * Extracts ONLY [requestedPages] (1-based) from [sourcePdfUri] into a new compact PDF file
     * inside app cache and returns a FileProvider content:// URI ready for WebView auto-upload.
     */
    suspend fun extractPagesToTempPdf(
        context: Context,
        sourcePdfUri: Uri,
        requestedPages: List<Int>,
        videoNumber: Int
    ): ExtractedPdfPagesResult? = withContext(Dispatchers.IO) {
        val cleanRequested = requestedPages.filter { it >= 1 }.distinct().sorted().take(MAX_PAGES_PER_SLICE)
        if (cleanRequested.isEmpty()) return@withContext null

        val outDir = File(context.cacheDir, EXTRACTED_DIR_NAME).apply { mkdirs() }
        // Clean up older extracted PDFs so cache stays tiny
        outDir.listFiles()?.forEach { old ->
            if (old.isFile && System.currentTimeMillis() - old.lastModified() > 2 * 60 * 60 * 1000L) {
                old.delete()
            }
        }

        var tempCopyFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        try {
            // Try direct seekable descriptor first; fall back to copying stream into cache for non-seekable URIs
            pfd = try {
                context.contentResolver.openFileDescriptor(sourcePdfUri, "r")
            } catch (_: Exception) {
                null
            }

            if (pfd == null) {
                val copy = File(outDir, "source_work_${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(sourcePdfUri)?.use { input ->
                    FileOutputStream(copy).use { output ->
                        input.copyTo(output)
                    }
                } ?: return@withContext null
                tempCopyFile = copy
                pfd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val renderer = try {
                PdfRenderer(pfd)
            } catch (_: Exception) {
                // If direct PFD wasn't seekable, copy to local file and retry PdfRenderer
                pfd.close()
                pfd = null
                val copy = File(outDir, "source_work_${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(sourcePdfUri)?.use { input ->
                    FileOutputStream(copy).use { output ->
                        input.copyTo(output)
                    }
                } ?: return@withContext null
                tempCopyFile = copy
                pfd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
                PdfRenderer(pfd)
            }

            renderer.use { pdfRenderer ->
                val totalSourcePages = pdfRenderer.pageCount
                if (totalSourcePages <= 0) return@withContext null

                val validPages = cleanRequested.filter { it in 1..totalSourcePages }
                if (validPages.isEmpty()) return@withContext null

                val rangeSlug = formatPageList(validPages)
                    .replace(", ", "_")
                    .replace(",", "_")
                    .replace(" ", "")
                    .take(40)
                val outFileName = "video_${videoNumber}_pages_${rangeSlug}.pdf"
                val outFile = File(outDir, outFileName)
                if (outFile.exists()) outFile.delete()

                val outPdf = PdfDocument()
                val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

                try {
                    validPages.forEachIndexed { outIndex, oneBasedPage ->
                        pdfRenderer.openPage(oneBasedPage - 1).use { srcPage ->
                            val pageW = srcPage.width.coerceAtLeast(72)
                            val pageH = srcPage.height.coerceAtLeast(72)

                            // Render at crisp resolution (~2x, capped at MAX_RENDER_DIMENSION_PX)
                            val longestSide = max(pageW, pageH).toFloat()
                            val scale = (MAX_RENDER_DIMENSION_PX / longestSide).coerceIn(1.0f, 2.0f)
                            val bmpW = (pageW * scale).roundToInt().coerceAtLeast(72)
                            val bmpH = (pageH * scale).roundToInt().coerceAtLeast(72)

                            val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(bitmap).drawColor(Color.WHITE)
                                srcPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                                val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, outIndex + 1).create()
                                val outPage = outPdf.startPage(pageInfo)
                                outPage.canvas.drawColor(Color.WHITE)
                                outPage.canvas.drawBitmap(
                                    bitmap,
                                    null,
                                    Rect(0, 0, pageW, pageH),
                                    bitmapPaint
                                )
                                outPdf.finishPage(outPage)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }

                    FileOutputStream(outFile).use { fos ->
                        outPdf.writeTo(fos)
                        fos.flush()
                    }
                } finally {
                    outPdf.close()
                }

                if (!outFile.exists() || outFile.length() <= 0L) {
                    return@withContext null
                }

                val contentUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outFile
                )
                ExtractedPdfPagesResult(
                    file = outFile,
                    contentUri = contentUri,
                    displayName = outFileName,
                    includedPages = validPages,
                    totalSourcePages = totalSourcePages,
                    sizeBytes = outFile.length()
                )
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
            try {
                tempCopyFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Renders ONLY [requestedPages] (1-based) from [sourcePdfUri] into crisp JPEG images inside
     * app cache and returns FileProvider content:// URIs ready for Arena.ai image upload.
     */
    suspend fun extractPagesToTempImages(
        context: Context,
        sourcePdfUri: Uri,
        requestedPages: List<Int>,
        videoNumber: Int
    ): ExtractedPageImagesResult? = withContext(Dispatchers.IO) {
        val cleanRequested = requestedPages.filter { it >= 1 }.distinct().sorted().take(MAX_PAGES_PER_SLICE)
        if (cleanRequested.isEmpty()) return@withContext null

        val outDir = File(context.cacheDir, EXTRACTED_IMAGES_DIR_NAME).apply { mkdirs() }
        // Clean up older exported page images so cache stays lightweight
        outDir.listFiles()?.forEach { old ->
            if (old.isFile && System.currentTimeMillis() - old.lastModified() > 2 * 60 * 60 * 1000L) {
                old.delete()
            }
        }

        var tempCopyFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        try {
            pfd = try {
                context.contentResolver.openFileDescriptor(sourcePdfUri, "r")
            } catch (_: Exception) {
                null
            }

            if (pfd == null) {
                val copy = File(outDir, "source_work_${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(sourcePdfUri)?.use { input ->
                    FileOutputStream(copy).use { output ->
                        input.copyTo(output)
                    }
                } ?: return@withContext null
                tempCopyFile = copy
                pfd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val renderer = try {
                PdfRenderer(pfd)
            } catch (_: Exception) {
                pfd.close()
                pfd = null
                val copy = File(outDir, "source_work_${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(sourcePdfUri)?.use { input ->
                    FileOutputStream(copy).use { output ->
                        input.copyTo(output)
                    }
                } ?: return@withContext null
                tempCopyFile = copy
                pfd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
                PdfRenderer(pfd)
            }

            renderer.use { pdfRenderer ->
                val totalSourcePages = pdfRenderer.pageCount
                if (totalSourcePages <= 0) return@withContext null

                val validPages = cleanRequested.filter { it in 1..totalSourcePages }
                if (validPages.isEmpty()) return@withContext null

                val outFiles = mutableListOf<File>()
                val outUris = mutableListOf<Uri>()
                val outNames = mutableListOf<String>()
                var totalBytes = 0L

                val authority = "${context.packageName}.fileprovider"
                for (oneBasedPage in validPages) {
                    pdfRenderer.openPage(oneBasedPage - 1).use { srcPage ->
                        val pageW = srcPage.width.coerceAtLeast(72)
                        val pageH = srcPage.height.coerceAtLeast(72)

                        val longestSide = max(pageW, pageH).toFloat()
                        val scale = (MAX_RENDER_DIMENSION_PX / longestSide).coerceIn(1.0f, 2.2f)
                        val bmpW = (pageW * scale).roundToInt().coerceAtLeast(72)
                        val bmpH = (pageH * scale).roundToInt().coerceAtLeast(72)

                        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bitmap).drawColor(Color.WHITE)
                            srcPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                            val fileName = "video_${videoNumber}_page_${oneBasedPage}.jpg"
                            val imgFile = File(outDir, fileName)
                            if (imgFile.exists()) imgFile.delete()

                            FileOutputStream(imgFile).use { fos ->
                                bitmap.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, fos)
                                fos.flush()
                            }

                            if (imgFile.exists() && imgFile.length() > 0L) {
                                val contentUri = FileProvider.getUriForFile(context, authority, imgFile)
                                outFiles.add(imgFile)
                                outUris.add(contentUri)
                                outNames.add(fileName)
                                totalBytes += imgFile.length()
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }

                if (outUris.isEmpty()) return@withContext null

                ExtractedPageImagesResult(
                    files = outFiles,
                    contentUris = outUris,
                    displayNames = outNames,
                    includedPages = validPages,
                    totalSourcePages = totalSourcePages,
                    totalSizeBytes = totalBytes
                )
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
            try {
                tempCopyFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Persistent in-app folder storing JPG page images prepared for Arena.ai.
     * Covered by <files-path name="internal_files" path="." /> in file_paths.xml.
     */
    fun getPersistentArenaImagesDir(context: Context): File {
        return File(context.filesDir, PERSISTENT_ARENA_IMAGES_DIR_NAME).apply { mkdirs() }
    }

    /**
     * Loads all saved JPG/PNG images currently stored in the persistent Arena Page Images folder.
     */
    fun loadSavedArenaPageImages(context: Context): List<ArenaPageImageItem> {
        val dir = getPersistentArenaImagesDir(context)
        val authority = "${context.packageName}.fileprovider"
        val pageNumRegex = Regex("""page_(\d+)""")
        val files = dir.listFiles()?.filter {
            it.isFile && it.length() > 0L && (
                it.name.endsWith(".jpg", ignoreCase = true) ||
                    it.name.endsWith(".jpeg", ignoreCase = true) ||
                    it.name.endsWith(".png", ignoreCase = true) ||
                    it.name.endsWith(".webp", ignoreCase = true)
                )
        } ?: emptyList()

        return files
            .mapNotNull { file ->
                try {
                    val uri = FileProvider.getUriForFile(context, authority, file)
                    val pageNum = pageNumRegex.find(file.name)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    ArenaPageImageItem(
                        pageNumber = pageNum,
                        fileName = file.name,
                        filePath = file.absolutePath,
                        contentUri = uri.toString(),
                        sizeBytes = file.length()
                    )
                } catch (_: Exception) {
                    null
                }
            }
            .sortedWith(compareBy<ArenaPageImageItem>({ if (it.pageNumber > 0) 0 else 1 }, { it.pageNumber }, { it.fileName }))
    }

    /**
     * Renders ONLY [requestedPages] (1-based) from [sourcePdfUri] into crisp JPEG files saved
     * inside the persistent Arena Page Images folder (replacing previous auto-extracted PDF pages
     * while preserving any manually added images), and returns the full updated folder list.
     */
    suspend fun extractPagesToPersistentImages(
        context: Context,
        sourcePdfUri: Uri,
        requestedPages: List<Int>,
        videoNumber: Int
    ): List<ArenaPageImageItem> = withContext(Dispatchers.IO) {
        val cleanRequested = requestedPages.filter { it >= 1 }.distinct().sorted().take(MAX_PAGES_PER_SLICE)
        if (cleanRequested.isEmpty()) return@withContext loadSavedArenaPageImages(context)

        val outDir = getPersistentArenaImagesDir(context)
        var tempCopyFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        try {
            pfd = try {
                context.contentResolver.openFileDescriptor(sourcePdfUri, "r")
            } catch (_: Exception) {
                null
            }

            if (pfd == null) {
                val copy = File(context.cacheDir, "arena_src_work_${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(sourcePdfUri)?.use { input ->
                    FileOutputStream(copy).use { output ->
                        input.copyTo(output)
                    }
                } ?: return@withContext loadSavedArenaPageImages(context)
                tempCopyFile = copy
                pfd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val renderer = try {
                PdfRenderer(pfd)
            } catch (_: Exception) {
                pfd.close()
                pfd = null
                val copy = File(context.cacheDir, "arena_src_work_${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(sourcePdfUri)?.use { input ->
                    FileOutputStream(copy).use { output ->
                        input.copyTo(output)
                    }
                } ?: return@withContext loadSavedArenaPageImages(context)
                tempCopyFile = copy
                pfd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
                PdfRenderer(pfd)
            }

            renderer.use { pdfRenderer ->
                val totalSourcePages = pdfRenderer.pageCount
                if (totalSourcePages <= 0) return@withContext loadSavedArenaPageImages(context)

                val validPages = cleanRequested.filter { it in 1..totalSourcePages }
                if (validPages.isEmpty()) return@withContext loadSavedArenaPageImages(context)

                // Remove older auto-extracted PDF page images before writing fresh ones
                outDir.listFiles()?.forEach { existing ->
                    if (existing.isFile && existing.name.startsWith("video_") && existing.name.contains("_page_")) {
                        existing.delete()
                    }
                }

                for (oneBasedPage in validPages) {
                    pdfRenderer.openPage(oneBasedPage - 1).use { srcPage ->
                        val pageW = srcPage.width.coerceAtLeast(72)
                        val pageH = srcPage.height.coerceAtLeast(72)
                        val longestSide = max(pageW, pageH).toFloat()
                        val scale = (MAX_RENDER_DIMENSION_PX / longestSide).coerceIn(1.0f, 2.2f)
                        val bmpW = (pageW * scale).roundToInt().coerceAtLeast(72)
                        val bmpH = (pageH * scale).roundToInt().coerceAtLeast(72)

                        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bitmap).drawColor(Color.WHITE)
                            srcPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                            val paddedPage = oneBasedPage.toString().padStart(3, '0')
                            val fileName = "video_${videoNumber}_page_${paddedPage}.jpg"
                            val imgFile = File(outDir, fileName)
                            if (imgFile.exists()) imgFile.delete()

                            FileOutputStream(imgFile).use { fos ->
                                bitmap.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, fos)
                                fos.flush()
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
            loadSavedArenaPageImages(context)
        } catch (_: Exception) {
            loadSavedArenaPageImages(context)
        } finally {
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
            try {
                tempCopyFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Imports user-selected gallery images into the persistent Arena Page Images folder as compressed JPEGs.
     */
    suspend fun importManualImagesToArenaFolder(
        context: Context,
        imageUris: List<Uri>
    ): List<ArenaPageImageItem> = withContext(Dispatchers.IO) {
        val outDir = getPersistentArenaImagesDir(context)
        for ((idx, uri) in imageUris.withIndex()) {
            try {
                val decoded = context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input)
                } ?: continue
                try {
                    val fileName = "manual_${System.currentTimeMillis()}_${idx + 1}.jpg"
                    val outFile = File(outDir, fileName)
                    FileOutputStream(outFile).use { fos ->
                        decoded.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, fos)
                        fos.flush()
                    }
                } finally {
                    decoded.recycle()
                }
            } catch (_: Exception) {
            }
        }
        loadSavedArenaPageImages(context)
    }

    fun deleteArenaPageImage(context: Context, filePath: String): List<ArenaPageImageItem> {
        try {
            val target = File(filePath)
            val dir = getPersistentArenaImagesDir(context)
            if (target.exists() && target.canonicalPath.startsWith(dir.canonicalPath)) {
                target.delete()
            }
        } catch (_: Exception) {
        }
        return loadSavedArenaPageImages(context)
    }

    fun clearArenaPageImagesFolder(context: Context): List<ArenaPageImageItem> {
        try {
            val dir = getPersistentArenaImagesDir(context)
            dir.listFiles()?.forEach { if (it.isFile) it.delete() }
        } catch (_: Exception) {
        }
        return emptyList()
    }

    /**
     * Encodes saved Arena Page Images into a JSON array string [{name, mime, base64}] for
     * Engine 1 direct JS DataTransfer / ClipboardEvent('paste') / DragEvent('drop') upload.
     */
    suspend fun buildBase64JsonForArenaImages(items: List<ArenaPageImageItem>): String? = withContext(Dispatchers.IO) {
        try {
            val arr = JSONArray()
            for (item in items) {
                val file = File(item.filePath)
                if (!file.exists() || file.length() <= 0L) continue
                val bytes = file.readBytes()
                if (bytes.isEmpty()) continue
                val mime = when {
                    item.fileName.endsWith(".png", ignoreCase = true) -> "image/png"
                    item.fileName.endsWith(".webp", ignoreCase = true) -> "image/webp"
                    else -> "image/jpeg"
                }
                val obj = JSONObject().apply {
                    put("name", item.fileName)
                    put("mime", mime)
                    put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
                arr.put(obj)
            }
            if (arr.length() == 0) null else arr.toString()
        } catch (_: Exception) {
            null
        }
    }
}

