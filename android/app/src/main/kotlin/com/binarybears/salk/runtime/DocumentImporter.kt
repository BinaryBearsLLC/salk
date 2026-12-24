package com.binarybears.salk.runtime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale

/** Result of locally extracting text and metadata from a PDF, Markdown, text, or `.salkpack` document. */
data class ImportedDocument(
    val title: String,
    val description: String,
    val sourceType: String,
    val rawText: String,
    val sizeBytes: Long,
)

/** User-facing exception thrown when a document cannot be imported or contains no selectable text. */
class DocumentImportException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * 100% offline document text extractor for Android `Uri`, `File`, and `InputStream` sources.
 *
 * Uses Apache-2.0 `pdfbox-android` to extract text page-by-page from PDFs (inserting `[Page N]`
 * markers for `KnowledgeChunker`), parses structured `.salkpack` / `.json` bundles, and reads
 * UTF-8 `.md` and `.txt` files with strict size and page safety bounds.
 */
class DocumentImporter(
    context: Context,
) {
    private val appContext: Context = context.applicationContext
    private val json = Json {
        ignoreUnknownKeys = true
    }

    /** Extracts clean text and metadata from an Android SAF [uri]. */
    fun importUri(uri: Uri): ImportedDocument {
        val resolver = appContext.contentResolver
        var displayName: String? = null
        var knownSizeBytes: Long? = null

        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        val size = cursor.getLong(sizeIdx)
                        if (size >= 0L) knownSizeBytes = size
                    }
                }
            }
        }

        if (knownSizeBytes != null && knownSizeBytes!! > MAX_FILE_SIZE_BYTES) {
            throw DocumentImportException(FILE_TOO_LARGE_MESSAGE)
        }

        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
        val fallbackName = displayName ?: uri.lastPathSegment?.substringAfterLast('/')
        val stream = resolver.openInputStream(uri)
            ?: throw DocumentImportException("Could not open the selected file.")

        return stream.use { input ->
            importStream(
                inputStream = input,
                displayName = fallbackName,
                mimeType = mimeType,
                knownSizeBytes = knownSizeBytes,
            )
        }
    }

    /** Extracts clean text and metadata from a local [file]. */
    fun importFile(file: File): ImportedDocument {
        if (!file.exists() || !file.isFile) {
            throw DocumentImportException("The selected file could not be found.")
        }
        val size = file.length()
        if (size > MAX_FILE_SIZE_BYTES) {
            throw DocumentImportException(FILE_TOO_LARGE_MESSAGE)
        }
        return file.inputStream().use { input ->
            importStream(
                inputStream = input,
                displayName = file.name,
                mimeType = null,
                knownSizeBytes = size,
            )
        }
    }

    /** Extracts clean text and metadata from a raw [inputStream] with optional filename and MIME hints. */
    fun importStream(
        inputStream: InputStream,
        displayName: String? = null,
        mimeType: String? = null,
        knownSizeBytes: Long? = null,
    ): ImportedDocument {
        if (knownSizeBytes != null && knownSizeBytes > MAX_FILE_SIZE_BYTES) {
            throw DocumentImportException(FILE_TOO_LARGE_MESSAGE)
        }

        val bytes = readBoundedBytes(inputStream, MAX_FILE_SIZE_BYTES)
        if (bytes.isEmpty()) {
            throw DocumentImportException(EMPTY_DOCUMENT_MESSAGE)
        }

        val sourceType = detectSourceType(
            displayName = displayName,
            mimeType = mimeType,
            bytes = bytes,
        )
        val inferredTitle = inferTitle(displayName)
        val sizeBytes = maxOf(bytes.size.toLong(), knownSizeBytes ?: 0L)

        return when (sourceType) {
            SOURCE_TYPE_PDF -> extractPdf(bytes, inferredTitle, sizeBytes)
            SOURCE_TYPE_SALKPACK -> extractSalkPack(bytes, inferredTitle, sizeBytes)
            SOURCE_TYPE_MARKDOWN -> extractPlainText(bytes, inferredTitle, SOURCE_TYPE_MARKDOWN, sizeBytes)
            else -> extractPlainText(bytes, inferredTitle, SOURCE_TYPE_TXT, sizeBytes)
        }
    }

    private fun extractPdf(
        bytes: ByteArray,
        inferredTitle: String,
        sizeBytes: Long,
    ): ImportedDocument {
        ensurePdfBoxInitialized()

        val document = try {
            PDDocument.load(ByteArrayInputStream(bytes))
        } catch (e: InvalidPasswordException) {
            throw DocumentImportException(EMPTY_OR_PROTECTED_PDF_MESSAGE, e)
        } catch (e: Exception) {
            throw DocumentImportException(
                "Could not read this PDF file. Please verify it is a valid, uncorrupted PDF.",
                e,
            )
        }

        return document.use { pdf ->
            val pageCount = pdf.numberOfPages
            if (pageCount <= 0) {
                throw DocumentImportException(EMPTY_OR_PROTECTED_PDF_MESSAGE)
            }
            if (pageCount > MAX_PDF_PAGES) {
                throw DocumentImportException(
                    "This PDF has $pageCount pages, which exceeds the $MAX_PDF_PAGES-page on-device limit.",
                )
            }

            val stripper = PDFTextStripper().apply {
                sortByPosition = true
            }
            val builder = StringBuilder()
            var extractedPages = 0

            for (page in 1..pageCount) {
                stripper.startPage = page
                stripper.endPage = page
                val rawPageText = try {
                    stripper.getText(pdf)
                } catch (e: InvalidPasswordException) {
                    throw DocumentImportException(EMPTY_OR_PROTECTED_PDF_MESSAGE, e)
                }
                val cleaned = cleanExtractedText(rawPageText)
                if (cleaned.isNotEmpty()) {
                    if (builder.isNotEmpty()) builder.append("\n\n")
                    builder.append("[Page ").append(page).append("]\n")
                    builder.append(cleaned)
                    extractedPages += 1
                }
            }

            val fullText = builder.toString().trim()
            if (extractedPages == 0 || fullText.isBlank()) {
                throw DocumentImportException(EMPTY_OR_PROTECTED_PDF_MESSAGE)
            }

            val metadataTitle = pdf.documentInformation?.title
                ?.trim()
                ?.takeIf { isUsefulPdfTitle(it) }
            val metadataSubject = pdf.documentInformation?.subject
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                .orEmpty()

            ImportedDocument(
                title = metadataTitle ?: inferredTitle,
                description = metadataSubject,
                sourceType = SOURCE_TYPE_PDF,
                rawText = fullText,
                sizeBytes = sizeBytes,
            )
        }
    }

    private fun extractSalkPack(
        bytes: ByteArray,
        inferredTitle: String,
        sizeBytes: Long,
    ): ImportedDocument {
        val rawUtf8 = decodeUtf8(bytes)
        val parsed = runCatching { json.decodeFromString(SalkPackPayload.serializer(), rawUtf8) }.getOrNull()

        if (parsed != null && parsed.sections.isNotEmpty()) {
            val formattedSections = parsed.sections.mapNotNull { section ->
                val content = cleanExtractedText(section.content)
                if (content.isEmpty()) return@mapNotNull null
                val heading = section.heading.trim().replace(Regex("\\s+"), " ")
                if (heading.isNotEmpty()) {
                    "# $heading\n\n$content"
                } else {
                    content
                }
            }
            if (formattedSections.isNotEmpty()) {
                val resolvedTitle = parsed.title.trim().ifEmpty { inferredTitle }
                return ImportedDocument(
                    title = resolvedTitle,
                    description = parsed.description.trim(),
                    sourceType = SOURCE_TYPE_SALKPACK,
                    rawText = formattedSections.joinToString("\n\n"),
                    sizeBytes = sizeBytes,
                )
            }
        }

        val cleanedFallback = cleanExtractedText(rawUtf8)
        if (cleanedFallback.isEmpty()) {
            throw DocumentImportException(EMPTY_DOCUMENT_MESSAGE)
        }
        return ImportedDocument(
            title = inferredTitle,
            description = "",
            sourceType = SOURCE_TYPE_SALKPACK,
            rawText = cleanedFallback,
            sizeBytes = sizeBytes,
        )
    }

    private fun extractPlainText(
        bytes: ByteArray,
        inferredTitle: String,
        sourceType: String,
        sizeBytes: Long,
    ): ImportedDocument {
        val cleaned = cleanExtractedText(decodeUtf8(bytes))
        if (cleaned.isEmpty()) {
            throw DocumentImportException(EMPTY_DOCUMENT_MESSAGE)
        }
        return ImportedDocument(
            title = inferredTitle,
            description = "",
            sourceType = sourceType,
            rawText = cleaned,
            sizeBytes = sizeBytes,
        )
    }

    private fun ensurePdfBoxInitialized() {
        if (pdfBoxInitialized) return
        synchronized(pdfBoxInitLock) {
            if (!pdfBoxInitialized) {
                PDFBoxResourceLoader.init(appContext)
                pdfBoxInitialized = true
            }
        }
    }

    private fun readBoundedBytes(inputStream: InputStream, maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var totalRead = 0L
        while (true) {
            val read = inputStream.read(buffer)
            if (read <= 0) break
            totalRead += read
            if (totalRead > maxBytes) {
                throw DocumentImportException(FILE_TOO_LARGE_MESSAGE)
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun detectSourceType(
        displayName: String?,
        mimeType: String?,
        bytes: ByteArray,
    ): String {
        val extension = displayName
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase(Locale.ROOT)
            ?.trim()
            .orEmpty()

        when (extension) {
            "pdf" -> return SOURCE_TYPE_PDF
            "md", "markdown" -> return SOURCE_TYPE_MARKDOWN
            "salkpack", "json" -> return SOURCE_TYPE_SALKPACK
            "txt", "text" -> return SOURCE_TYPE_TXT
        }

        val normalizedMime = mimeType?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim().orEmpty()
        when (normalizedMime) {
            "application/pdf" -> return SOURCE_TYPE_PDF
            "text/markdown", "text/x-markdown" -> return SOURCE_TYPE_MARKDOWN
            "application/json", "text/json" -> return SOURCE_TYPE_SALKPACK
            "text/plain" -> return SOURCE_TYPE_TXT
        }

        if (hasPdfMagicHeader(bytes)) {
            return SOURCE_TYPE_PDF
        }

        return SOURCE_TYPE_TXT
    }

    private fun hasPdfMagicHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        return bytes[0] == '%'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[4] == '-'.code.toByte()
    }

    private fun decodeUtf8(bytes: ByteArray): String {
        val decoded = bytes.toString(Charsets.UTF_8)
        return decoded.removePrefix("\uFEFF")
    }

    private fun cleanExtractedText(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace("\u0000", "")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun inferTitle(displayName: String?): String {
        val rawName = displayName?.substringAfterLast('/')?.trim().orEmpty()
        if (rawName.isEmpty()) return DEFAULT_TITLE

        val withoutExtension = rawName.substringBeforeLast('.', missingDelimiterValue = rawName)
            .ifBlank { rawName }
        val spaced = withoutExtension
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()

        if (spaced.isEmpty()) return DEFAULT_TITLE

        val hasUppercase = spaced.any { it.isUpperCase() }
        return if (hasUppercase) {
            spaced
        } else {
            spaced.split(' ').joinToString(" ") { word ->
                word.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) }
            }
        }
    }

    private fun isUsefulPdfTitle(title: String): Boolean {
        val normalized = title.trim()
        if (normalized.length < 2 || normalized.length > 120) return false
        val lower = normalized.lowercase(Locale.ROOT)
        if (lower == "untitled" || lower == "document" || lower.startsWith("microsoft word")) return false
        if (lower.endsWith(".pdf") || lower.endsWith(".doc") || lower.endsWith(".docx")) return false
        return true
    }

    @Serializable
    private data class SalkPackPayload(
        val title: String = "",
        val description: String = "",
        val sections: List<SalkPackSection> = emptyList(),
    )

    @Serializable
    private data class SalkPackSection(
        val heading: String = "",
        val content: String = "",
    )

    companion object {
        const val SOURCE_TYPE_PDF = "pdf"
        const val SOURCE_TYPE_MARKDOWN = "md"
        const val SOURCE_TYPE_TXT = "txt"
        const val SOURCE_TYPE_SALKPACK = "salkpack"

        const val MAX_FILE_SIZE_BYTES: Long = 50L * 1024L * 1024L
        const val MAX_PDF_PAGES: Int = 1500

        const val DEFAULT_TITLE = "Untitled Manual"
        const val EMPTY_OR_PROTECTED_PDF_MESSAGE =
            "This PDF appears to be scanned/image-only or password-protected and has no selectable text."
        const val EMPTY_DOCUMENT_MESSAGE =
            "This document has no readable text."
        const val FILE_TOO_LARGE_MESSAGE =
            "This file exceeds the 50 MB on-device import limit."

        private val pdfBoxInitLock = Any()

        @Volatile
        private var pdfBoxInitialized = false
    }
}
