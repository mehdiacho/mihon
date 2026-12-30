package tachiyomi.source.local

import android.content.Context
import android.graphics.Bitmap
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import logcat.LogPriority
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import mihon.core.ebook.EbookClassification
import mihon.core.ebook.EbookException
import mihon.core.ebook.EbookFormat
import mihon.core.ebook.EbookLimits
import mihon.core.ebook.EbookParser
import mihon.core.ebook.EpubParser
import mihon.core.ebook.PdfPageRenderer
import mihon.core.ebook.PdfParser
import nl.adaptivity.xmlutil.core.AndroidXmlReader
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.copyFromComicInfo
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.core.metadata.tachiyomi.MangaDetails
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.source.local.filter.OrderBy
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.metadata.fillMetadata
import uy.kohesive.injekt.injectLazy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.days
import tachiyomi.domain.source.model.Source as DomainSource

@Inject
@SingleIn(AppScope::class)
class LocalSource(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val coverManager: LocalCoverManager,
) : Source, UnmeteredSource {

    private val json: Json by injectLazy()
    private val xml: XML by injectLazy()

    @Suppress("PrivatePropertyName")
    private val PopularFilters = FilterList(OrderBy.Popular(context))

    @Suppress("PrivatePropertyName")
    private val LatestFilters = FilterList(OrderBy.Latest(context))

    override val name: String = context.stringResource(MR.strings.local_source)

    override val id: Long = ID

    override val lang: String = "other"

    override fun toString() = name

    override val supportsLatest: Boolean = true

    // Browse related
    override suspend fun getPopularManga(page: Int) = getSearchManga(page, "", PopularFilters)

    override suspend fun getLatestUpdates(page: Int) = getSearchManga(page, "", LatestFilters)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withContext(
        Dispatchers.IO,
    ) {
        val lastModifiedLimit = if (filters === LatestFilters) {
            System.currentTimeMillis() - LATEST_THRESHOLD
        } else {
            0L
        }

        var localEntries = fileSystem.getFilesInBaseDirectory()
            .filter {
                val name = it.name.orEmpty()
                !name.startsWith('.') && (it.isDirectory || fileSystem.isSupportedEbookFile(name))
            }
            .distinctBy { it.name }
            .filter {
                val name = it.name.orEmpty()
                if (lastModifiedLimit == 0L && query.isBlank()) {
                    true
                } else if (lastModifiedLimit == 0L) {
                    name.contains(query, ignoreCase = true)
                } else {
                    it.lastModified() >= lastModifiedLimit
                }
            }

        filters.forEach { filter ->
            when (filter) {
                is OrderBy.Popular -> {
                    localEntries = if (filter.state!!.ascending) {
                        localEntries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { displayTitle(it) })
                    } else {
                        localEntries.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { displayTitle(it) })
                    }
                }
                is OrderBy.Latest -> {
                    localEntries = if (filter.state!!.ascending) {
                        localEntries.sortedBy(UniFile::lastModified)
                    } else {
                        localEntries.sortedByDescending(UniFile::lastModified)
                    }
                }
                else -> {
                    /* Do nothing */
                }
            }
        }

        val mangas = localEntries
            .map { entry ->
                async {
                    val entryName = entry.name.orEmpty()
                    SManga.create().apply {
                        url = entryName
                        title = displayTitle(entry)

                        // Try to find the cover
                        coverManager.find(entryName)?.let {
                            thumbnail_url = it.safeUriString()
                        }

                        if (entry.isFile) {
                            val format = EbookFormat.fromExtension(entryName)
                            if (format != null && format != EbookFormat.EPUB) {
                                memo = withEbookMemo(memo, "ebook", format.extension)
                            } else if (format == EbookFormat.EPUB) {
                                val classification = runCatching { classifyEpubSafe(entry) }.getOrNull()
                                if (classification == EbookClassification.EBOOK) {
                                    memo = withEbookMemo(memo, "ebook", "epub")
                                }
                            }
                        }
                    }
                }
            }
            .awaitAll()

        MangasPage(mangas, false)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = supervisorScope {
        val asyncManga = if (fetchDetails) async { getMangaDetails(manga) } else null
        val asyncChapters = if (fetchChapters) async { getChapterList(manga) } else null
        SMangaUpdate(asyncManga?.await() ?: manga, asyncChapters?.await() ?: chapters)
    }

    // Manga details related
    private suspend fun getMangaDetails(manga: SManga): SManga = withContext(Dispatchers.IO) {
        coverManager.find(manga.url)?.let {
            manga.thumbnail_url = it.safeUriString()
        }

        val singleBookFile = fileSystem.getSingleBookFile(manga.url)
        if (singleBookFile != null) {
            try {
                // Single-file books have no directory; skip .noxml writes and synthesize metadata directly.
                populateFromEbookFile(singleBookFile, manga, chapter = null)
            } catch (e: DrmProtectedBookException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Error reading single-file ebook metadata for ${manga.title}" }
            }
            return@withContext manga
        }

        // Augment manga details based on metadata files
        try {
            val mangaDir = fileSystem.getMangaDirectory(manga.url) ?: error("${manga.url} is not a valid directory")
            val mangaDirFiles = mangaDir.listFiles().orEmpty()

            val comicInfoFile = mangaDirFiles
                .firstOrNull { it.name == COMIC_INFO_FILE }
            val noXmlFile = mangaDirFiles
                .firstOrNull { it.name == ".noxml" }
            val legacyJsonDetailsFile = mangaDirFiles
                .firstOrNull { it.extension == "json" }

            when {
                // Top level ComicInfo.xml
                comicInfoFile != null -> {
                    noXmlFile?.delete()
                    setMangaDetailsFromComicInfoFile(comicInfoFile.openInputStream(), manga)
                }

                // Old custom JSON format
                // TODO: remove support for this entirely after a while
                legacyJsonDetailsFile != null -> {
                    json.decodeFromStream<MangaDetails>(legacyJsonDetailsFile.openInputStream()).run {
                        title?.let { manga.title = it }
                        author?.let { manga.author = it }
                        artist?.let { manga.artist = it }
                        description?.let { manga.description = it }
                        genre?.let { manga.genre = it.joinToString() }
                        status?.let { manga.status = it }
                    }
                    // Replace with ComicInfo.xml file
                    val comicInfo = manga.getComicInfo()
                    mangaDir
                        .createFile(COMIC_INFO_FILE)
                        ?.openOutputStream()
                        ?.use {
                            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
                            it.write(comicInfoString.toByteArray())
                            legacyJsonDetailsFile.delete()
                        }
                }

                // Copy ComicInfo.xml from chapter archive to top level if found
                noXmlFile == null -> {
                    val chapterArchives = mangaDirFiles.filter {
                        Archive.isSupported(it) && !fileSystem.isSupportedEbookFile(it.name)
                    }

                    val copiedFile = copyComicInfoFileFromChapters(chapterArchives, mangaDir)
                    if (copiedFile != null) {
                        setMangaDetailsFromComicInfoFile(copiedFile.openInputStream(), manga)
                    } else {
                        val ebookFiles = mangaDirFiles.filter {
                            it.isFile && fileSystem.isSupportedEbookFile(it.name)
                        }
                        if (ebookFiles.isNotEmpty()) {
                            populateFromEbookFile(ebookFiles.first(), manga, chapter = null)
                        } else {
                            // Avoid re-scanning
                            mangaDir.createFile(".noxml")
                        }
                    }
                }
            }
        } catch (e: DrmProtectedBookException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error setting manga details from local metadata for ${manga.title}" }
        }

        return@withContext manga
    }

    private fun <T> getComicInfoForChapter(chapter: UniFile, block: (InputStream) -> T): T? {
        return if (chapter.isDirectory) {
            chapter.findFile(COMIC_INFO_FILE)?.openInputStream()?.use(block)
        } else {
            chapter.archiveReader(context).use { reader ->
                reader.getInputStream(COMIC_INFO_FILE)?.use(block)
            }
        }
    }

    private fun copyComicInfoFileFromChapters(chapterArchives: List<UniFile>, folder: UniFile): UniFile? {
        for (chapter in chapterArchives) {
            val file = getComicInfoForChapter(chapter) f@{ stream ->
                return@f copyComicInfoFile(stream, folder)
            }
            if (file != null) return file
        }
        return null
    }

    private fun copyComicInfoFile(comicInfoFileStream: InputStream, folder: UniFile): UniFile? {
        return folder.createFile(COMIC_INFO_FILE)?.apply {
            openOutputStream().use { outputStream ->
                comicInfoFileStream.use { it.copyTo(outputStream) }
            }
        }
    }

    private fun parseComicInfo(stream: InputStream): ComicInfo {
        return AndroidXmlReader(stream, StandardCharsets.UTF_8.name()).use {
            xml.decodeFromReader<ComicInfo>(it)
        }
    }

    private fun setMangaDetailsFromComicInfoFile(stream: InputStream, manga: SManga) {
        manga.copyFromComicInfo(parseComicInfo(stream))
    }

    private fun setChapterDetailsFromComicInfoFile(stream: InputStream, chapter: SChapter) {
        val comicInfo = parseComicInfo(stream)

        comicInfo.title?.let { chapter.name = it.value }
        comicInfo.number?.value?.toFloatOrNull()?.let { chapter.chapter_number = it }
        comicInfo.translator?.let { chapter.scanlator = it.value }

        // only bother with partial dates if the year is not null, abandon date parsing otherwise
        val year = comicInfo.year?.value?.takeIf { it > 0 }?.toString()?.padStart(4, '0') ?: return
        val month = (comicInfo.month?.value?.coerceIn(1, 12) ?: 1).toString().padStart(2, '0')
        val day = (comicInfo.day?.value?.coerceIn(1, 31) ?: 1).toString().padStart(2, '0')

        val dateInstant = try {
            LocalDate.parse("$year-$month-$day").atStartOfDayIn(TimeZone.currentSystemDefault())
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
        dateInstant?.let { chapter.date_upload = it.toEpochMilliseconds() }
    }

    // Chapters
    private suspend fun getChapterList(manga: SManga): List<SChapter> = withContext(Dispatchers.IO) {
        val singleBookFile = fileSystem.getSingleBookFile(manga.url)
        if (singleBookFile != null) {
            val fileName = singleBookFile.name.orEmpty()
            val chapter = SChapter.create().apply {
                url = fileName
                name = fileSystem.stripEbookExtension(fileName)
                date_upload = singleBookFile.lastModified()
                chapter_number = 1f
                try {
                    populateFromEbookFile(singleBookFile, manga, this)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DrmProtectedBookException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to read metadata for $fileName" }
                }
            }
            return@withContext listOf(chapter)
        }

        val chapters = fileSystem.getFilesInMangaDirectory(manga.url)
            // Only keep supported formats
            .filterNot { it.name.orEmpty().startsWith('.') }
            .filter {
                it.isDirectory || Archive.isSupported(it) || fileSystem.isSupportedEbookFile(it.name)
            }
            .map { chapterFile ->
                val isEbook = chapterFile.isFile && fileSystem.isSupportedEbookFile(chapterFile.name)
                SChapter.create().apply {
                    url = "${manga.url}/${chapterFile.name}"
                    name = when {
                        chapterFile.isDirectory -> chapterFile.name
                        isEbook -> fileSystem.stripEbookExtension(chapterFile.name.orEmpty())
                        else -> chapterFile.nameWithoutExtension
                    }.orEmpty()
                    date_upload = chapterFile.lastModified()
                    chapter_number = ChapterRecognition
                        .parseChapterNumber(manga.title, this.name, this.chapter_number.toDouble())
                        .toFloat()

                    try {
                        if (isEbook) {
                            populateFromEbookFile(chapterFile, manga, this)
                        } else {
                            getComicInfoForChapter(chapterFile) { stream ->
                                setChapterDetailsFromComicInfoFile(stream, this)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: DrmProtectedBookException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Failed to read metadata for ${chapterFile.name}" }
                    }
                }
            }
            .sortedWith { c1, c2 ->
                c2.name.compareToCaseInsensitiveNaturalOrder(c1.name)
            }

        // Copy the cover from the first chapter found if not available
        if (manga.thumbnail_url.isNullOrBlank()) {
            chapters.lastOrNull()?.let { chapter ->
                updateCover(chapter, manga)
            }
        }

        chapters
    }

    // Filters
    override fun getFilterList() = FilterList(OrderBy.Popular(context))

    // Unused stuff
    override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException("Unused")

    fun resolveChapterFile(chapter: SChapter): UniFile? = fileSystem.resolveChapterFile(chapter.url)

    fun getEbookFormat(chapter: SChapter): EbookFormat? =
        resolveChapterFile(chapter)?.name?.let(EbookFormat::fromExtension)

    fun getFormat(chapter: SChapter): Format {
        try {
            val file = fileSystem.resolveChapterFile(chapter.url)
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
            if (file.isFile && fileSystem.isSupportedEbookFile(file.name) &&
                !file.extension.equals("epub", ignoreCase = true)
            ) {
                throw Format.UnknownFormatException()
            }
            return Format.valueOf(file)
        } catch (_: Format.UnknownFormatException) {
            throw Exception(context.stringResource(MR.strings.local_invalid_format))
        } catch (e: Exception) {
            throw e
        }
    }

    private fun updateCover(chapter: SChapter, manga: SManga): UniFile? {
        return try {
            val file = resolveChapterFile(chapter) ?: return null
            val ebookFormat = if (file.isFile) EbookFormat.fromExtension(file.name.orEmpty()) else null
            if (ebookFormat != null) {
                extractEbookCover(file, ebookFormat, manga)?.let { return it }
                if (ebookFormat != EbookFormat.EPUB) return null
            }

            when (val format = getFormat(chapter)) {
                is Format.Directory -> {
                    val entry = format.file.listFiles()
                        ?.sortedWith { f1, f2 ->
                            f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(
                                f2.name.orEmpty(),
                            )
                        }
                        ?.find {
                            !it.isDirectory && ImageUtil.isImage(it.name) { it.openInputStream() }
                        }

                    entry?.let { coverManager.update(manga, it.openInputStream()) }
                }
                is Format.Archive -> {
                    format.file.archiveReader(context).use { reader ->
                        val entry = reader.useEntries { entries ->
                            entries
                                .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                                .find { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                        }

                        entry?.let { coverManager.update(manga, reader.getInputStream(it.name)!!) }
                    }
                }
                is Format.Epub -> {
                    format.file.epubReader(context).use { epub ->
                        val entry = epub.getImagesFromPages().firstOrNull()

                        entry?.let { coverManager.update(manga, epub.getInputStream(it)!!) }
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error updating cover for ${manga.title}" }
            null
        }
    }

    private fun populateFromEbookFile(
        file: UniFile,
        manga: SManga,
        chapter: SChapter?,
    ) {
        val fileName = file.name.orEmpty()
        val format = EbookFormat.fromExtension(fileName) ?: return
        val stem = fileSystem.stripEbookExtension(fileName)
        if (format == EbookFormat.PDF) {
            runCatching { PdfParser.init(context) }
        }
        val bytes = readBoundedBookBytes(file)
        val doc = try {
            EbookParser.parse(bytes, format, fallbackTitle = stem)
        } catch (e: EbookException.DrmProtectedException) {
            throw DrmProtectedBookException(e)
        }

        val classification = if (format == EbookFormat.EPUB) {
            EpubParser.classifyDocument(doc)
        } else {
            EbookClassification.EBOOK
        }

        if (classification == EbookClassification.EBOOK) {
            manga.memo = withEbookMemo(manga.memo, "ebook", format.extension, preserveExistingOverride = true)
        } else {
            manga.memo = withEbookMemo(manga.memo, "manga", null, preserveExistingOverride = true)
        }

        val meta = doc.metadata
        if (!meta.title.isNullOrBlank()) {
            if (manga.title.isBlank() || manga.title == fileName || manga.title == stem) {
                manga.title = meta.title!!
            }
        }
        if (!meta.author.isNullOrBlank() && manga.author.isNullOrBlank()) {
            manga.author = meta.author
        }
        if (!meta.description.isNullOrBlank() && manga.description.isNullOrBlank()) {
            manga.description = meta.description
        }
        if (meta.subjects.isNotEmpty() && manga.genre.isNullOrBlank()) {
            manga.genre = meta.subjects.joinToString()
        }

        if (chapter != null) {
            if (classification == EbookClassification.MANGA && format == EbookFormat.EPUB) {
                file.epubReader(context).use { epub ->
                    epub.fillMetadata(manga, chapter)
                }
            } else {
                if (!meta.title.isNullOrBlank() && ('/' !in chapter.url || chapter.name == stem)) {
                    chapter.name = meta.title!!
                }
                if (!meta.author.isNullOrBlank() && chapter.scanlator.isNullOrBlank()) {
                    chapter.scanlator = meta.author
                }
            }
        }

        if (manga.thumbnail_url.isNullOrBlank() && coverManager.find(manga.url) == null) {
            extractEbookCoverFromParsed(file, format, meta.coverBytes, manga)
        }
    }

    private fun extractEbookCover(file: UniFile, format: EbookFormat, manga: SManga): UniFile? {
        if (format == EbookFormat.PDF) {
            runCatching { PdfParser.init(context) }
        }
        val bytes = readBoundedBookBytes(file)
        val stem = fileSystem.stripEbookExtension(file.name.orEmpty())
        val doc = try {
            EbookParser.parse(bytes, format, fallbackTitle = stem)
        } catch (e: EbookException.DrmProtectedException) {
            throw DrmProtectedBookException(e)
        }
        return extractEbookCoverFromParsed(file, format, doc.metadata.coverBytes, manga)
    }

    private fun extractEbookCoverFromParsed(
        file: UniFile,
        format: EbookFormat,
        coverBytes: ByteArray?,
        manga: SManga,
    ): UniFile? {
        if (coverBytes != null && coverBytes.isNotEmpty()) {
            return coverManager.update(manga, ByteArrayInputStream(coverBytes))
        }
        if (format == EbookFormat.PDF) {
            val thumbBytes = runCatching { renderPdfPageZeroThumbnail(file) }
                .onFailure { err ->
                    if (err is EbookException.DrmProtectedException || err is DrmProtectedBookException) {
                        throw DrmProtectedBookException(err)
                    }
                    logcat(LogPriority.WARN, err) { "Failed to render PDF cover thumbnail for ${file.name}" }
                }
                .getOrNull()
            if (thumbBytes != null && thumbBytes.isNotEmpty()) {
                return coverManager.update(manga, ByteArrayInputStream(thumbBytes))
            }
        }
        return null
    }

    private fun renderPdfPageZeroThumbnail(file: UniFile): ByteArray? {
        var tempFile: File? = null
        val localFile = if (file.uri.scheme == "file" && !file.uri.path.isNullOrEmpty()) {
            File(file.uri.path!!)
        } else {
            val tmp = File.createTempFile("mihon_pdf_cover_", ".pdf", context.cacheDir)
            tempFile = tmp
            file.openInputStream().use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            tmp
        }
        return try {
            PdfPageRenderer(localFile).use { renderer ->
                if (renderer.pageCount <= 0) return null
                val bitmap = kotlinx.coroutines.runBlocking {
                    renderer.renderPage(0, PDF_COVER_WIDTH_PX)
                }
                try {
                    val out = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    out.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            tempFile?.delete()
        }
    }

    private fun classifyEpubSafe(file: UniFile): EbookClassification {
        val bytes = readBoundedBookBytes(file)
        return EbookParser.classifyEpub(bytes)
    }

    private fun readBoundedBookBytes(file: UniFile): ByteArray {
        val len = file.length()
        if (len > EbookLimits.MAX_BOOK_BYTES) {
            throw EbookException.TooLargeException(
                "Book file exceeds maximum allowed size ($len > ${EbookLimits.MAX_BOOK_BYTES})",
            )
        }
        return file.openInputStream().use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > EbookLimits.MAX_BOOK_BYTES) {
                    throw EbookException.TooLargeException(
                        "Book file exceeds maximum allowed size ($total > ${EbookLimits.MAX_BOOK_BYTES})",
                    )
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    private fun displayTitle(entry: UniFile): String {
        val raw = entry.name.orEmpty()
        return if (entry.isFile && fileSystem.isSupportedEbookFile(raw)) {
            fileSystem.stripEbookExtension(raw)
        } else {
            raw
        }
    }

    private fun withEbookMemo(
        existing: JsonObject,
        mediaType: String,
        ebookFormat: String?,
        preserveExistingOverride: Boolean = false,
    ): JsonObject {
        if (preserveExistingOverride) {
            val currentOverride = (existing["mediaTypeOverride"] as? JsonPrimitive)?.contentOrNull
            if (currentOverride == "true") {
                return existing
            }
        }
        val map = existing.toMutableMap()
        map["mediaType"] = JsonPrimitive(mediaType)
        if (ebookFormat != null) {
            map["ebookFormat"] = JsonPrimitive(ebookFormat)
        } else {
            map.remove("ebookFormat")
        }
        return JsonObject(map)
    }

    private fun UniFile.safeUriString(): String =
        runCatching { uri?.toString() }.getOrNull() ?: filePath.orEmpty()

    class DrmProtectedBookException(cause: Throwable? = null) :
        Exception(DRM_ERROR_MESSAGE, cause)

    companion object {
        const val ID = 0L
        const val HELP_URL = "https://mihon.app/docs/guides/local-source/"
        const val DRM_ERROR_MESSAGE = "DRM-protected books are not supported"

        private const val PDF_COVER_WIDTH_PX = 600
        private val LATEST_THRESHOLD = 7.days.inWholeMilliseconds
    }
}

fun Manga.isLocal(): Boolean = source == LocalSource.ID

fun Source.isLocal(): Boolean = id == LocalSource.ID

fun DomainSource.isLocal(): Boolean = id == LocalSource.ID
