package org.phoenicx.nova.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.phoenicx.nova.data.JellyfinApi
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.components.*
import org.phoenicx.nova.ui.theme.Lay
import org.phoenicx.nova.ui.theme.UiScale

@Composable
fun SearchScreen(nav: Navigator) {
    var query by remember { mutableStateOf(nav.searchQuery) }
    var mode by remember { mutableStateOf(nav.searchMode) }
    var sections by remember { mutableStateOf<List<JellyfinApi.DiscoverySection>>(emptyList()) }
    var anime by remember { mutableStateOf<List<org.phoenicx.nova.data.Item>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val requester = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    val gf = rememberGridFocus(nav, "discovery-search", firstOnOpen = false)
    val fromNav = remember { nav.focusNavOnEnter }
    LaunchedEffect(Unit) {
        if (!fromNav && gf.target < 0) { delay(120); runCatching { requester.requestFocus() } }
    }
    LaunchedEffect(query) {
        nav.searchQuery = query
        sections = emptyList(); anime = emptyList(); error = null
        loading = query.trim().length >= 2
        if (!loading) return@LaunchedEffect
        delay(350)
        try {
            coroutineScope {
                val regular = async { api.discoverySearch(query.trim()) }
                val animation = kotlinx.coroutines.async {
                    try { api.animeCatalog("search", query.trim()) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { emptyList() }
                }
                sections = regular.await()
                anime = animation.await()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Search failed" }
        finally { loading = false }
    }
    val animeIds = anime.map { it.id }.toSet()
    val visible = when (mode) {
        "Anime" -> listOf(JellyfinApi.DiscoverySection("anime", "Anime", anime))
        "Movies/TV" -> sections.filter { it.key != "Episode" }
        "Streaming" -> sections.filter { it.key.startsWith("source-") }
        else -> sections.map { section ->
            if (section.key.startsWith("source-")) section else section.copy(items = section.items.filterNot { it.id in animeIds })
        } + JellyfinApi.DiscoverySection("anime", "Anime", anime)
    }.filter { it.items.isNotEmpty() }
    Column(Modifier.fillMaxSize()) {
        TopNav(nav, Screen.Search)
        NovaTextField(query, { query = it }, label = "", placeholder = "Search movies, TV and anime…",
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
        when {
            loading && visible.isEmpty() -> SkeletonGrid()
            error != null && visible.isEmpty() -> CenterMessage("Search unavailable", error)
            query.trim().length < 2 -> CenterMessage("Find something to watch", "Search your server libraries")
            visible.isEmpty() -> CenterMessage("No results", if (mode == "Streaming") "No matching titles in registered streaming libraries" else "Try a different title")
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
                            PosterCard(media, onClick = { nav.push(Screen.Detail(media.id)) }, width = UiScale.posterWidth, showTitle = true, focusRequester = gf.req(position), onFocused = { gf.focused(position) })
                        }
                    }
                }
            }
        }
        GridFocusEffect(gf, !loading && visible.isNotEmpty()) {
            grid.scrollToItem(it.coerceAtMost(visible.sumOf { section -> section.items.size + 1 } - 1))
        }
    }
}
