package org.phoenicx.nova.ui.screens

import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import androidx.compose.runtime.snapshotFlow
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.tv.WatchNext
import org.phoenicx.nova.data.Item
import org.phoenicx.nova.player.Launcher
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.components.BackdropLayer
import org.phoenicx.nova.ui.components.CenterMessage
import org.phoenicx.nova.ui.components.EdgeScroll
import org.phoenicx.nova.ui.components.LandscapeCard
import org.phoenicx.nova.ui.components.MetaRow
import org.phoenicx.nova.ui.components.NovaButton
import org.phoenicx.nova.ui.components.NovaLoader
import org.phoenicx.nova.ui.components.PosterCard
import org.phoenicx.nova.ui.components.SectionTitle
import org.phoenicx.nova.ui.components.TopNav
import org.phoenicx.nova.ui.components.api
import org.phoenicx.nova.ui.theme.UiScale
import org.phoenicx.nova.ui.theme.Lay
import org.phoenicx.nova.ui.theme.Nova
import org.phoenicx.nova.ui.theme.NovaType

data class HomeRow(
    val key: String,
    val title: String,
    val items: List<Item>,
    val landscape: Boolean,
    val playOnClick: Boolean,
)

/** Lives for the whole session so Home keeps its place when you come back. */
class HomeState(private val tv: Boolean = NovaApp.instance.isTv) {
    var loaded by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var featured by mutableStateOf<List<Item>>(emptyList())
    var rows by mutableStateOf<List<HomeRow>>(emptyList())
    var heroIndex by mutableIntStateOf(0)
    var heroMode by mutableStateOf(true)
    var focusedItem by mutableStateOf<Item?>(null)
    var focusedRow by mutableIntStateOf(0)
    var lastFocusKey: String? = null
    val listState = LazyListState()
    val rowStates = mutableMapOf<String, LazyListState>()
    var lastRefresh = 0L
    private var lastCatalogRefresh = 0L

    fun rowState(key: String) = rowStates.getOrPut(key) { LazyListState() }

    private var refreshing by mutableStateOf(false)
    private val retryRows = androidx.compose.runtime.mutableStateMapOf<String, Catalog>()
    val retries get() = if (refreshing) emptyList() else order.mapNotNull { key ->
        retryRows[key]?.let { key to it.title }
    }
    // Only publish a catalog read if a later playback save has not already won.
    private var lastResumeRevision = 0L

    suspend fun retry(key: String) {
        val row = retryRows[key] ?: return
        if (refreshing) return
        refreshing = true
        try {
            val revision = lastResumeRevision
            progressive(listOf(row.request)) { _, result ->
                if (key == "resume" && revision != lastResumeRevision) return@progressive
                publish(key, result)
                if (result != null) retryRows.remove(key)
            }
        } finally { refreshing = false }
    }
    private suspend fun runRows(batch: List<Catalog>) {
        val revision = lastResumeRevision
        progressive(batch.map { it.request }) { i, row ->
            val catalog = batch[i]
            if (catalog.key == "resume" && revision != lastResumeRevision) return@progressive
            publish(catalog.key, row)
            if (row == null) retryRows[catalog.key] = catalog else retryRows.remove(catalog.key)
        }
    }

    private val lanes = kotlinx.coroutines.sync.Semaphore(4)
    private var pagingReady by mutableStateOf(false)
    private var deferredRows by mutableStateOf<List<Catalog>>(emptyList())

    private suspend fun <T> fetch(block: suspend () -> T): T =
        if (!tv) block() else lanes.withPermit {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { block() }
        }

    suspend fun loadNearViewport() {
        // Keep the batch queued until completion so leaving Home never loses a page.
        snapshotFlow {
            // Cached rows below the refresh frontier stay visible, but must not block revalidation.
            if (!pagingReady || deferredRows.isEmpty()) return@snapshotFlow null
            val boundary = order.indexOf(deferredRows.first().key)
            val frontier = rows.count { order.indexOf(it.key) < boundary }
            val count = tvPageSize(deferredRows.size, frontier,
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1)
            if (count == 0) null else deferredRows.take(count)
        }.collect { batch ->
            if (batch != null && pagingReady) {
                runRows(batch)
                if (deferredRows.take(batch.size) == batch) deferredRows = deferredRows.drop(batch.size)
            }
        }
    }

    private val failed = mutableSetOf<String>()
    private var order by mutableStateOf(listOf("resume"))
    private data class Catalog(val key: String, val title: String, val request: suspend () -> HomeRow)

    private fun publish(key: String, row: HomeRow?, afterStop: Boolean = false) {
        if (row == null) {
            failed += key
            return
        }
        failed -= key
        if (key == "resume" && row.items.isNotEmpty()) {
            val previous = rows.firstOrNull { it.key == key }?.items?.firstOrNull()
            val newest = row.items.first()
            // LazyRow otherwise anchors the old visible ID, hiding a newly
            // prepended episode just beyond the left edge of the screen.
            if (afterStop || previous?.id != newest.id) {
                rowStates[key]?.requestScrollToItem(0)
                if (lastFocusKey?.startsWith("resume/") == true) {
                    lastFocusKey = "resume/${newest.id}"
                    focusedItem = newest
                }
            }
        }
        val focused = rows.getOrNull(focusedRow)?.key
        rows = (rows.filterNot { it.key == key } + listOfNotNull(row.takeIf { it.items.isNotEmpty() }))
            .sortedBy { order.indexOf(it.key) }
        focusedRow = rows.indexOfFirst { it.key == focused }.coerceAtLeast(0)
        if (rows.isNotEmpty()) loaded = true
    }

    internal fun applyPlayback(revision: Long, items: List<Item>): Boolean {
        if (revision <= lastResumeRevision) return false
        publish("resume", HomeRow("resume", "Continue Watching", items.distinctBy { it.id }, true, true), afterStop = true)
        retryRows.remove("resume")
        lastResumeRevision = revision
        return true
    }

    suspend fun afterPlayback(revision: Long, onCore: (WatchNext.Snapshot) -> Unit) {
        if (revision <= lastResumeRevision) return
        val server = api.server
        val user = api.userId
        // Refresh independently of slow discovery rows and Next Up.
        val items = try { api.resume(afterStop = true) } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                delay(750)
                if (server != api.server || user != api.userId) return
                try { api.resume(afterStop = true) } catch (e: CancellationException) { throw e }
                catch (_: Exception) { return }
            }
        if (server != api.server || user != api.userId || !applyPlayback(revision, items)) return
        onCore(WatchNext.Snapshot(server, user, items, rows.firstOrNull { it.key == "next" }?.items.orEmpty()))
    }

    suspend fun load(full: Boolean, onCore: (WatchNext.Snapshot) -> Unit = {}) {
        if (refreshing || (!full && System.currentTimeMillis() - lastRefresh < 2000)) return
        refreshing = true
        error = null
        try {
            coroutineScope {
                val server = api.server
                val user = api.userId
                val refreshAll = full || System.currentTimeMillis() - lastCatalogRefresh >= 900000L
                fun catalog(key: String, title: String, landscape: Boolean = false, play: Boolean = false,
                            block: suspend () -> List<Item>) = Catalog(key, title) {
                    fetch { HomeRow(key, title, block().filter { it.id.isNotBlank() }.distinctBy { it.id }, landscape, play) }
                }
                val core = listOf(
                    catalog("resume", "Continue Watching", true, true) { api.resume() },

                )
                launch {
                    runRows(core)
                    if (core.none { it.key in failed }) {
                        fun items(key: String) = rows.firstOrNull { it.key == key }?.items.orEmpty()
                        try {
                            val next = api.nextUp()
                            onCore(WatchNext.Snapshot(server, user, items("resume"), next))
                        }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* Keep the system launcher snapshot on outage. */ }
                    }
                }
                if (refreshAll || "hero" in failed) launch {
                    progressive(listOf<suspend () -> List<Item>>({ fetch { api.homeCatalog("hero").take(12) } })) { _, items ->
                        if (items == null) failed += "hero" else {
                            failed -= "hero"
                            featured = items
                            if (heroIndex >= items.size) heroIndex = 0
                            if (items.isNotEmpty()) loaded = true
                        }
                    }
                }
                val catalogs = listOf(
                    catalog("m", "Trending Movies") { api.homeCatalog("m") },
                    catalog("s", "Trending TV Shows") { api.homeCatalog("s") },
                    catalog("new", "New Movie Releases") { api.homeCatalog("new") },
                    catalog("episodes", "Latest TV Episodes", true) { api.homeCatalog("episodes") },
                    catalog("picks", "Recommended for You") { api.homeTopPicks() },
                    catalog("anime", "Popular Anime") { api.homeCatalog("anime") },
                    catalog("stream", "Recently Added to Streaming") { api.homeCatalog("stream") },
                    catalog("watchlist", "My Watchlist") { api.homeWatchlist() },
                    catalog("franchises", "Franchise Collections", true) { api.homeCatalog("franchises") },
                    catalog("genres", "Genre Collections", true) { api.homeCatalog("genres") },
                )
                val reloadLibraries = refreshAll || "libraries" in failed
                val libraries = launch {
                    if (reloadLibraries) {
                        try {
                            libsCache = fetch { api.libraries() }
                            failed -= "libraries"
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { failed += "libraries" }
                    }
                }
                order = (core + catalogs).map { it.key } + libsCache.map { "latest-${it.id}" }
                if (tv) kotlinx.coroutines.yield() // Enqueue Continue Watching, Next and hero first.
                val requested = catalogs.filter { refreshAll || it.key in failed }
                val page = if (tv && refreshAll) requested.take(3) else requested
                if (tv && refreshAll) {
                    pagingReady = false
                    deferredRows = requested.drop(page.size)
                }
                runRows(page)
                if (tv && loaded) pagingReady = true
                libraries.join()
                val extra = emptyList<Catalog>()
                order = (core + catalogs + extra).map { it.key }
                rows = rows.filter { it.key in order }
                if (tv) {
                    if (reloadLibraries) deferredRows = deferredRows.filterNot { it.key.startsWith("latest-") } + extra
                    else runRows(extra.filter { it.key in failed })
                    while (!loaded && deferredRows.isNotEmpty()) {
                        val batch = deferredRows.take(3)
                        runRows(batch)
                        deferredRows = deferredRows.drop(batch.size)
                    }
                    pagingReady = true
                } else runRows(extra.filter { refreshAll || it.key in failed || rows.none { row -> row.key == it.key } })
            }
            if (!loaded && failed.containsAll(listOf("resume", "hero"))) {
                error = "Couldn't reach your server"
            } else {
                loaded = true
                lastRefresh = System.currentTimeMillis()
                if (full || lastRefresh - lastCatalogRefresh >= 900000L) lastCatalogRefresh = lastRefresh
            }
        } finally { refreshing = false }
    }

    var libsCache by mutableStateOf<List<org.phoenicx.nova.data.Library>>(emptyList())
}


private const val HERO_INTERVAL_MS = 10000

@Composable
fun HomeScreen(nav: Navigator, state: HomeState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var group by remember { mutableStateOf<String?>(null) }
    group?.let { key ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { group = null }) {
            var members by remember(key) { mutableStateOf<List<Item>?>(null) }
            LaunchedEffect(key) {
                members = try { api.homeCatalog(key) } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { emptyList() }
            }
            androidx.compose.foundation.layout.Column(Modifier.background(Color(0xff12161d)).padding(20.dp)) {
                Text(key.drop(2), color = Color.White)
                if (members.isNullOrEmpty()) Text(if (members == null) "Loading…" else "Collection unavailable", color = Color.White)
                LazyRow {
                    itemsIndexed(members.orEmpty()) { _, film ->
                        PosterCard(film, onClick = { group = null; nav.push(Screen.Detail(film.id)) },
                            width = UiScale.posterWidth, showTitle = true)
                    }
                }
                NovaButton("Close", onClick = { group = null })
            }
        }
    }
    val fromNav = remember { nav.focusNavOnEnter }

    if (NovaApp.instance.isTv) LaunchedEffect(state) { state.loadNearViewport() }
    LaunchedEffect(state.libsCache) { nav.libraries.value = state.libsCache }
    LaunchedEffect(state) {
        if (!state.loaded) {
            state.load(full = true) { WatchNext.sync(context, it) }
            nav.libraries.value = state.libsCache
        }
        // Search & Add: only when the server has the Torvia plugin and this user may use it
        nav.refreshTorvia()
    }
    LaunchedEffect(state) {
        org.phoenicx.nova.player.ResumeRefresh.revision.collectLatest { revision ->
            if (revision > 0) state.afterPlayback(revision) { WatchNext.sync(context, it) }
        }
    }
    LifecycleResumeEffect(state) {
        if (state.loaded) {
            scope.launch {
                state.load(full = false) { WatchNext.sync(context, it) }
            }
        }
        onPauseOrDispose { }
    }

    if (!state.loaded) {
        Column(Modifier.fillMaxSize()) {
            TopNav(nav, Screen.Home)
            if (state.error != null) {
                CenterMessage("Can't reach the server", state.error) {
                    NovaButton("Try again", primary = true, onClick = { scope.launch { state.load(true); nav.libraries.value = state.libsCache } })
                    // No internet (travelling)? Your downloads still play
                    if (!NovaApp.instance.isTv && org.phoenicx.nova.download.Downloads.mine().any { it.done }) {
                        androidx.compose.foundation.layout.Spacer(Modifier.size(12.dp))
                        NovaButton("Watch downloads", Icons.Outlined.DownloadForOffline) { nav.push(Screen.Downloads) }
                    }
                }
            } else org.phoenicx.nova.ui.components.SkeletonHome()
        }
        return
    }

    val heroRequester = remember { FocusRequester() }
    val syncRequester = remember { FocusRequester() }
    val cardRequester = remember { FocusRequester() }
    val featured = state.featured
    val heroItem = featured.getOrNull(state.heroIndex)
    // true while focus is on the banner buttons or the top bar
    var heroArea by remember { mutableStateOf(state.heroMode) }

    fun goToHero() {
        scope.launch {
            state.listState.scrollToItem(0)
            delay(30)
            runCatching { heroRequester.requestFocus() }
        }
    }

    // Auto-rotate the banner, only while you're up in the banner area
    val slideProgress = remember { Animatable(0f) }
    var interactions by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.heroIndex, heroArea, featured.size, interactions) {
        slideProgress.snapTo(0f)
        if (!heroArea || featured.size < 2 || !NovaApp.instance.prefs.heroAutoRotate) return@LaunchedEffect
        slideProgress.animateTo(1f, tween(HERO_INTERVAL_MS, easing = LinearEasing))
        state.heroIndex = (state.heroIndex + 1) % featured.size
    }

    BackHandler(enabled = !heroArea) {
        heroArea = true
        state.heroMode = true
        goToHero()
    }

    var navHeightPx by remember { mutableIntStateOf(0) }
    // Phones and tablets: pull down to reload everything
    org.phoenicx.nova.ui.components.TouchRefresh({ state.load(full = true) { WatchNext.sync(context, it) }; nav.libraries.value = state.libsCache; nav.refreshTorvia() }, Modifier.fillMaxSize()) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heroH: Dp = if (Lay.phone) (maxHeight * 0.56f - 90.dp).coerceAtLeast(340.dp)
        else (maxHeight - 90.dp - 128.dp).coerceAtLeast(300.dp)
        BackdropLayer(
            heroItem?.let {
                if (NovaApp.instance.isTv) api.backdrop(it, context.resources.displayMetrics.widthPixels.coerceIn(960, 1920))
                else api.backdrop(it)
            },
            kenBurns = false,
            dim = if (heroArea) 0f else 0.5f,
            // Phone: the banner artwork scrolls away with the banner instead of staying behind the rows
            // Phone: the picture starts below the top menu (menu first, then the banner)
            modifier = if (!org.phoenicx.nova.NovaApp.instance.isTv) Modifier
                .then(if (Lay.phone) Modifier.padding(top = with(androidx.compose.ui.platform.LocalDensity.current) { navHeightPx.toDp() }) else Modifier)
                .graphicsLayer {
                val list = state.listState
                translationY = if (list.firstVisibleItemIndex == 0) -list.firstVisibleItemScrollOffset.toFloat() else -size.height
            } else Modifier,
        )

        Column(Modifier.fillMaxSize()) {
            // Top bar stays put, always reachable with UP
            Box(
                Modifier
                    .onSizeChanged { navHeightPx = it.height }
                    .onFocusChanged { if (it.hasFocus) { heroArea = true; state.heroMode = true } }
            ) {
                TopNav(nav, Screen.Home)
            }

            EdgeScroll(startMargin = 46.dp, endMargin = 24.dp) {
                LazyColumn(
                    state = state.listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 120.dp),
                ) {
                    item(key = "hero") {
                        if (heroItem != null) {
                          Box(Modifier.fillMaxWidth().height(heroH)) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .height(heroH)
                                    .onFocusChanged { if (it.hasFocus) { heroArea = true; state.heroMode = true } }
                                    // Touch: swipe the banner left / right to change the featured title
                                    .pointerInput(featured.size) {
                                        var drag = 0f
                                        detectHorizontalDragGestures(
                                            onDragStart = { drag = 0f },
                                            onHorizontalDrag = { _, dx -> drag += dx },
                                            onDragEnd = {
                                                if (featured.size > 1 && kotlin.math.abs(drag) > 60.dp.toPx()) {
                                                    state.heroIndex = if (drag < 0) (state.heroIndex + 1) % featured.size
                                                    else (state.heroIndex - 1 + featured.size) % featured.size
                                                    interactions++
                                                }
                                            },
                                        )
                                    }
                                    .padding(horizontal = Lay.side),
                                verticalArrangement = Arrangement.Bottom,
                            ) {
                                HeroInfo(heroItem)
                                Spacer(Modifier.height(18.dp))
                                Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    var focusedBtn by remember { mutableIntStateOf(0) }
                                    Row(
                                        Modifier.onPreviewKeyEvent { e ->
                                            if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp && !NovaApp.instance.isTv) {
                                                // UP from the banner buttons: the Watch together button (then the top bar)
                                                return@onPreviewKeyEvent runCatching { syncRequester.requestFocus() }.isSuccess
                                            }
                                            if (e.type != KeyEventType.KeyDown || featured.size < 2) return@onPreviewKeyEvent false
                                            when {
                                                e.key == Key.DirectionLeft && focusedBtn == 0 -> {
                                                    state.heroIndex = (state.heroIndex - 1 + featured.size) % featured.size
                                                    interactions++; true
                                                }
                                                e.key == Key.DirectionRight && focusedBtn == 2 -> {
                                                    state.heroIndex = (state.heroIndex + 1) % featured.size
                                                    interactions++; true
                                                }
                                                else -> false
                                            }
                                        },
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        val resume = heroItem.playbackPositionTicks > 0 && !heroItem.played
                                        NovaButton(
                                            if (resume) "Resume" else "Play", Icons.Filled.PlayArrow, primary = true,
                                            focusRequester = heroRequester, onFocused = { focusedBtn = 0 },
                                        ) { Launcher.play(context, scope, heroItem) }
                                        NovaButton("More Info", Icons.Outlined.Info, onFocused = { focusedBtn = 1 }) {
                                            nav.push(Screen.Detail(heroItem.id))
                                        }
                                        var fav by remember(heroItem.id) { mutableStateOf(heroItem.isFavorite) }
                                        NovaButton("", if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, onFocused = { focusedBtn = 2 }) {
                                            fav = !fav
                                            scope.launch { runCatching { api.setFavorite(heroItem.id, fav) } }
                                        }
                                    }
                                    if (!Lay.phone) {
                                        Spacer(Modifier.weight(1f))
                                        SlideIndicator(featured.size, state.heroIndex) { slideProgress.value }
                                    }
                                }
                                if (Lay.phone) {
                                    SlideIndicator(featured.size, state.heroIndex) { slideProgress.value }
                                    Spacer(Modifier.height(8.dp))
                                }
                            }
                            // Phones: Watch together (SyncPlay), small, top right of the banner (TV has it in the top bar)
                            if (!NovaApp.instance.isTv) org.phoenicx.nova.syncplay.SyncPlayButton(
                                item = null, compact = true, focusRequester = syncRequester,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = if (Lay.phone) 10.dp else 14.dp, end = Lay.side)
                                    .onFocusChanged { if (it.hasFocus) { heroArea = true; state.heroMode = true } }
                                    .onPreviewKeyEvent { e ->
                                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) {
                                            runCatching { heroRequester.requestFocus() }; true
                                        } else false
                                    },
                            )
                          }
                        } else {
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                    val playbackRows = state.rows.takeWhile { it.key == "resume" }.size
                    for (rowIndex in 0..state.rows.size) {
                        if (rowIndex == playbackRows) {
                            item(key = "home-search") {
                                LazyRow(contentPadding = PaddingValues(horizontal = Lay.side, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    item { NovaButton("Search movies and TV", onClick = { nav.push(Screen.Search) }) }
                                    item { NovaButton("Anime Hub", onClick = { nav.push(Screen.AnimeHub) }) }
                                }
                            }
                        }
                        val row = state.rows.getOrNull(rowIndex) ?: continue
                        item(key = row.key, contentType = if (row.landscape) "wide" else "poster") {
                        ContentRow(
                            row = row,
                            rowIndex = rowIndex,
                            state = state,
                            cardRequester = cardRequester,
                            onRowFocused = { heroArea = false; state.heroMode = false },
                            onClick = { item ->
                                if (row.key in setOf("genres", "franchises")) group = item.collectionType
                                else if (row.playOnClick) Launcher.play(context, scope, item)
                                else nav.push(Screen.Detail(item.id))
                            },
                        )
                        }
                    }
                    for ((key, title) in state.retries) {
                        item(key = "retry-$key") {
                            Box(Modifier.padding(horizontal = Lay.side, vertical = 8.dp)) {
                                NovaButton("Retry $title", onClick = { scope.launch { state.retry(key) } })
                            }
                        }
                    }
                    if (state.libsCache.isNotEmpty()) {
                        item(key = "home-libraries") {
                            Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                                SectionTitle("Libraries", Modifier.padding(start = Lay.side))
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = Lay.side, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    itemsIndexed(state.libsCache, key = { _, lib -> lib.id }) { _, lib ->
                                        NovaButton(lib.name, onClick = { nav.push(Screen.Lib(lib)) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }

    // Restore focus when coming back to Home (the top bar handles it when opened from the top bar)
    LaunchedEffect(state) {
        if (fromNav) return@LaunchedEffect
        delay(80)
        if (heroItem != null && (state.heroMode || state.lastFocusKey == null)) {
            runCatching { heroRequester.requestFocus() }
        } else if (runCatching { cardRequester.requestFocus() }.isFailure) {
            heroArea = true; state.heroMode = true; goToHero()
        }
    }
}

@Composable
private fun ContentRow(
    row: HomeRow,
    rowIndex: Int,
    state: HomeState,
    cardRequester: FocusRequester,
    onRowFocused: () -> Unit,
    onClick: (Item) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .onFocusChanged { if (it.hasFocus) { state.focusedRow = rowIndex; onRowFocused() } }
    ) {
        SectionTitle(row.title, Modifier.padding(start = Lay.side))
        EdgeScroll(Lay.side, Lay.side) {
            LazyRow(
                state = state.rowState(row.key),
                contentPadding = PaddingValues(horizontal = Lay.side, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(if (row.landscape) 18.dp else 16.dp),
            ) {
                itemsIndexed(row.items, key = { _, it -> it.id }) { _, item ->
                    val key = "${row.key}/${item.id}"
                    val req = if (state.lastFocusKey == key || (state.lastFocusKey == null && rowIndex == 0 && item.id == row.items.first().id)) cardRequester else null
                    val onFocused = {
                        state.focusedItem = item
                        state.lastFocusKey = key
                    }
                    if (row.landscape) {
                        LandscapeCard(item, onClick = { onClick(item) }, width = UiScale.landscapeWidth, focusRequester = req, onFocused = onFocused)
                    } else {
                        PosterCard(item, onClick = { onClick(item) }, width = UiScale.posterWidth, showTitle = true, focusRequester = req, onFocused = onFocused)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroInfo(item: Item) {
    AnimatedContent(
        targetState = item,
        transitionSpec = { fadeIn(tween(450)) togetherWith fadeOut(tween(200)) },
        label = "hero",
    ) { it ->
        Column(Modifier.widthIn(max = 620.dp)) {
            Text(
                if (it.isSeries) "✦  FEATURED SERIES" else "✦  FEATURED FILM",
                style = NovaType.Caption, color = Nova.Cyan,
            )
            Spacer(Modifier.height(10.dp))
            TitleOrLogo(it, maxLogoH = if (Lay.phone) 58.dp else 88.dp, maxLogoW = if (Lay.phone) 210.dp else 340.dp, big = true)
            Spacer(Modifier.height(14.dp))
            MetaRow(it)
            Spacer(Modifier.height(10.dp))
            Text(
                listOfNotNull(
                    it.genres.take(3).joinToString(" • ").takeIf { g -> g.isNotEmpty() },
                ).joinToString() ,
                style = NovaType.Label, color = Nova.Text,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                it.overview, style = NovaType.Body, color = Nova.TextDim,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun TitleOrLogo(item: Item, maxLogoH: Dp, maxLogoW: Dp, big: Boolean) {
    val logo = api.logo(item)
    var failed by remember(item.id) { mutableStateOf(logo == null) }
    if (!failed) {
        // Every logo is fitted inside the same frame (wide ones shrink, tall ones too), sitting on its bottom-left,
        // so the title never spills over the text around it. A soft shadow keeps light logos readable.
        Box(Modifier.width(maxLogoW).height(maxLogoH), contentAlignment = Alignment.BottomStart) {
        AsyncImage(
            model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                .data(logo).crossfade(350).build(),
            contentDescription = item.name,
            contentScale = ContentScale.Fit,
            alignment = Alignment.BottomStart,
            onError = { failed = true },
            modifier = Modifier.fillMaxSize()
                .drawWithContent {
                    // Draw a dark, slightly offset copy first: a gentle drop shadow behind the logo
                    translate(left = 0f, top = 2.dp.toPx()) {
                        drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, size),
                            androidx.compose.ui.graphics.Paint().apply {
                                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color.Black.copy(alpha = 0.45f))
                            })
                        this@drawWithContent.drawContent()
                        drawContext.canvas.restore()
                    }
                    drawContent()
                },
        )
        }
    } else {
        Text(
            if (item.isEpisode) item.seriesName ?: item.name else item.name,
            style = if (big && !Lay.phone) NovaType.Display else NovaType.Title,
            color = Nova.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SlideIndicator(count: Int, index: Int, progress: () -> Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count.coerceAtMost(12)) { i ->
            val active = i == index
            Box(
                Modifier
                    .size(width = if (active) 42.dp else 10.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0x40FFFFFF))
            ) {
                if (active) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                                scaleX = progress().coerceIn(0.02f, 1f)
                            }
                            .height(4.dp)
                            .background(Nova.AccentBrushH)
                    )
                }
            }
        }
    }
}
