package org.phoenicx.nova.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.phoenicx.nova.data.*
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.components.*
import org.phoenicx.nova.ui.theme.Lay
import org.phoenicx.nova.ui.theme.Nova
import org.phoenicx.nova.ui.theme.UiScale

private data class SearchLane<T>(val items: List<T> = emptyList(), val loading: Boolean = false, val error: String? = null, val hasNext: Boolean = false, val complete: Boolean = true)
private suspend fun <T> lane(block: suspend () -> List<T>): SearchLane<T> = try {
    SearchLane(items = block())
} catch (e: CancellationException) { throw e }
catch (e: Exception) { SearchLane(error = e.message ?: "Search unavailable") }

@Composable
fun SearchScreen(nav: Navigator) {
    val catalog = remember(api.server, api.userId) { MegaPlayCatalogApi(api) }
    var query by remember { mutableStateOf(nav.searchQuery) }
    var mode by remember { mutableStateOf(nav.searchMode) }
    var core by remember { mutableStateOf(SearchLane<JellyfinApi.DiscoverySection>()) }
    var libraryAnime by remember { mutableStateOf(SearchLane<Item>()) }
    var anime by remember { mutableStateOf(SearchLane<HubAnime>()) }
    var streams by remember { mutableStateOf(SearchLane<HubRemote>()) }
    var sparks by remember { mutableStateOf(SearchLane<HubRemote>()) }
    var titleIndex by remember(api.server, api.userId, api.token) { mutableStateOf<List<Item>>(emptyList()) }
    var titleIndexReady by remember(api.server, api.userId, api.token) { mutableStateOf(false) }
    var animePage by remember { mutableIntStateOf(1) }
    val requester = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    val gf = rememberGridFocus(nav, "discovery-search", firstOnOpen = false)
    val fromNav = remember { nav.focusNavOnEnter }
    val term = query.trim().take(150)
    // Keep the typo index independent of keystrokes: changing text does not restart pagination.
    LaunchedEffect(api.server, api.userId, api.token, term.length >= 3) {
        if (term.length < 3 || titleIndexReady) return@LaunchedEffect
        titleIndex = try { api.suggestionCatalog() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
        titleIndexReady = true
    }
    LaunchedEffect(Unit) {
        if (!fromNav && gf.target < 0) { delay(120); runCatching { requester.requestFocus() } }
    }
    LaunchedEffect(term) { nav.searchQuery = query }
    val showAnime = mode == "Anime" || mode == "All"
    val showStreaming = mode == "All" || mode == "Streaming" || mode == "Movies/TV"
    LaunchedEffect(term, mode) {
        if (mode == "Anime") { core = SearchLane(); return@LaunchedEffect }
        core = SearchLane(loading = term.length >= 2)
        if (term.length < 2) return@LaunchedEffect
        delay(350)
        core = lane { api.discoverySearch(term, mode) }
    }
    LaunchedEffect(term, mode == "Anime") {
        if (mode != "Anime") { libraryAnime = SearchLane(); return@LaunchedEffect }
        libraryAnime = SearchLane(loading = term.length >= 2)
        if (term.length < 2) return@LaunchedEffect
        delay(350)
        libraryAnime = lane { api.animeCatalog("search", term) }
    }
    LaunchedEffect(term, animePage, showAnime) {
        if (!showAnime) { anime = SearchLane(); return@LaunchedEffect }
        anime = SearchLane(loading = term.length >= 2)
        if (term.length < 2) return@LaunchedEffect
        delay(350)
        anime = try {
            val p = catalog.search(term, animePage)
            SearchLane(items = p.items, hasNext = p.hasNext, complete = p.complete)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { SearchLane(error = e.message ?: "Anime search unavailable") }
    }
    LaunchedEffect(term, showStreaming) {
        if (!showStreaming) { streams = SearchLane(); return@LaunchedEffect }
        streams = SearchLane(loading = term.length >= 3)
        if (term.length < 3) return@LaunchedEffect
        delay(450)
        streams = lane { catalog.streamingSearch(term) }
    }
    LaunchedEffect(term, showStreaming) {
        if (!showStreaming) { sparks = SearchLane(); return@LaunchedEffect }
        sparks = SearchLane(loading = term.length >= 3)
        if (term.length < 3) return@LaunchedEffect
        delay(450)
        sparks = lane { catalog.vidsparkSearch(term) }
    }
    val serverVisible = when (mode) {
        "Anime" -> listOf(JellyfinApi.DiscoverySection("anime-library", "Registered Anime", libraryAnime.items))
        "Movies/TV" -> core.items.filter { it.key != "Episode" && !it.key.startsWith("source-") }
        "Streaming" -> core.items.filter { it.key.startsWith("source-") }
        else -> core.items
    }.filter { it.items.isNotEmpty() }
    val animeCards = if (showAnime) anime.items.distinctBy { it.key } else emptyList()
    val streamCards = if (showStreaming) streams.items else emptyList()
    val sparkCards = if (showStreaming) sparks.items.map { s ->
        val stream = streams.items.firstOrNull { it.kind == "movie" && it.providerId == s.providerId }
        s.copy(poster = s.poster ?: stream?.poster)
    } else emptyList()
    val relevant = buildList<SearchLane<*>> {
        if (mode != "Anime") add(core)
        if (mode == "Anime") add(libraryAnime)
        if (showAnime) add(anime)
        if (showStreaming) { add(streams); add(sparks) }
    }
    val loading = relevant.any { it.loading }
    val messages = buildList {
        if (mode != "Anime") core.error?.let { add("Library: $it") }
        if (mode == "Anime") libraryAnime.error?.let { add("Registered anime: $it") }
        if (showAnime) anime.error?.let { add("Anime catalog: $it") }
        if (showStreaming) {
            streams.error?.let { add("Streaming search: $it") }
            sparks.error?.let { add("VidSpark search: $it") }
        }
    }
    val suggestions = remember(term, titleIndex) { TitleMatcher.suggest(term, titleIndex.map { it.name }) }
    val directTitles = serverVisible.flatMap { section -> section.items.map { it.name } } +
        animeCards.map { it.title } + streamCards.map { it.title } + sparkCards.map { it.title }
    val showSuggestions = !loading && term.length >= 3 && suggestions.isNotEmpty() &&
        directTitles.none { TitleMatcher.isDirectMatch(term, it) }
    // If a misspelled query yields nothing, allow opening the nearest registered title directly.
    // Remote provider searches still run only after a suggested spelling is selected.
    val closestItems = if (!loading && serverVisible.isEmpty() && animeCards.isEmpty() &&
        streamCards.isEmpty() && sparkCards.isEmpty() && (mode == "All" || mode == "Movies/TV")) {
        val byTitle = titleIndex.associateBy { TitleMatcher.normalize(it.name) }
        suggestions.filter { it.confidence >= 0.80 }.mapNotNull { byTitle[TitleMatcher.normalize(it.title)] }
            .distinctBy { it.id }
    } else emptyList()
    val visible = serverVisible + if (closestItems.isNotEmpty())
        listOf(JellyfinApi.DiscoverySection("fuzzy", "Closest titles in your library", closestItems)) else emptyList()
    val hasCards = visible.isNotEmpty() || animeCards.isNotEmpty() || streamCards.isNotEmpty() || sparkCards.isNotEmpty()
    val gridCount = visible.sumOf { it.items.size + 1 } +
        (if (animeCards.isNotEmpty()) animeCards.size + 1 else 0) +
        (if (streamCards.isNotEmpty()) streamCards.size + 1 else 0) +
        (if (sparkCards.isNotEmpty()) sparkCards.size + 1 else 0)
    Column(Modifier.fillMaxSize()) {
        TopNav(nav, Screen.Search)
        NovaTextField(query, { query = it; animePage = 1 }, label = "", placeholder = "Search movies, TV and anime…",
            icon = Icons.Outlined.Search, imeAction = ImeAction.Search, focusRequester = requester,
            modifier = Modifier.padding(horizontal = Lay.side).then(if (Lay.phone) Modifier.fillMaxWidth() else Modifier.width(620.dp)))
        androidx.compose.foundation.lazy.LazyRow(
            contentPadding = PaddingValues(horizontal = Lay.side, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("All", "Movies/TV", "Anime", "Streaming").forEach { tab ->
                item(key = tab) { NovaButton(tab, primary = mode == tab, compact = true, onClick = { mode = tab; nav.searchMode = tab }) }
            }
            item(key = "hub") { NovaButton("Anime Hub", compact = true, onClick = { nav.push(Screen.AnimeHub) }) }
        }
        if (showSuggestions) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Lay.side, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Did you mean?", color = Nova.TextDim, modifier = Modifier.padding(end = 10.dp))
                androidx.compose.foundation.lazy.LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    suggestions.forEach { suggestion ->
                        item(key = suggestion.title) {
                            NovaButton(suggestion.title, compact = true, onClick = {
                                query = suggestion.title
                                animePage = 1
                            })
                        }
                    }
                }
            }
        }
        when {
            term.length < 2 -> CenterMessage("Find something to watch", "Search the library and available server catalogs")
            loading && !hasCards -> SkeletonGrid()
            !hasCards && !titleIndexReady && term.length >= 3 ->
                CenterMessage("Checking similar titles", "Looking for possible spelling corrections")
            !hasCards -> CenterMessage("No results", messages.firstOrNull() ?: "Try a different title")
            else -> LazyVerticalGrid(
                state = grid, columns = GridCells.Adaptive(UiScale.posterWidth.dp),
                contentPadding = PaddingValues(start = Lay.side, end = Lay.side, top = 12.dp, bottom = 60.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize().wrapRowFocus()
            ) {
                var offset = 0
                visible.forEach { section ->
                    item(key = "heading-${section.key}", span = { GridItemSpan(maxLineSpan) }) { SectionTitle(section.title) }
                    offset++
                    section.items.forEach { media ->
                        val position = offset++
                        item(key = "${section.key}-${media.id}") {
                            PosterCard(media, onClick = { nav.push(Screen.Detail(media.id)) }, width = UiScale.posterWidth, showTitle = true,
                                focusRequester = gf.req(position), onFocused = { gf.focused(position) })
                        }
                    }
                }
                if (animeCards.isNotEmpty()) {
                    item(key = "heading-plugin-anime", span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            SectionTitle("Anime Hub" + if (!anime.complete) " · Index updating" else "")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (animePage > 1) NovaButton("Previous page", compact = true, onClick = { animePage-- })
                                if (anime.hasNext) NovaButton("Next page", compact = true, onClick = { animePage++ })
                            }
                        }
                    }
                    offset++
                    animeCards.forEach { card ->
                        val position = offset++
                        item(key = "plugin-anime-${card.key}") {
                            AnimePoster(card, nav, gf.req(position), { gf.focused(position) })
                        }
                    }
                }
                listOf("stream" to streamCards, "vidspark" to sparkCards).forEach { (key, cards) ->
                    if (cards.isNotEmpty()) {
                        item(key = "heading-plugin-$key", span = { GridItemSpan(maxLineSpan) }) {
                            SectionTitle(if (key == "stream") "Streaming search results" else "VidSpark Movies")
                        }
                        offset++
                        cards.forEach { card ->
                            val position = offset++
                            item(key = "plugin-$key-${card.kind}-${card.providerId}") {
                                HubPoster(card.title, card.poster, listOfNotNull(card.year, card.kind, if (card.itemId != null) "In library" else "Catalog").joinToString(" · "),
                                    { nav.push(Screen.RemoteCatalogDetail(card)) }, gf.req(position), { gf.focused(position) })
                            }
                        }
                    }
                }
                if (loading || messages.isNotEmpty()) item(key = "search-state", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (loading) Text("Searching more catalogs…", color = Nova.TextDim)
                        messages.forEach { Text(it, color = Nova.TextDim) }
                    }
                }
            }
        }
        GridFocusEffect(gf, !loading && hasCards) {
            grid.scrollToItem(it.coerceAtMost((gridCount - 1).coerceAtLeast(0)))
        }
    }
}
