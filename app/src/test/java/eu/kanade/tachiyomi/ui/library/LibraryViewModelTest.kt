package eu.kanade.tachiyomi.ui.library

import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import mihon.data.lansync.DeviceHoldingsStore
import mihon.data.remote.RemoteIndex
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetBookmarkedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.ebook.model.LibraryMediaFilter
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.library.model.CoverBlur
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracksPerManga
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class LibraryViewModelTest {

    private lateinit var mainDispatcher: ExecutorCoroutineDispatcher
    private lateinit var appScope: CoroutineScope
    private lateinit var libraryPreferences: LibraryPreferences
    private lateinit var basePreferences: BasePreferences
    private lateinit var getChaptersByMangaId: GetChaptersByMangaId

    private val defaultCategory = Category(id = 0L, name = "Default", order = 0L, flags = 0L)
    private val readingCategory = Category(id = 1L, name = "Reading", order = 1L, flags = 0L)
    private val scifiCategory = Category(id = 2L, name = "Sci-Fi", order = 2L, flags = 0L)

    private val mangaItem1 = LibraryManga(
        manga = Manga.create().copy(
            id = 1L,
            source = 10L,
            title = "Chainsaw Man",
            author = "Tatsuki Fujimoto",
            favoriteAt = Instant.fromEpochMilliseconds(1000L),
            mediaType = Manga.MEDIA_TYPE_MANGA,
        ),
        categories = listOf(1L),
        totalChapters = 10L,
        readCount = 4L,
        bookmarkCount = 0L,
        latestUpload = null,
        chapterFetchedAt = null,
        lastRead = null,
    )

    private val mangaItem2 = LibraryManga(
        manga = Manga.create().copy(
            id = 2L,
            source = 10L,
            title = "Blame!",
            author = "Tsutomu Nihei",
            favoriteAt = Instant.fromEpochMilliseconds(2000L),
            mediaType = Manga.MEDIA_TYPE_MANGA,
        ),
        categories = listOf(1L, 2L),
        totalChapters = 6L,
        readCount = 6L,
        bookmarkCount = 0L,
        latestUpload = null,
        chapterFetchedAt = null,
        lastRead = null,
    )

    private val bookItem1 = LibraryManga(
        manga = Manga.create().copy(
            id = 3L,
            source = 0L,
            title = "Dune",
            author = "Frank Herbert",
            favoriteAt = Instant.fromEpochMilliseconds(3000L),
            mediaType = Manga.MEDIA_TYPE_EBOOK,
            ebookFormat = "epub",
        ),
        categories = listOf(1L, 2L),
        totalChapters = 1L,
        readCount = 0L,
        bookmarkCount = 0L,
        latestUpload = null,
        chapterFetchedAt = null,
        lastRead = null,
    )

    private val bookItem2 = LibraryManga(
        manga = Manga.create().copy(
            id = 4L,
            source = 0L,
            title = "The Way of Kings",
            author = "Brandon Sanderson",
            favoriteAt = Instant.fromEpochMilliseconds(4000L),
            mediaType = Manga.MEDIA_TYPE_EBOOK,
            ebookFormat = "pdf",
        ),
        categories = listOf(2L),
        totalChapters = 1L,
        readCount = 0L,
        bookmarkCount = 0L,
        latestUpload = null,
        chapterFetchedAt = null,
        lastRead = null,
    )

    @BeforeEach
    fun setUp() {
        mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
        appScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val prefStore = ReactivePreferenceStore()
        libraryPreferences = LibraryPreferences(prefStore)
        val downloadedOnlyPref = prefStore.getBoolean("pref_downloaded_only", false)
        basePreferences = mockk(relaxed = true) {
            every { downloadedOnly } returns downloadedOnlyPref
        }
        getChaptersByMangaId = mockk(relaxed = true)
    }

    @AfterEach
    fun tearDown() {
        appScope.cancel()
        Dispatchers.resetMain()
        mainDispatcher.close()
    }

    private fun createViewModel(
        libraryManga: List<LibraryManga> = listOf(mangaItem1, mangaItem2, bookItem1, bookItem2),
        categories: List<Category> = listOf(defaultCategory, readingCategory, scifiCategory),
        chaptersByManga: Map<Long, List<Chapter>> = emptyMap(),
    ): LibraryViewModel {
        libraryPreferences.categoryNumberOfItems.set(true)

        val getLibraryManga = mockk<GetLibraryManga>()
        every { getLibraryManga.subscribe() } returns flowOf(libraryManga)

        val getCategories = mockk<GetCategories>()
        every { getCategories.subscribe() } returns flowOf(categories)

        val getTracksPerManga = mockk<GetTracksPerManga>()
        every { getTracksPerManga.subscribe() } returns flowOf(emptyMap())

        coEvery { getChaptersByMangaId.await(any(), any()) } answers {
            val mangaId = firstArg<Long>()
            chaptersByManga[mangaId].orEmpty()
        }

        val sourceManager = mockk<SourceManager>()
        val source = mockk<Source>(relaxed = true) {
            every { name } returns "TestSource"
            every { lang } returns "en"
        }
        coEvery { sourceManager.getOrStub(any()) } returns source

        val remoteIndex = mockk<RemoteIndex>(relaxed = true) {
            every { changes } returns MutableSharedFlow()
        }
        val deviceHoldings = mockk<DeviceHoldingsStore>(relaxed = true) {
            every { index } returns MutableStateFlow(DeviceHoldingsStore.Index())
        }
        val downloadManager = mockk<DownloadManager>(relaxed = true) {
            every { getDownloadCounts(any()) } answers {
                firstArg<List<Manga>>().associate { it.id to 0 }
            }
            coEvery { getRemoteCount(any()) } returns 0
        }
        val downloadCache = mockk<DownloadCache>(relaxed = true) {
            every { changes } returns MutableStateFlow(Unit)
        }
        val trackerManager = mockk<TrackerManager>(relaxed = true) {
            every { loggedInTrackersFlow() } returns flowOf(emptyList())
        }
        val coverBlurRules = mockk<CoverBlurRules>(relaxed = true) {
            every { rules } returns flowOf(
                CoverBlur.Rules(false, emptySet(), emptySet(), emptySet(), emptySet(), emptySet()),
            )
        }

        return LibraryViewModel(
            appScope = appScope,
            getLibraryManga = getLibraryManga,
            getCategories = getCategories,
            getTracksPerManga = getTracksPerManga,
            getNextChapters = mockk<GetNextChapters>(relaxed = true),
            getChaptersByMangaId = getChaptersByMangaId,
            getBookmarkedChaptersByMangaId = mockk<GetBookmarkedChaptersByMangaId>(relaxed = true),
            setReadStatus = mockk(relaxed = true),
            updateManga = mockk(relaxed = true),
            setMangaCategories = mockk<SetMangaCategories>(relaxed = true),
            preferences = basePreferences,
            libraryPreferences = libraryPreferences,
            coverCache = mockk<CoverCache>(relaxed = true),
            sourceManager = sourceManager,
            remoteIndex = remoteIndex,
            deviceHoldings = deviceHoldings,
            downloadManager = downloadManager,
            downloadCache = downloadCache,
            trackerManager = trackerManager,
            coverBlurRules = coverBlurRules,
        )
    }

    @Test
    fun `libraryMediaFilter defaults to ALL and persists selection`() {
        assertEquals(LibraryMediaFilter.ALL, libraryPreferences.libraryMediaFilter.get())
        libraryPreferences.libraryMediaFilter.set(LibraryMediaFilter.BOOKS)
        assertEquals(LibraryMediaFilter.BOOKS, libraryPreferences.libraryMediaFilter.get())
        libraryPreferences.libraryMediaFilter.set(LibraryMediaFilter.MANGA)
        assertEquals(LibraryMediaFilter.MANGA, libraryPreferences.libraryMediaFilter.get())
    }

    @Test
    fun `media tabs filter items and update category counts accurately`() = runBlocking {
        val vm = createViewModel()

        val allState = withTimeout(5.seconds) {
            vm.state.first { !it.isLoading && it.mediaFilter == LibraryMediaFilter.ALL }
        }
        assertEquals(LibraryViewModel.MediaCounts(all = 4, manga = 2, books = 2), allState.mediaCounts)
        assertEquals(4, allState.libraryData.favorites.size)
        // Reading has manga1, manga2, book1 -> 3; Sci-Fi has manga2, book1, book2 -> 3
        assertEquals(3, allState.getItemCountForCategory(readingCategory))
        assertEquals(3, allState.getItemCountForCategory(scifiCategory))

        vm.setMediaFilter(LibraryMediaFilter.MANGA)
        val mangaState = withTimeout(5.seconds) {
            vm.state.first { !it.isLoading && it.mediaFilter == LibraryMediaFilter.MANGA }
        }
        assertEquals(LibraryViewModel.MediaCounts(all = 4, manga = 2, books = 2), mangaState.mediaCounts)
        assertEquals(listOf(1L, 2L), mangaState.libraryData.favorites.map { it.id }.sorted())
        assertTrue(mangaState.libraryData.favorites.none { it.isEbook })
        // Reading has manga1, manga2 -> 2; Sci-Fi has manga2 -> 1
        assertEquals(2, mangaState.getItemCountForCategory(readingCategory))
        assertEquals(1, mangaState.getItemCountForCategory(scifiCategory))

        vm.setMediaFilter(LibraryMediaFilter.BOOKS)
        val booksState = withTimeout(5.seconds) {
            vm.state.first { !it.isLoading && it.mediaFilter == LibraryMediaFilter.BOOKS }
        }
        assertEquals(LibraryViewModel.MediaCounts(all = 4, manga = 2, books = 2), booksState.mediaCounts)
        assertEquals(listOf(3L, 4L), booksState.libraryData.favorites.map { it.id }.sorted())
        assertTrue(booksState.libraryData.favorites.all { it.isEbook })
        // Manga categories are excluded from Books view; books fall back to Default (0L)
        assertTrue(booksState.displayedCategories.none { it.id == readingCategory.id || it.id == scifiCategory.id })
        assertEquals(2, booksState.getItemCountForCategory(defaultCategory))
    }

    @Test
    fun `search matches author across books and manga`() = runBlocking {
        val vm = createViewModel()
        withTimeout(5.seconds) { vm.state.first { !it.isLoading } }

        vm.setMediaFilter(LibraryMediaFilter.BOOKS)
        vm.search("Sanderson")
        val authorMatch = withTimeout(5.seconds) {
            vm.state.first {
                !it.isLoading &&
                    it.mediaFilter == LibraryMediaFilter.BOOKS &&
                    it.libraryData.favorites.size == 1 &&
                    it.libraryData.favorites.first().id == 4L
            }
        }
        assertEquals("The Way of Kings", authorMatch.libraryData.favorites.first().libraryManga.manga.title)

        // Switching to MANGA with author Sanderson yields 0 results, while mediaCounts stay intact
        vm.setMediaFilter(LibraryMediaFilter.MANGA)
        val noMangaMatch = withTimeout(5.seconds) {
            vm.state.first {
                !it.isLoading &&
                    it.mediaFilter == LibraryMediaFilter.MANGA &&
                    it.libraryData.favorites.isEmpty()
            }
        }
        assertFalse(noMangaMatch.isLibraryEmpty)
        assertEquals(2, noMangaMatch.mediaCounts.manga)
        assertEquals(2, noMangaMatch.mediaCounts.books)
    }

    @Test
    fun `computeEbookProgressPercent handles reflowable permille, pdf locator fraction, and read state`() {
        val epubChapter = Chapter.create().copy(id = 11L, mangaId = 3L, lastPageRead = 4250, read = false)
        assertEquals(42, LibraryViewModel.computeEbookProgressPercent(bookItem1, listOf(epubChapter)))

        val pdfChapter = Chapter.create().copy(
            id = 12L,
            mangaId = 4L,
            lastPageRead = 12,
            read = false,
            memo = buildJsonObject {
                put(
                    "ebookLocator",
                    buildJsonObject {
                        put("fraction", JsonPrimitive(0.754))
                    },
                )
            },
        )
        assertEquals(75, LibraryViewModel.computeEbookProgressPercent(bookItem2, listOf(pdfChapter)))

        val finishedChapter = epubChapter.copy(read = true)
        assertEquals(100, LibraryViewModel.computeEbookProgressPercent(bookItem1, listOf(finishedChapter)))
    }

    @Test
    fun `getNextUnreadChapter falls back to first chapter for read ebooks`() = runBlocking {
        val epubChapter = Chapter.create().copy(id = 21L, mangaId = 3L, read = true)
        val vm = createViewModel(chaptersByManga = mapOf(3L to listOf(epubChapter)))

        mockkStatic("eu.kanade.tachiyomi.util.chapter.ChapterGetNextUnreadKt")
        try {
            every { any<List<Chapter>>().getNextUnread(any(), any()) } returns null
            val next = vm.getNextUnreadChapter(bookItem1.manga)
            assertEquals(21L, next?.id)
        } finally {
            unmockkStatic("eu.kanade.tachiyomi.util.chapter.ChapterGetNextUnreadKt")
        }
    }

    private class ReactivePreferenceStore : PreferenceStore {
        private val prefs = mutableMapOf<String, ReactivePreference<*>>()

        @Suppress("UNCHECKED_CAST")
        private fun <T> getOrCreate(key: String, defaultValue: T): Preference<T> {
            return prefs.getOrPut(key) { ReactivePreference(key, defaultValue) } as Preference<T>
        }

        override fun getString(key: String, defaultValue: String): Preference<String> =
            getOrCreate(key, defaultValue)

        override fun getLong(key: String, defaultValue: Long): Preference<Long> =
            getOrCreate(key, defaultValue)

        override fun getInt(key: String, defaultValue: Int): Preference<Int> =
            getOrCreate(key, defaultValue)

        override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
            getOrCreate(key, defaultValue)

        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
            getOrCreate(key, defaultValue)

        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
            getOrCreate(key, defaultValue)

        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = getOrCreate(key, defaultValue)

        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = getOrCreate(key, defaultValue)

        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = getOrCreate(key, defaultValue)

        override fun getAll(): Map<String, *> = prefs

        private class ReactivePreference<T>(
            private val key: String,
            private val defaultValue: T,
        ) : Preference<T> {
            private val state = MutableStateFlow(defaultValue)
            private var isCustomSet = false

            override fun key(): String = key

            override fun get(): T = state.value

            override fun set(value: T) {
                isCustomSet = true
                state.value = value
            }

            override fun isSet(): Boolean = isCustomSet

            override fun delete() {
                isCustomSet = false
                state.value = defaultValue
            }

            override fun defaultValue(): T = defaultValue

            override fun changes() = state

            override fun stateIn(scope: CoroutineScope) = state
        }
    }
}
