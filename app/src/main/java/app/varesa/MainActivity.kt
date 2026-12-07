package app.varesa

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val VaresaViolet = Color(0xFFB58AFF)

private enum class AppTab(val title: String, val symbol: String) {
    Discover("Discover", "⌕"),
    Gallery("Gallery", "▧"),
    Videos("Videos", "▷"),
    Saved("Saved", "♡"),
    Characters("Characters", "✦"),
    Settings("Settings", "⚙")
}

class MainActivity : ComponentActivity() {
    private var widgetNavigationRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent.getBooleanExtra(VaresaWidgetProvider.EXTRA_OPEN_SAVED, false)) {
            widgetNavigationRequest = 1
        }
        setContent { VaresaApp(widgetNavigationRequest) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(VaresaWidgetProvider.EXTRA_OPEN_SAVED, false)) {
            widgetNavigationRequest++
        }
    }
}

@Composable
private fun VaresaApp(widgetNavigationRequest: Int) {
    val context = LocalContext.current
    val view = LocalView.current
    val store = remember { VaresaStore(context) }
    val rightsService = remember {
        MediaRightsService(
            review = MediaRightsReview(context),
            cache = NormalizedCache(SharedPreferencesCacheStorage(context))
        )
    }
    val discoveryRepository = remember {
        DiscoveryRepository().apply {
            registerProvider(KitsuContentProvider())
            registerProvider(WikimediaCommonsContentProvider())
        }
    }
    var selectedTab by rememberSaveable { mutableStateOf(if (widgetNavigationRequest > 0) AppTab.Saved.name else AppTab.Discover.name) }
    var appearanceMode by rememberSaveable { mutableStateOf(store.appearanceMode) }
    var accentColor by rememberSaveable { mutableStateOf(store.accentColor) }
    var catalogSort by remember { mutableStateOf(store.catalogSort) }
    var compactCards by remember { mutableStateOf(store.compactCards) }

    // Persist appearance changes to the shared store so the widget settings and
    // process restarts see the same theme. State changes recompose immediately.
    LaunchedEffect(appearanceMode) {
        store.appearanceMode = appearanceMode
    }
    LaunchedEffect(accentColor) {
        store.accentColor = accentColor
    }
    var search by rememberSaveable { mutableStateOf("") }
    var videoSearch by rememberSaveable { mutableStateOf("") }
    var genreFilter by rememberSaveable { mutableStateOf("All") }
    var savedAnime by remember { mutableStateOf(store.savedAnime) }
    var collections by remember { mutableStateOf(store.collections) }
    var collectionDialogAnime by remember { mutableStateOf<Anime?>(null) }
    var showCreateCollection by remember { mutableStateOf(false) }
    var viewingAnime by remember { mutableStateOf<Anime?>(null) }
    var viewingCharacter by remember { mutableStateOf<CharacterItem?>(null) }
    var savedVideos by remember { mutableStateOf(store.savedVideos) }
    var videoQueue by remember { mutableStateOf(store.videoQueue) }
    var watchedVideos by remember { mutableStateOf(store.watchedVideos) }
    var viewingVideo by remember { mutableStateOf<Video?>(null) }
    var viewingImageOnly by remember { mutableStateOf(false) }
    val downloadScope = rememberCoroutineScope()
    var downloadTargetId by remember { mutableStateOf<String?>(null) }
    var downloadState by remember { mutableStateOf<DownloadState?>(null) }

    var refreshKey by remember { mutableIntStateOf(0) }
    var catalogRetryKey by remember { mutableIntStateOf(0) }
    var catalogOffset by remember { mutableIntStateOf(0) }
    var catalogFirstPagePending by remember { mutableStateOf(true) }
    var catalog by remember { mutableStateOf(CatalogState()) }
    var catalogLoadedKey by remember { mutableStateOf<String?>(null) }
    var lastNotifiedDiscoverCount by remember { mutableIntStateOf(0) }
    var gallery by remember { mutableStateOf(CatalogState()) }
    var galleryOffset by remember { mutableIntStateOf(0) }
    var galleryLoadedSort by remember { mutableStateOf<String?>(null) }
    var galleryLoadedOffset by remember { mutableIntStateOf(-1) }
    var galleryLoadedRefresh by remember { mutableIntStateOf(-1) }
    var galleryLoadedRetry by remember { mutableIntStateOf(-1) }

    var characterItems by remember { mutableStateOf(emptyList<CharacterItem>()) }
    var characterLoading by remember { mutableStateOf(false) }
    var characterError by remember { mutableStateOf<String?>(null) }
    var characterRefresh by remember { mutableIntStateOf(0) }
    var characterSearch by rememberSaveable { mutableStateOf("") }
    var characterOffset by remember { mutableIntStateOf(0) }

    // Commons-only repository for character discovery: Kitsu does not serve
    // characters, so querying it here would mix anime into the character feed.
    val characterRepository = remember {
        DiscoveryRepository().apply { registerProvider(WikimediaCommonsContentProvider()) }
    }

    LaunchedEffect(widgetNavigationRequest) {
        if (widgetNavigationRequest > 0) selectedTab = AppTab.Saved.name
    }

    LaunchedEffect(catalog.items, genreFilter) {
        if (genreFilter != "All" && catalog.items.none { genreFilter in it.genres }) {
            genreFilter = "All"
        }
    }

    LaunchedEffect(search, refreshKey, catalogRetryKey, catalogSort, catalogOffset) {
        if (catalogOffset == 0 && search.isNotBlank()) delay(450)
        val requestKey = "$search\u0000$catalogSort"
        val sameCatalogue = catalogLoadedKey == requestKey
        if (catalogOffset == 0) {
            catalog = CatalogState(
                items = if (sameCatalogue) catalog.items else emptyList(),
                loading = true,
                nextOffset = if (sameCatalogue) catalog.nextOffset else null,
                retryOffset = null
            )
        } else {
            catalog = catalog.copy(loading = true, error = null, offline = false, retryOffset = null)
        }
        try {
            val now = System.currentTimeMillis()
            val request = DiscoveryRequest(
                DiscoveryOperation.SEARCH,
                query = search,
                cursor = catalog.nextOffset?.let {
                    ProviderCursor.Offset(ProviderId("kitsu"), it, catalogSortPageSize(catalogSort))
                },
                pageSizeHint = catalogSortPageSize(catalogSort),
                filters = mapOf("sort" to catalogSort)
            )
            val result = discoveryRepository.fetch(request)
            // Cache assets rights-gated and build legacy Anime list for the UI.
            val nowRights = System.currentTimeMillis()
            // Review Commons assets from their verifiable source metadata (licence,
            // attribution, canonical source page). This is the real approval pathway:
            // Commons assets are approved only when their actual licence and required
            // attribution can be verified; Kitsu and other assets remain default-denied
            // until individually reviewed. A reachable URL or a working API is not a
            // grant of rights.
            val commonsProviderId = ProviderId("commons")
            result.assets
                .filter { it.id.providerId == commonsProviderId }
                .forEach { asset ->
                    rightsService.reviewFromSourceMetadata(asset, nowRights)
                }
            val reviewableAssets = result.assets.filter { it.entityIds.any { id ->
                result.entities.any { it.id == id }
            } }
            rightsService.cacheReviewedAssets(reviewableAssets, nowRights)
            val animeItems = result.entities.filter { it.kind == ContentEntityKind.ANIME }.mapNotNull { entity ->
                val linked = result.assets.filter { it.entityIds.contains(entity.id) }
                entity.toLegacyAnime(linked)
            }.toMutableList()
            catalogLoadedKey = requestKey
            val nextOffset = result.providerPages.values
                .mapNotNull { (it.nextCursor as? ProviderCursor.Offset)?.offset }
                .maxOrNull()
            val hasMore = nextOffset != null && result.entities.size >= catalogSortPageSize(catalogSort)
            // Always replace the displayed catalogue with the freshly fetched page. Keeping
            // stale items after a refresh made the "Refresh" button a no-op for repeated
            // searches/sorts (the previous branch preserved catalog.items).
            catalog = CatalogState(
                items = animeItems,
                loading = false,
                error = if (result.errors.isNotEmpty()) result.errors.values.first().message else null,
                nextOffset = if (hasMore) nextOffset else null,
                offline = false
            )
            catalogFirstPagePending = false
            if (animeItems.isNotEmpty() && animeItems.size != lastNotifiedDiscoverCount) {
                lastNotifiedDiscoverCount = animeItems.size
                VaresaNotifications.notifyFreshDiscoveries(context, animeItems.size)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            catalog = if (catalogOffset == 0) {
                firstPageLoadFailure(
                    current = catalog,
                    error = error.message ?: "Could not load the catalogue.",
                    preserveDisplayedResults = sameCatalogue
                )
            } else {
                catalog.copy(loading = false, error = error.message ?: "Could not load more titles.", retryOffset = catalogOffset)
            }
            catalogFirstPagePending = false
        }
    }

    var galleryRefresh by remember { mutableIntStateOf(0) }
    var galleryRetryKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(galleryRefresh, galleryRetryKey, catalogSort, selectedTab, galleryOffset) {
        if (selectedTab != AppTab.Gallery.name) return@LaunchedEffect
        if (galleryLoadedSort == catalogSort && galleryLoadedOffset == galleryOffset &&
            galleryLoadedRefresh == galleryRefresh && galleryLoadedRetry == galleryRetryKey
        ) {
            return@LaunchedEffect
        }
        val sameGallerySort = galleryLoadedSort == catalogSort
        gallery = gallery.copy(
            items = if (sameGallerySort) gallery.items else emptyList(),
            loading = true,
            error = null,
            offline = false,
            nextOffset = if (sameGallerySort) gallery.nextOffset else null,
            retryOffset = null
        )
        try {
            val now = System.currentTimeMillis()
            val request = DiscoveryRequest(
                DiscoveryOperation.DISCOVER,
                query = "",
                cursor = gallery.nextOffset?.let {
                    ProviderCursor.Offset(ProviderId("kitsu"), it, catalogSortPageSize(catalogSort))
                },
                pageSizeHint = catalogSortPageSize(catalogSort),
                filters = mapOf("sort" to catalogSort)
            )
            val result = discoveryRepository.fetch(request)
            val nowRights = System.currentTimeMillis()
            // Review Commons assets from verifiable source metadata before they are cached
            // or displayed. This mirrors the Discover and Character loading paths: Commons
            // assets are approved only when their actual licence and required attribution
            // can be verified; they stay default-denied otherwise. Without this step every
            // Commons asset in the Gallery remained unreviewed and showed "Rights pending".
            val commonsProviderId = ProviderId("commons")
            result.assets
                .filter { it.id.providerId == commonsProviderId }
                .forEach { asset ->
                    rightsService.reviewFromSourceMetadata(asset, nowRights)
                }
            val reviewableAssets = result.assets.filter { it.entityIds.any { id ->
                result.entities.any { it.id == id }
            } }
            rightsService.cacheReviewedAssets(reviewableAssets, nowRights)
            val animeItems = result.entities.filter { it.kind == ContentEntityKind.ANIME }.mapNotNull { entity ->
                val linked = result.assets.filter { it.entityIds.contains(entity.id) }
                entity.toLegacyAnime(linked)
            }.toMutableList()
            galleryLoadedSort = catalogSort
            galleryLoadedOffset = galleryOffset
            galleryLoadedRefresh = galleryRefresh
            galleryLoadedRetry = galleryRetryKey
            val nextOffset = result.providerPages.values
                .mapNotNull { (it.nextCursor as? ProviderCursor.Offset)?.offset }
                .maxOrNull()
            val hasMore = nextOffset != null && result.entities.size >= catalogSortPageSize(catalogSort)
            // Always replace the displayed gallery with the freshly fetched page. Keeping stale
            // items after a refresh made gallery refresh a no-op (the previous branch preserved
            // gallery.items).
            gallery = CatalogState(
                items = animeItems,
                loading = false,
                error = if (result.errors.isNotEmpty()) result.errors.values.first().message else null,
                nextOffset = if (hasMore) nextOffset else null,
                offline = false
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            gallery = gallery.copy(
                items = if (sameGallerySort) gallery.items else emptyList(),
                loading = false,
                error = error.message ?: "Could not load gallery artwork.",
                retryOffset = galleryOffset
            )
        }
    }

    LaunchedEffect(characterRefresh, characterSearch, characterOffset) {
        if (selectedTab != AppTab.Characters.name) return@LaunchedEffect
        characterLoading = true
        characterError = null
        try {
            val now = System.currentTimeMillis()
            val request = DiscoveryRequest(
                operation = DiscoveryOperation.DISCOVER,
                query = characterSearch.takeIf { it.isNotBlank() } ?: "genshin",
                entityKinds = setOf(ContentEntityKind.GENSHIN_CHARACTER),
                pageSizeHint = 20,
                filters = emptyMap()
            )
            val result = characterRepository.fetch(request)
            // Review Commons assets from verifiable source metadata before display.
            result.assets
                .filter { it.id.providerId == ProviderId("commons") }
                .forEach { asset -> rightsService.reviewFromSourceMetadata(asset, now) }
            val entities = result.entities.filter { it.kind == ContentEntityKind.GENSHIN_CHARACTER }
            val byEntity = result.assets.groupBy { it.entityIds.firstOrNull() }
            val items = entities.map { entity ->
                CharacterItem(entity, byEntity[entity.id] ?: emptyList())
            }
            characterItems = if (characterOffset == 0) items else characterItems + items
            characterError = if (result.errors.isNotEmpty()) result.errors.values.first().message else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            characterError = error.message ?: "Could not load characters."
        } finally {
            characterLoading = false
        }
    }

    val selected = AppTab.values().firstOrNull { it.name == selectedTab } ?: AppTab.Discover
    val isDark = VaresaTheme.isDarkMode(context, appearanceMode)
    val scheme = MaterialTheme.colorScheme

    SideEffect {
        val activity = context as? ComponentActivity
        if (activity != null) {
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = !isDark && !viewingImageOnly
                isAppearanceLightNavigationBars = !isDark && !viewingImageOnly
            }
        }
    }

    MaterialTheme(
        colorScheme = VaresaTheme.colorScheme(context, appearanceMode, accentColor)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = scheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                NavigationBar(containerColor = scheme.surface) {
                    AppTab.values().forEach { tab ->
                        NavigationBarItem(
                            selected = selected == tab,
                            onClick = { selectedTab = tab.name },
                            icon = { Text(tab.symbol, fontSize = 21.sp) },
                            label = { Text(tab.title, fontSize = 10.sp) }
                        )
                    }
                }
            }
        ) { padding ->
            // Subtle crossfade when the user switches navigation tabs.
            AnimatedVisibility(visible = true, enter = fadeIn(), exit = fadeOut()) {
                when (selected) {
                    AppTab.Discover -> DiscoverPage(
                    search = search,
                    onSearch = { value ->
                        if (value != search) {
                            catalogFirstPagePending = true
                            catalogOffset = 0
                        }
                        search = value
                    },
                    genres = genreChipOptions(catalog.items, genreFilter),
                    favouriteGenres = savedAnime.flatMap { it.genres }.distinct(),
                    selectedGenre = genreFilter,
                    onGenre = { genreFilter = it },
                    state = catalog,
                    canLoadMore = canLoadMoreCatalog(
                        state = catalog,
                        activeCatalogKey = "$search\u0000$catalogSort",
                        displayedCatalogKey = catalogLoadedKey,
                        firstPagePending = catalogFirstPagePending
                    ),
                    savedIds = savedAnime.map { it.id }.toSet(),
                    onRefresh = { catalogFirstPagePending = true; catalogOffset = 0; refreshKey++ },
                    onLoadMore = { offset ->
                        if (catalog.nextOffset == offset && canLoadMoreCatalog(
                                state = catalog,
                                activeCatalogKey = "$search\u0000$catalogSort",
                                displayedCatalogKey = catalogLoadedKey,
                                firstPagePending = catalogFirstPagePending
                            )
                        ) {
                            if (catalogOffset == offset) catalogRetryKey++ else catalogOffset = offset
                        }
                    },
                    onSave = { anime ->
                        savedAnime = store.toggleSaved(anime)
                        WidgetUpdater.update(context, savedAnime)
                    },
                    onOpen = { viewingAnime = it; viewingImageOnly = false },
                    onAddToCollection = { collectionDialogAnime = it },
                    compactCards = compactCards,
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
                AppTab.Gallery -> GalleryPage(
                    state = gallery,
                    onRefresh = { galleryOffset = 0; galleryRefresh++ },
                    onLoadMore = { offset ->
                        if (!gallery.loading) {
                            if (galleryOffset == offset) galleryRetryKey++ else galleryOffset = offset
                        }
                    },
                    savedIds = savedAnime.map { it.id }.toSet(),
                    onToggleSaved = { anime ->
                        savedAnime = store.toggleSaved(anime)
                        WidgetUpdater.update(context, savedAnime)
                    },
                    onOpen = { viewingAnime = it; viewingImageOnly = false },
                    rightsService = rightsService,
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
                AppTab.Videos -> VideosPage(
                    query = videoSearch,
                    onQuery = { videoSearch = it },
                    onSearch = { openYoutube(context) },
                    onOpenVideo = { viewingVideo = it },
                    savedVideos = savedVideos,
                    onSaveVideo = {
                        savedVideos = store.toggleSavedVideo(it)
                        WidgetUpdater.update(context, savedAnime)
                    },
                    videoQueue = videoQueue,
                    onAddToQueue = { videoQueue = store.addToQueue(it) },
                    onRemoveFromQueue = { videoQueue = store.removeFromQueue(it) },
                    watchedVideos = watchedVideos,
                    onToggleWatched = { watchedVideos = store.toggleWatched(it) },
                    anime = catalog.items,
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
                AppTab.Saved -> SavedPage(
                    saved = savedAnime,
                    onRemove = { anime ->
                        savedAnime = store.toggleSaved(anime)
                        WidgetUpdater.update(context, savedAnime)
                    },
                    onOpen = { viewingAnime = it; viewingImageOnly = false },
                    collections = collections,
                    onAddToCollection = { collectionDialogAnime = it },
                    onCreateCollection = { showCreateCollection = true },
                    onDeleteCollection = { name ->
                        collections = store.deleteCollection(name)
                        WidgetUpdater.update(context, savedAnime)
                    },
                    onRemoveFromCollection = { name, anime ->
                        collections = store.removeFromCollection(name, anime.id)
                        WidgetUpdater.update(context, savedAnime)
                    },
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
                AppTab.Characters -> CharactersPage(
                    search = characterSearch,
                    onSearch = { characterSearch = it; characterOffset = 0 },
                    items = characterItems,
                    loading = characterLoading,
                    error = characterError,
                    onRefresh = { characterRefresh++ },
                    onLoadMore = { characterOffset = it },
                    onOpenCharacter = { viewingCharacter = it },
                    rightsService = rightsService,
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
                AppTab.Settings -> SettingsPage(
                    appearanceMode = appearanceMode,
                    onAppearanceMode = { appearanceMode = it; store.appearanceMode = it },
                    accentColor = store.accentColor,
                    onAccentColor = { store.accentColor = it },
                    catalogSort = catalogSort,
                    onCatalogSort = {
                        if (catalogSort != it || catalogOffset != 0) {
                            catalogFirstPagePending = true
                            catalogOffset = 0
                        }
                        catalogSort = it
                        galleryOffset = 0
                        store.catalogSort = it
                    },
                    compactCards = compactCards,
                    onClearCache = {
                        store.clearCatalogCache()
                        catalogFirstPagePending = true
                        catalogOffset = 0
                        galleryOffset = 0
                        refreshKey++
                        galleryRefresh++
                    },
                    onCompactCards = { compactCards = it; store.compactCards = it },
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
            }
            }
        }

        viewingAnime?.let { anime ->
            val isThisAnime = downloadTargetId == anime.id
            AnimeDetailDialog(
                anime = anime,
                imageOnly = viewingImageOnly,
                onViewImage = { viewingImageOnly = true },
                onDismiss = { viewingAnime = null; viewingImageOnly = false },
                onOpenSource = { openUrl(context, anime.canonicalUrl) },
                isSaved = savedAnime.any { it.id == anime.id },
                onToggleSaved = {
                    savedAnime = store.toggleSaved(anime)
                    WidgetUpdater.update(context, savedAnime)
                },
                onAddToCollection = { collectionDialogAnime = anime },
                onDownload = {
                    downloadTargetId = anime.id
                    downloadState = DownloadState.Loading
                    downloadScope.launch {
                        val now = System.currentTimeMillis()
                        val primary = anime.toNormalizedRecord().assets
                            .firstOrNull { it.kind == MediaKind.COVER || it.kind == MediaKind.POSTER }
                        val ok = if (primary != null) {
                            VaresaDownloads.downloadArtwork(context, primary, now, rightsService)
                        } else {
                            false
                        }
                        downloadState = if (ok) DownloadState.Success else DownloadState.Failure("No downloadable artwork for this title.")
                        downloadTargetId = null
                    }
                },
                downloadState = if (isThisAnime) downloadState else null,
                rightsService = rightsService
            )
        }

        viewingCharacter?.let { character ->
            CharacterDetailDialog(
                character = character,
                onDismiss = { viewingCharacter = null },
                rightsService = rightsService
            )
        }

        viewingVideo?.let { video ->
            VideoDetailDialog(
                video = video,
                onDismiss = { viewingVideo = null },
                savedVideos = savedVideos,
                onSaveVideo = { savedVideos = store.toggleSavedVideo(it) },
                videoQueue = videoQueue,
                onAddToQueue = { videoQueue = store.addToQueue(it) },
                onRemoveFromQueue = { videoQueue = store.removeFromQueue(it) },
                watchedVideos = watchedVideos,
                onToggleWatched = { watchedVideos = store.toggleWatched(it) }
            )
        }

        if (showCreateCollection) {
            CreateCollectionDialog(
                existingNames = collections.keys,
                onDismiss = { showCreateCollection = false },
                onCreate = { name ->
                    if (store.createCollection(name)) {
                        collections = store.collections
                        WidgetUpdater.update(context, savedAnime)
                    }
                    showCreateCollection = false
                }
            )
        }

        collectionDialogAnime?.let { anime ->
            CollectionPickerDialog(
                anime = anime,
                collections = collections,
                onDismiss = { collectionDialogAnime = null },
                onCreateCollection = { showCreateCollection = true },
                onAdd = { name ->
                    collections = store.addToCollection(name, anime)
                    WidgetUpdater.update(context, savedAnime)
                    collectionDialogAnime = null
                }
            )
        }
    }
}

@Composable
private fun PageTitle(title: String, subtitle: String) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(bottom = 18.dp)) {
        Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
        Text(subtitle, fontSize = 13.sp, color = scheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscoverPage(
    search: String,
    onSearch: (String) -> Unit,
    genres: List<String>,
    favouriteGenres: List<String>,
    selectedGenre: String,
    onGenre: (String) -> Unit,
    state: CatalogState,
    canLoadMore: Boolean,
    savedIds: Set<String>,
    onRefresh: () -> Unit,
    onSave: (Anime) -> Unit,
    onOpen: (Anime) -> Unit,
    onAddToCollection: (Anime) -> Unit,
    onLoadMore: (Int) -> Unit,
    compactCards: Boolean,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val activeGenre = effectiveGenreFilter(selectedGenre, genres)
    val filtered = filterAnimeByGenre(state.items, activeGenre)
    val recommendations = filtered
        .filter { it.id !in savedIds }
        .sortedByDescending { anime -> anime.genres.count { it in favouriteGenres } }
        .take(6)
    val nextOffset = state.nextOffset?.takeIf { canLoadMore }
    LazyColumn(
        modifier = modifier.padding(horizontal = 18.dp).imePadding(),
        contentPadding = PaddingValues(top = 22.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { PageTitle("VARESA", "Your personal anime universe") }
        item {
            OutlinedTextField(
                value = search,
                onValueChange = onSearch,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search anime...") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { /* Debounced search is already active. */ }),
                trailingIcon = {
                    if (search.isNotBlank()) TextButton(onClick = { onSearch("") }) { Text("Clear") }
                }
            )
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("LIVE ANIME CATALOGUE", color = scheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onRefresh) { Text("↻ Refresh") }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                FilterChip(activeGenre == "All", { onGenre("All") }, label = { Text("All") })
                genres.forEach { genre ->
                    FilterChip(activeGenre == genre, { onGenre(genre) }, label = { Text(genre) })
                }
            }
        }
        if (recommendations.isNotEmpty()) item {
            Column {
                Text(
                    if (favouriteGenres.isEmpty()) "POPULAR PICKS" else "RECOMMENDED FOR YOU",
                    color = scheme.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (favouriteGenres.isEmpty()) "Popular titles from Kitsu" else "Picked using genres from your saved anime",
                    color = scheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    recommendations.forEach { anime ->
                        Card(
                            modifier = Modifier.width(126.dp).clickable { onOpen(anime) },
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = scheme.surface)
                        ) {
                            AnimeArtwork(
                                url = anime.imageUrl,
                                description = "${anime.title} recommendation artwork",
                                modifier = Modifier.fillMaxWidth().height(150.dp),
                                contentScale = ContentScale.Crop
                            )
                            Text(anime.title, color = scheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 2, modifier = Modifier.padding(9.dp))
                        }
                    }
                }
            }
        }
        if (state.loading && state.items.isEmpty()) item { LoadingMessage("Loading anime from Kitsu...") }
        if (state.loading && state.items.isNotEmpty()) item { Text("Updating results...", color = scheme.onSurfaceVariant, fontSize = 12.sp) }
        if (state.offline) item {
            Text("Offline · showing the last saved catalogue", color = scheme.onSurfaceVariant, fontSize = 12.sp)
        }
        if (state.error != null) item {
            val retry: () -> Unit = if (state.retryOffset != null && state.retryOffset > 0) {
                val retryOffset = state.retryOffset
                val retryAction: () -> Unit = { onLoadMore(retryOffset) }
                retryAction
            } else {
                onRefresh
            }
            ErrorCard(state.error, retry)
        }
        items(filtered, key = { it.id }) { anime ->
            AnimeCard(
                anime = anime,
                saved = anime.id in savedIds,
                onSave = { onSave(anime) },
                onAddToCollection = { onAddToCollection(anime) },
                onOpen = { onOpen(anime) },
                compact = compactCards
            )
        }
        if (nextOffset != null) item {
            Button(onClick = { onLoadMore(nextOffset) }, enabled = !state.loading, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.loading) "Loading more..." else "Load more titles")
            }
        }
        if (!state.loading && state.error == null && filtered.isEmpty()) item {
            EmptyMessage(if (state.items.isEmpty()) "No titles found. Try another search." else "No titles match this genre.")
        }
        item { Attribution() }
    }
}

@Composable
private fun GalleryPage(
    state: CatalogState,
    onRefresh: () -> Unit,
    onLoadMore: (Int) -> Unit,
    savedIds: Set<String>,
    onToggleSaved: (Anime) -> Unit,
    onOpen: (Anime) -> Unit,
    rightsService: MediaRightsService,
    modifier: Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val now = System.currentTimeMillis()
    Column(modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { PageTitle("Gallery", "Rights-verified anime artwork") }
            TextButton(onClick = onRefresh) { Text("Refresh") }
        }
        if (state.offline) Text("Offline · showing saved artwork entries", color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        if (state.error != null && state.items.isNotEmpty()) {
            val retry: () -> Unit = if (state.retryOffset != null && state.retryOffset > 0) {
                val retryOffset = state.retryOffset
                val retryAction: () -> Unit = { onLoadMore(retryOffset) }
                retryAction
            } else {
                onRefresh
            }
            ErrorCard(state.error, retry)
        }
        when {
            state.loading && state.items.isEmpty() -> LoadingMessage("Loading artwork...")
            state.error != null && state.items.isEmpty() -> ErrorCard(state.error, onRefresh)
            state.items.isEmpty() -> EmptyMessage("No artwork is available right now.")
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(state.items, key = { it.id }) { anime ->
                    val assets = anime.toNormalizedRecord().assets
                    val displayable = rightsService.assetsPermittedForDisplay(assets, now)
                    val reviewed = assets.any { it.permissions.reviewStatus == RightsReviewStatus.VERIFIED }
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onOpen(anime) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = scheme.surface)
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            if (displayable.isNotEmpty()) {
                                val primary = displayable.first()
                                AnimeArtwork(
                                    url = primary.mediaUrl.value,
                                    description = "${anime.title} · ${primary.kind.name.lowercase()}",
                                    modifier = Modifier.fillMaxWidth().height(160.dp),
                                    contentScale = ContentScale.Crop
                                )
                                if (displayable.size > 1) {
                                    Text("+${displayable.size - 1} more", color = scheme.onSurfaceVariant, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp, start = 8.dp))
                                }
                                primary.attribution.let { attr ->
                                    if (attr.creator != null || attr.credit != null || attr.sourceName != null) {
                                        Text(
                                            buildString {
                                                append("by ")
                                                append(attr.creator ?: attr.sourceName ?: "unknown")
                                            },
                                            color = scheme.onSurfaceVariant,
                                            fontSize = 9.sp,
                                            modifier = Modifier.padding(top = 2.dp, start = 8.dp, end = 8.dp),
                                            maxLines = 1
                                        )
                                    }
                                }
                                primary.license.let { lic ->
                                    if (lic.name != null) {
                                        Text(humanReadableLicence(lic.name), color = scheme.primary, fontSize = 9.sp, modifier = Modifier.padding(top = 1.dp, start = 8.dp, end = 8.dp), maxLines = 1)
                                    }
                                }
                            } else {
                                RightsPendingCard(
                                    reviewed = reviewed,
                                    assets = assets,
                                    modifier = Modifier.fillMaxWidth().height(160.dp)
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(anime.title, Modifier.weight(1f).padding(vertical = 8.dp, horizontal = 8.dp), color = scheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 2)
                            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { onToggleSaved(anime) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                    Text(if (anime.id in savedIds) "♥" else "♡", color = scheme.primary, fontSize = 19.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        state.nextOffset?.takeIf { !state.loading }?.let { nextOffset ->
            Button(
                onClick = { onLoadMore(nextOffset) },
                enabled = !state.loading,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            ) {
                Text(if (state.loading) "Loading more artwork..." else "Load more artwork")
            }
        }
        Attribution()
    }
}

/**
 * Honest rights-pending / rights-denied state for a gallery item that cannot be
 * displayed. Reviewed-but-denied assets explain the licence; unreviewed assets
 * are genuinely pending review.
 */
@Composable
private fun RightsPendingCard(
    reviewed: Boolean,
    assets: List<MediaAsset>,
    modifier: Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val licence = assets.firstOrNull { it.license.name?.isNotBlank() == true }?.license?.name
    Box(
        modifier = modifier.background(scheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = ImageVector.vectorResource(id = R.drawable.ic_rights_pending),
                contentDescription = if (reviewed) "Rights not cleared for this artwork" else "Rights pending review for this artwork"
            )
            Text(
                if (reviewed) "Rights not cleared" else "Rights pending",
                color = scheme.onSurfaceVariant,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
            Text(
                if (reviewed) {
                    buildString {
                        append("Licence not cleared for display: ")
                        append(licence ?: "unspecified")
                    }
                } else {
                    "Awaiting rights review from the source."
                },
                color = scheme.onSurfaceVariant,
                fontSize = 8.sp,
                maxLines = 2,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun VideosPage(
    query: String,
    onQuery: (String) -> Unit,
    onSearch: (String) -> Unit,
    onOpenVideo: (Video) -> Unit,
    savedVideos: List<Video>,
    onSaveVideo: (Video) -> Unit,
    videoQueue: List<Video>,
    onAddToQueue: (Video) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
    watchedVideos: Set<String>,
    onToggleWatched: (String) -> Unit,
    anime: List<Anime>,
    modifier: Modifier
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.padding(horizontal = 18.dp, vertical = 22.dp).imePadding().verticalScroll(rememberScrollState())) {
        PageTitle("Videos", "Anime trailers, openings and memorable scenes")
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search YouTube...") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) onSearch(query) })
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = { if (query.isNotBlank()) onSearch(query) }, enabled = query.isNotBlank()) {
            Text("Search YouTube")
        }
        Spacer(Modifier.height(20.dp))
        // Every YouTube search generated by Varesa must use the exact query "anime"
        // (VARESA_SPECIFICATION.md §2, DISCOVERY_POLICY.md §6).
        Card(
            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp).clickable { onSearch("") },
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = scheme.surface)
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("▷", color = scheme.primary, fontSize = 20.sp)
                Spacer(Modifier.width(12.dp))
                Text("Open anime search on YouTube", color = scheme.onSurface, modifier = Modifier.weight(1f))
                Text("Open", color = scheme.primary, fontSize = 12.sp)
            }
        }
        val trailers = anime.filter { it.videoId.isNotBlank() }.distinctBy { it.videoId }.map { anime ->
            Video(
                id = anime.videoId,
                title = anime.title,
                channel = "Kitsu",
                thumbnailUrl = "https://img.youtube.com/vi/${anime.videoId}/mqdefault.jpg",
                description = anime.description.ifBlank { null },
                videoUrl = "https://www.youtube.com/watch?v=${anime.videoId}"
            )
        }
        if (trailers.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text("OFFICIAL VIDEO PREVIEWS", color = scheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            trailers.forEach { video ->
                val isSaved = savedVideos.any { it.id == video.id }
                val isQueued = videoQueue.any { it.id == video.id }
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp).clickable {
                        onOpenVideo(video)
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = scheme.surface)
                ) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        AnimeArtwork(
                            url = video.thumbnailUrl ?: "https://img.youtube.com/vi/${video.id}/mqdefault.jpg",
                            description = "YouTube preview for ${video.title}",
                            modifier = Modifier.width(132.dp).height(74.dp).clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(video.title, color = scheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 2)
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (video.channel?.isNotBlank() == true) {
                                    Text(video.channel, color = scheme.onSurfaceVariant, fontSize = 10.sp, maxLines = 1)
                                }
                                Text(if (isSaved) "Saved" else "Save", color = scheme.primary, fontSize = 10.sp)
                                Text(if (isQueued) "Queued" else "Queue", color = scheme.primary, fontSize = 10.sp)
                            }
                        }
                        TextButton(
                            onClick = { onOpenVideo(video) },
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("Open", color = scheme.primary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Catalogue video previews open in an in-app detail view. Broad YouTube search results open in "
                + "YouTube or your browser. Showing general YouTube search results inside Varesa requires a "
                + "YouTube Data API key; no key is included in this app. The search query is always exactly "
                + "\"anime\".",
            color = scheme.onSurfaceVariant,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun SavedPage(
    saved: List<Anime>,
    onRemove: (Anime) -> Unit,
    onOpen: (Anime) -> Unit,
    collections: Map<String, List<Anime>>,
    onAddToCollection: (Anime) -> Unit,
    onCreateCollection: () -> Unit,
    onDeleteCollection: (String) -> Unit,
    onRemoveFromCollection: (String, Anime) -> Unit,
    modifier: Modifier
) {
    val scheme = MaterialTheme.colorScheme
    var selectedCollection by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDeleteCollection by remember { mutableStateOf(false) }
    val chosenCollection = selectedCollection?.takeIf { it in collections }
    val visibleAnime = chosenCollection?.let { collections[it].orEmpty() } ?: saved
    LazyColumn(
        modifier.padding(horizontal = 18.dp),
        contentPadding = PaddingValues(top = 22.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item { PageTitle("Saved", "Favourites and your own collections") }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(chosenCollection == null, { selectedCollection = null }, label = { Text("Favourites (${saved.size})") })
                collections.forEach { (name, anime) ->
                    FilterChip(chosenCollection == name, { selectedCollection = name }, label = { Text("$name (${anime.size})") })
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(chosenCollection ?: "FAVOURITES", color = VaresaViolet, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.weight(1f))
                if (chosenCollection != null) TextButton(onClick = { confirmDeleteCollection = true }) { Text("Delete collection") }
                TextButton(onClick = onCreateCollection) { Text("＋ New collection") }
            }
        }
        if (confirmDeleteCollection && chosenCollection != null) item {
            AlertDialog(
                onDismissRequest = { confirmDeleteCollection = false },
                title = { Text("Delete $chosenCollection?") },
                text = { Text("This removes the collection and its entries. Favourites are not affected.") },
                confirmButton = {
                    TextButton(onClick = {
                        onDeleteCollection(chosenCollection)
                        selectedCollection = null
                        confirmDeleteCollection = false
                    }) { Text("Delete") }
                },
                dismissButton = { TextButton(onClick = { confirmDeleteCollection = false }) { Text("Cancel") } }
            )
        }
        if (visibleAnime.isEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = scheme.surface)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Text(if (chosenCollection == null) "Nothing saved yet" else "This collection is empty", color = scheme.onSurface, fontWeight = FontWeight.Bold)
                        Text(
                            if (chosenCollection == null) "Open Discover and save an anime to keep it here."
                            else "Open an anime and add it to this collection.",
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                    }
                }
            }
        } else {
            items(visibleAnime, key = { "${chosenCollection.orEmpty()}_${it.id}" }) { anime ->
                AnimeCard(
                    anime = anime,
                    saved = true,
                    onSave = { onRemove(anime) },
                    onOpen = { onOpen(anime) },
                    compact = false,
                    showSave = false,
                    onAddToCollection = { onAddToCollection(anime) }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onAddToCollection(anime) }) { Text("Add to collection") }
                    TextButton(onClick = {
                        if (chosenCollection == null) onRemove(anime) else onRemoveFromCollection(chosenCollection, anime)
                    }) { Text(if (chosenCollection == null) "Remove favourite" else "Remove from collection") }
                }
            }
        }
        item { Text("Favourites and collections are stored on this device.", color = scheme.onSurfaceVariant, fontSize = 11.sp) }
    }
}

/** A Genshin character entity together with its rights-reviewed media assets. */
private data class CharacterItem(val entity: ContentEntity, val assets: List<MediaAsset>)

@Composable
private fun CharactersPage(
    search: String,
    onSearch: (String) -> Unit,
    items: List<CharacterItem>,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onLoadMore: (Int) -> Unit,
    onOpenCharacter: (CharacterItem) -> Unit,
    rightsService: MediaRightsService,
    modifier: Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val now = System.currentTimeMillis()
    Column(modifier.padding(horizontal = 16.dp, vertical = 22.dp).imePadding().verticalScroll(rememberScrollState())) {
        PageTitle("Characters", "Genshin characters from Wikimedia Commons")
        OutlinedTextField(
            value = search,
            onValueChange = onSearch,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search characters...") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { /* debounced by LaunchedEffect */ }),
            trailingIcon = {
                if (search.isNotBlank()) TextButton(onClick = { onSearch("") }) { Text("Clear") }
            }
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("GENSHIN CHARACTERS", color = scheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRefresh) { Text("Refresh") }
        }
        if (error != null && items.isEmpty()) {
            ErrorCard(error, onRefresh)
        }
        when {
            loading && items.isEmpty() -> LoadingMessage("Loading characters...")
            error != null && items.isEmpty() -> ErrorCard(error, onRefresh)
            items.isEmpty() -> EmptyMessage("No characters found. Try searching for a character name.")
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(items, key = { it.entity.id.value }) { character ->
                    val displayable = rightsService.assetsPermittedForDisplay(character.assets, now)
                    val reviewed = character.assets.any { it.permissions.reviewStatus == RightsReviewStatus.VERIFIED }
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onOpenCharacter(character) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = scheme.surface)
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            if (displayable.isNotEmpty()) {
                                val primary = displayable.first()
                                AnimeArtwork(
                                    url = primary.mediaUrl.value,
                                    description = "${character.entity.display.title} artwork",
                                    modifier = Modifier.fillMaxWidth().height(160.dp),
                                    contentScale = ContentScale.Crop
                                )
                                primary.attribution.let { attr ->
                                    if (attr.creator != null || attr.credit != null || attr.sourceName != null) {
                                        Text(
                                            buildString {
                                                append("by ")
                                                append(attr.creator ?: attr.sourceName ?: "unknown")
                                            },
                                            color = scheme.onSurfaceVariant,
                                            fontSize = 9.sp,
                                            modifier = Modifier.padding(top = 2.dp, start = 8.dp, end = 8.dp),
                                            maxLines = 1
                                        )
                                    }
                                }
                                primary.license.let { lic ->
                                    if (lic.name != null) {
                                        Text(humanReadableLicence(lic.name), color = scheme.primary, fontSize = 9.sp, modifier = Modifier.padding(top = 1.dp, start = 8.dp, end = 8.dp), maxLines = 1)
                                    }
                                }
                            } else {
                                RightsPendingCard(reviewed = reviewed, assets = character.assets, modifier = Modifier.fillMaxWidth().height(160.dp))
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(character.entity.display.title, Modifier.weight(1f).padding(vertical = 8.dp, horizontal = 8.dp), color = scheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(
    appearanceMode: String,
    onAppearanceMode: (String) -> Unit,
    accentColor: String?,
    onAccentColor: (String?) -> Unit,
    catalogSort: String,
    onCatalogSort: (String) -> Unit,
    compactCards: Boolean,
    onCompactCards: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    modifier: Modifier
) {
    val scheme = MaterialTheme.colorScheme
    LazyColumn(modifier.padding(horizontal = 18.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 24.dp)) {
        item { PageTitle("Settings", "Shape your Varesa experience") }
        item {
            Text("APPEARANCE", color = scheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(appearanceMode == "light", { onAppearanceMode("light") }, label = { Text("Light") })
                FilterChip(appearanceMode == "dark", { onAppearanceMode("dark") }, label = { Text("Dark") })
                FilterChip(appearanceMode == "system", { onAppearanceMode("system") }, label = { Text("System") })
            }
            Text("Follows the system day/night theme when set to System.", color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            accentColorRow(accentColor, onAccentColor)
            SettingRow("Compact catalogue cards", "Show more information in less space", compactCards, onCompactCards)
        }
        item {
            Text("CATALOGUE ORDER", color = scheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(catalogSort == "popular", { onCatalogSort("popular") }, label = { Text("Popular") })
                FilterChip(catalogSort == "recent", { onCatalogSort("recent") }, label = { Text("Recently added") })
            }
        }
        item {
            Text("STORAGE", color = scheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
            Card(colors = CardDefaults.cardColors(containerColor = scheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("Cached catalogue and artwork", color = scheme.onSurface, fontWeight = FontWeight.SemiBold)
                    Text("Clear saved catalogue snapshots and refresh from Kitsu. Artwork cache is managed automatically by Android.", color = scheme.onSurfaceVariant, fontSize = 12.sp)
                    TextButton(onClick = onClearCache) { Text("Clear catalogue cache and refresh") }
                }
            }
        }
        item {
            Card(Modifier.padding(top = 20.dp), colors = CardDefaults.cardColors(containerColor = scheme.surface)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Data and attribution", color = scheme.onSurface, fontWeight = FontWeight.Bold)
                    Text("Anime details and artwork are provided by Kitsu’s public API. Varesa is independent and is not affiliated with Kitsu. Tapping a catalogue item opens its Kitsu source page.", color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    Text("Public catalogue reads need no API key. Private account features are not enabled.", color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
        item { Text("Varesa 1.0.0", color = scheme.onSurfaceVariant, fontSize = 11.sp, modifier = Modifier.padding(top = 18.dp)) }
    }
}

@Composable
private fun SettingRow(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = scheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = scheme.onSurfaceVariant, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

@Composable
private fun accentColorRow(accentColor: String?, onAccentColor: (String?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text("ACCENT COLOUR", color = scheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        accentChip("Default", null, accentColor, onAccentColor)
        accentChip("Violet", "#B58AFF", accentColor, onAccentColor)
        accentChip("Rose", "#E57373", accentColor, onAccentColor)
        accentChip("Emerald", "#66BB6A", accentColor, onAccentColor)
        accentChip("Amber", "#FFCA28", accentColor, onAccentColor)
    }
    Text("Choose a manual accent colour, or Default to use the dynamic wallpaper colour on supported devices.", color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
}

@Composable
private fun accentChip(label: String, hex: String?, selected: String?, onAccentColor: (String?) -> Unit) {
    FilterChip(selected == hex, { onAccentColor(hex) }, label = { Text(label) })
}

@Composable
private fun AnimeCard(
    anime: Anime,
    saved: Boolean,
    onSave: () -> Unit,
    onOpen: () -> Unit,
    compact: Boolean,
    showSave: Boolean = true,
    onAddToCollection: () -> Unit = {}
) {
    val scheme = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).clickable { onOpen() },
        shape = RoundedCornerShape(17.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface)
    ) {
        Row(Modifier.padding(11.dp), verticalAlignment = Alignment.Top) {
            AnimeArtwork(
                url = anime.imageUrl,
                description = "${anime.title} cover art",
                modifier = Modifier.width(if (compact) 68.dp else 88.dp).height(if (compact) 96.dp else 124.dp).clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(anime.title, color = scheme.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                Text(listOfNotNull(anime.genres.take(2).joinToString(" · ").ifBlank { null }, anime.year).joinToString("  •  "), color = scheme.primary, fontSize = 10.sp)
                if (!compact) {
                    Spacer(Modifier.height(5.dp))
                    Text(anime.description.ifBlank { "No synopsis is available yet." }, color = scheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 3)
                }
                if (showSave) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onSave, contentPadding = PaddingValues(0.dp)) { Text(if (saved) "♥ Saved" else "♡ Save") }
                        TextButton(onClick = onAddToCollection, contentPadding = PaddingValues(start = 8.dp, end = 0.dp)) { Text("＋ Collection") }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingMessage(message: String) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(color = scheme.primary, modifier = Modifier.size(32.dp))
        Spacer(Modifier.height(10.dp))
        Text(message, color = scheme.onSurfaceVariant, fontSize = 13.sp)
    }
}

/**
 * Artwork image with a built-in retry. Coil loads a suitable thumbnail-scale URL;
 * on failure the user can retry instead of being stuck with a broken image box.
 */
@Composable
private fun AnimeArtwork(url: String, description: String, modifier: Modifier, contentScale: ContentScale) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var loadKey by remember { mutableIntStateOf(0) }
    var failed by remember(loadKey) { mutableStateOf(false) }
    Box(modifier.background(scheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (url.isNotBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(url).crossfade(true).build(),
                contentDescription = description,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                placeholder = ColorPainter(scheme.surfaceVariant),
                error = ColorPainter(scheme.surfaceVariant),
                onError = { failed = true },
                onSuccess = { failed = false }
            )
        }
        if (url.isNotBlank() && failed) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Artwork unavailable", color = scheme.onSurfaceVariant, fontSize = 10.sp)
                TextButton(onClick = { loadKey++; failed = false }) { Text("Retry") }
            }
        }
    }
}

@Composable
private fun ErrorCard(message: String, retry: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Card(colors = CardDefaults.cardColors(containerColor = scheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Could not load content", color = scheme.onSurface, fontWeight = FontWeight.Bold)
            Text(message, color = scheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(top = 5.dp))
            TextButton(onClick = retry) { Text("Try again") }
        }
    }
}

@Composable
private fun EmptyMessage(message: String) {
    val scheme = MaterialTheme.colorScheme
    Text(message, color = scheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 18.dp))
}

@Composable
private fun Attribution() {
    val scheme = MaterialTheme.colorScheme
    Text("Catalogue data and artwork provided by Kitsu. Tap a title to open its source page.", color = scheme.onSurfaceVariant, fontSize = 10.sp, modifier = Modifier.padding(top = 12.dp, bottom = 12.dp))
}

@Composable
private fun AnimeDetailDialog(
    anime: Anime,
    imageOnly: Boolean,
    onViewImage: () -> Unit,
    onDismiss: () -> Unit,
    onOpenSource: () -> Unit,
    isSaved: Boolean,
    onToggleSaved: () -> Unit,
    onAddToCollection: () -> Unit,
    onDownload: () -> Unit,
    downloadState: DownloadState?,
    rightsService: MediaRightsService
) {
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val scheme = MaterialTheme.colorScheme
    val assets = anime.toNormalizedRecord().assets
    val displayable = rightsService.assetsPermittedForDisplay(assets, now)
    val primaryAsset = displayable.firstOrNull { it.kind == MediaKind.COVER || it.kind == MediaKind.POSTER }
        ?: displayable.firstOrNull()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        if (imageOnly) {
            var scale by remember(anime.id) { mutableStateOf(1f) }
            var offsetX by remember(anime.id) { mutableStateOf(0f) }
            var offsetY by remember(anime.id) { mutableStateOf(0f) }
            var imageIndex by remember(anime.id) { mutableIntStateOf(displayable.indexOfFirst { it == primaryAsset }.coerceAtLeast(0)) }
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                val current = displayable.getOrNull(imageIndex)
                val imageUrl = current?.mediaUrl?.value
                    ?: anime.coverUrl.ifBlank { anime.imageUrl }
                if (current != null) {
                    Column(Modifier.fillMaxWidth().fillMaxHeight()) {
                        AsyncImage(
                            model = ImageRequest.Builder(context).data(imageUrl).crossfade(true).build(),
                            contentDescription = "Full screen artwork for ${anime.title}",
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(0.82f)
                                .pointerInput(anime.id) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        scale = (scale * zoom).coerceIn(1f, 5f)
                                        offsetX += pan.x
                                        offsetY += pan.y
                                    }
                                }.graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = offsetX
                                    translationY = offsetY
                                },
                            contentScale = ContentScale.Fit,
                            placeholder = ColorPainter(Color(0xFF211E2C)),
                            error = ColorPainter(Color(0xFF211E2C))
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(
                                onClick = { if (imageIndex > 0) imageIndex-- },
                                enabled = imageIndex > 0
                            ) { Text("‹ Previous") }
                            Text(
                                "${imageIndex + 1} / ${displayable.size}",
                                color = Color.White,
                                fontSize = 12.sp,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                            TextButton(
                                onClick = { if (imageIndex < displayable.size - 1) imageIndex++ },
                                enabled = imageIndex < displayable.size - 1
                            ) { Text("Next ›") }
                        }
                        Text(current.kind.name.replace('_', ' ').capitalize(), color = Color.White, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                        current.attribution.let { attr ->
                            val byline = buildList<String>() {
                                if (attr.creator?.isNotBlank() == true) add("Creator: ${attr.creator}")
                                if (attr.credit?.isNotBlank() == true) add("Credit: ${attr.credit}")
                                if (attr.sourceName?.isNotBlank() == true) add("Source: ${attr.sourceName}")
                            }
                            if (byline.isNotEmpty()) {
                                Text(byline.joinToString(" · "), color = Color(0xFFE4E1EA), fontSize = 10.sp, maxLines = 2, modifier = Modifier.padding(start = 24.dp, top = 2.dp, end = 24.dp))
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp)) {
                    Text("Close", color = Color.White)
                }
                Text(anime.title, color = Color.White, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(20.dp))
            }
        } else {
            Card(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.96f).statusBarsPadding().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 8.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.fillMaxSize()) {
                    Box {
                        val heroUrl = primaryAsset?.mediaUrl?.value
                            ?: anime.coverUrl.ifBlank { anime.imageUrl }
                        AsyncImage(
                            model = ImageRequest.Builder(context).data(heroUrl).crossfade(true).build(),
                            contentDescription = "${anime.title} artwork; tap to view fullscreen",
                            modifier = Modifier.fillMaxWidth().height(240.dp).clickable(onClick = onViewImage),
                            contentScale = ContentScale.Crop,
                            placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceVariant),
                            error = ColorPainter(MaterialTheme.colorScheme.surfaceVariant)
                        )
                        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                            Text("Close")
                        }
                    }
                    if (displayable.isNotEmpty()) {
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)
                        ) {
                            Text(anime.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Text(
                                listOf(anime.genres.take(4).joinToString(" · ").ifBlank { null }, anime.year)
                                    .filterNotNull().joinToString("  •  "),
                                color = VaresaViolet,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 5.dp)
                            )
                            Text(
                                "Details and artwork from Kitsu.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(top = 18.dp)
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                "ARTWORK & ASSETS",
                                color = VaresaViolet,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 10.dp, bottom = 8.dp)
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(
                                    items = displayable,
                                    key = { it.id.remoteId }
                                ) { asset ->
                                    Column(Modifier.width(132.dp)) {
                                        AnimeArtwork(
                                            url = asset.mediaUrl.value,
                                            description = "${anime.title} ${asset.kind.name.lowercase()}",
                                            modifier = Modifier.width(132.dp).height(84.dp).clip(RoundedCornerShape(10.dp)).clickable { onViewImage() },
                                            contentScale = ContentScale.Crop
                                        )
                                        Text(asset.kind.name.replace('_', ' ').capitalize(), color = VaresaViolet, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
                                        asset.attribution.let { attr ->
                                            if (attr.creator?.isNotBlank() == true || attr.sourceName?.isNotBlank() == true) {
                                                Text(
                                                    "by ${attr.creator ?: attr.sourceName}",
                                                    color = scheme.onSurfaceVariant,
                                                    fontSize = 9.sp,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(top = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            displayable.forEach { asset ->
                                AssetPresentation(
                                    asset = asset,
                                    text = MaterialTheme.colorScheme.onSurface,
                                    muted = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)
                        ) {
                            Text(anime.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Text(
                                listOf(anime.genres.take(4).joinToString(" · ").ifBlank { null }, anime.year)
                                    .filterNotNull().joinToString("  •  "),
                                color = VaresaViolet,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 5.dp)
                            )
                            Text(anime.description, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 14.dp))
                            Text(
                                "No rights-verified artwork is available for this title yet.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(top = 18.dp)
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TextButton(onClick = onToggleSaved) { Text(if (isSaved) "♥ Favourited" else "♡ Favourite") }
                        TextButton(onClick = onAddToCollection) { Text("＋ Collection") }
                        TextButton(
                            onClick = onDownload,
                            enabled = downloadState == null || downloadState == DownloadState.Idle || downloadState == DownloadState.Success
                        ) {
                            when (downloadState) {
                                DownloadState.Loading -> Text("⬇ Downloading…")
                                DownloadState.Success -> Text("⬇ Downloaded")
                                else -> Text("⬇ Download")
                            }
                        }
                        TextButton(onClick = onOpenSource) { Text("Kitsu source") }
                    }
                }
            }
        }
    }
}

/** Detail sheet for a Genshin character discovered via Wikimedia Commons. */
@Composable
private fun CharacterDetailDialog(
    character: CharacterItem,
    onDismiss: () -> Unit,
    rightsService: MediaRightsService
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val now = System.currentTimeMillis()
    val entity = character.entity
    val displayable = rightsService.assetsPermittedForDisplay(character.assets, now)
    val primary = displayable.firstOrNull()
    val additional = displayable.drop(1)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Box(
                Modifier.fillMaxWidth().height(260.dp).background(scheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (primary != null) {
                    AnimeArtwork(
                        url = primary.mediaUrl.value,
                        description = "${entity.display.title} artwork",
                        modifier = Modifier.fillMaxWidth().fillMaxHeight().clip(RoundedCornerShape(20.dp)),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text("No artwork available", color = scheme.onSurfaceVariant, fontSize = 12.sp)
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Text("Close")
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(entity.display.title, color = scheme.onSurface, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Genshin character · Wikimedia Commons", color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            primary?.attribution?.let { attr ->
                val parts = buildList<String>() {
                    if (attr.creator?.isNotBlank() == true) add("Creator: ${attr.creator}")
                    if (attr.credit?.isNotBlank() == true) add("Credit: ${attr.credit}")
                    if (attr.sourceName?.isNotBlank() == true) add("Source: ${attr.sourceName}")
                }
                if (parts.isNotEmpty()) {
                    Text(parts.joinToString(" · "), color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                }
            }
            primary?.license?.let { lic ->
                if (lic.name?.isNotBlank() == true) {
                    Text(
                        "Licence: ${humanReadableLicence(lic.name)}${lic.url?.let { " · $it" } ?: ""}",
                        color = scheme.primary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
            if (additional.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text("MORE ARTWORK", color = scheme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    additional.forEach { asset ->
                        Column(Modifier.width(110.dp)) {
                            AnimeArtwork(
                                url = asset.mediaUrl.value,
                                description = "${entity.display.title} ${asset.kind.name.lowercase()}",
                                modifier = Modifier.width(110.dp).height(72.dp).clip(RoundedCornerShape(12.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Text(asset.kind.name.replace('_', ' ').capitalize(), color = scheme.onSurfaceVariant, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            primary?.canonicalSourceUrl?.let { sourceUrl ->
                TextButton(
                    onClick = { openUrl(context, sourceUrl.value) },
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp, bottom = 4.dp)
                ) {
                    Text("View source on Wikimedia Commons")
                }
            }
            Text(
                "Artwork is community-uploaded to Wikimedia Commons and is not official HoYoverse artwork. " +
                    "Rights are verified per image before display.",
                color = scheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                lineHeight = 16.sp,
                maxLines = 3
            )
        }
    }
}

/** In-app detail sheet for a catalogue video. Never likes or plays on the user's behalf. */
@Composable
private fun VideoDetailDialog(
    video: Video,
    onDismiss: () -> Unit,
    savedVideos: List<Video>,
    onSaveVideo: (Video) -> Unit,
    videoQueue: List<Video>,
    onAddToQueue: (Video) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
    watchedVideos: Set<String>,
    onToggleWatched: (String) -> Unit
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val isSaved = savedVideos.any { it.id == video.id }
    val isQueued = videoQueue.any { it.id == video.id }
    val isWatched = video.id in watchedVideos

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Box(
                Modifier.fillMaxWidth().height(180.dp).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                val thumbnail = video.thumbnailUrl ?: "https://img.youtube.com/vi/${video.id}/mqdefault.jpg"
                AnimeArtwork(
                    url = thumbnail,
                    description = "Thumbnail for ${video.title}",
                    modifier = Modifier.fillMaxWidth().fillMaxHeight().clip(RoundedCornerShape(16.dp)),
                    contentScale = ContentScale.Crop
                )
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Text("Close")
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(video.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (video.channel?.isNotBlank() == true) {
                Text(video.channel, color = scheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
            }
            video.description?.takeIf { it.isNotBlank() }?.let { description ->
                Spacer(Modifier.height(12.dp))
                Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 20.sp)
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlexibleTextButton(
                    onClick = { onSaveVideo(video) },
                    text = if (isSaved) "♥ Saved" else "♡ Save",
                )
                FlexibleTextButton(
                    onClick = {
                        if (isQueued) onRemoveFromQueue(video.id) else onAddToQueue(video)
                    },
                    text = if (isQueued) "✓ Queued" else "➕ Queue",
                )
                FlexibleTextButton(
                    onClick = { onToggleWatched(video.id) },
                    text = if (isWatched) "✓ Watched" else "○ Mark watched",
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { openUrl(context, video.videoUrl) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Open in YouTube")
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Videos play on YouTube. Varesa does not like videos on your behalf, download videos, "
                + "or offer offline playback unless the media licence explicitly permits it.",
                color = scheme.onSurfaceVariant,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                maxLines = 3
            )
        }
    }
}

@Composable
private fun FlexibleTextButton(onClick: () -> Unit, text: String) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 6.dp)) {
        Text(text)
    }
}

@Composable
private fun AssetPresentation(
    asset: MediaAsset,
    text: Color,
    muted: Color
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                asset.kind.name.replace('_', ' ').capitalize(),
                color = VaresaViolet,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(110.dp)
            )
            AnimeArtwork(
                url = asset.mediaUrl.value,
                description = "${asset.kind.name.lowercase()} media asset",
                modifier = Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(6.dp)),
                contentScale = ContentScale.Crop
            )
        }
        asset.attribution.let { attr ->
            val parts = buildList<String>() {
                if (attr.creator?.isNotBlank() == true) add("Creator: ${attr.creator}")
                if (attr.credit?.isNotBlank() == true) add("Credit: ${attr.credit}")
                if (attr.sourceName?.isNotBlank() == true) add("Source: ${attr.sourceName}")
            }
            if (parts.isNotEmpty()) {
                Text(parts.joinToString(" · "), color = muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        asset.license.let { lic ->
            if (lic.name?.isNotBlank() == true) {
                val urlPart = if (lic.url != null) " · ${lic.url.value}" else ""
                Text(
                    "Licence: ${lic.name}$urlPart",
                    color = VaresaViolet,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun CreateCollectionDialog(
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    val duplicate = existingNames.any { it.equals(name.trim(), ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New collection") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(40) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Collection name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done)
                )
                if (duplicate) Text("A collection with this name already exists.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(name) }, enabled = name.isNotBlank() && !duplicate) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun CollectionPickerDialog(
    anime: Anime,
    collections: Map<String, List<Anime>>,
    onDismiss: () -> Unit,
    onCreateCollection: () -> Unit,
    onAdd: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to collection") },
        text = {
            Column {
                Text(anime.title, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                if (collections.isEmpty()) {
                    Text("Create a collection to organize your saved anime.", modifier = Modifier.padding(top = 12.dp))
                } else {
                    Column(Modifier.height(220.dp).verticalScroll(rememberScrollState())) {
                        collections.forEach { (name, items) ->
                            val alreadyAdded = items.any { it.id == anime.id }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("$name (${items.size})", modifier = Modifier.weight(1f), maxLines = 1)
                                TextButton(onClick = { onAdd(name) }, enabled = !alreadyAdded) {
                                    Text(if (alreadyAdded) "Added" else "Add")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onCreateCollection) { Text("＋ New collection") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

private fun openUrl(context: Context, url: String) {
    if (url.isBlank()) return
    launchExternal(context, Uri.parse(url))
}

private fun openYoutube(context: Context) {
    launchExternal(context, Uri.parse(youtubeSearchUrl()))
}

private fun launchExternal(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW, uri)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // The app remains usable when no browser or compatible handler is installed.
    }
}

/** Page size hint mapped to each provider's native max page size (Kitsu caps at 20). */
private fun catalogSortPageSize(sort: String): Int = 20

/** Converts a Commons-style licence short name into a human-readable label. */
private fun humanReadableLicence(name: String?): String {
    val lower = (name ?: "").lowercase()
    return when {
        lower.contains("cc0") -> "CC0 (Public Domain Dedication)"
        lower.contains("cc by-sa") -> "Creative Commons Attribution-ShareAlike"
        lower.contains("cc by-nd") -> "Creative Commons Attribution-NoDerivatives"
        lower.contains("cc by-nc-nd") -> "Creative Commons Attribution-NonCommercial-NoDerivatives"
        lower.contains("cc by-nc-sa") -> "Creative Commons Attribution-NonCommercial-ShareAlike"
        lower.contains("cc by-nc") -> "Creative Commons Attribution-NonCommercial"
        lower.contains("cc by") -> "Creative Commons Attribution"
        lower.contains("public domain") -> "Public Domain"
        else -> name ?: "Unspecified licence"
    }
}

/** Download status for offline artwork. */
sealed interface DownloadState {
    object Idle : DownloadState
    object Loading : DownloadState
    object Success : DownloadState
    data class Failure(val message: String) : DownloadState
}
