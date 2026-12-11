package org.phoenicx.nova.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.phoenicx.nova.data.Item
import org.phoenicx.nova.player.Launcher
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.components.*
import org.phoenicx.nova.ui.theme.Lay
import org.phoenicx.nova.ui.theme.Nova
import org.phoenicx.nova.ui.theme.NovaType
import org.phoenicx.nova.ui.theme.UiScale

@Composable
fun AnimeHubScreen(nav: Navigator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("Home") }
    var query by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<Pair<String, List<Item>>>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var heroIndex by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(tab, if (tab == "Search") query else "", refresh) {
        loading = true; rows = emptyList(); error = null; heroIndex = 0
        try {
            rows = when (tab) {
                "Home" -> coroutineScope {
                    val recent = async { api.animeCatalog("recent") }
                    val popular = async { api.animeCatalog("popular") }
                    val resume = async { api.animeCatalog("resume") }
                    listOf("Continue Watching" to resume.await(), "Recently Added Anime" to recent.await(), "Top Rated Anime" to popular.await())
                }
                "Explore" -> listOf("Explore Anime" to api.animeCatalog("explore"))
                "Search" -> {
                    if (query.trim().length < 2) emptyList()
                    else { delay(350); listOf("Anime Search Results" to api.animeCatalog("search", query.trim())) }
                }
                "Schedule" -> listOf("Upcoming library premieres" to api.animeCatalog("schedule"))
                "My List" -> listOf("Favorite anime" to api.animeCatalog("list"))
                else -> listOf("Watched anime" to api.animeCatalog("history"))
            }.filter { it.second.isNotEmpty() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Anime library unavailable" }
        finally { loading = false }
    }
    val featured = if (tab == "Home") rows.flatMap { it.second }.filter { it.type in setOf("Movie", "Series") && it.backdropTag != null }.distinctBy { it.id }.take(6) else emptyList()
    LaunchedEffect(featured.map { it.id }, paused) {
        while (!paused && featured.size > 1) {
            delay(10000)
            heroIndex = (heroIndex + 1) % featured.size
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopNav(nav, Screen.AnimeHub)
        SectionTitle("Anime Hub", Modifier.padding(horizontal = Lay.side, vertical = 8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = Lay.side, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("Home", "Explore", "Search", "Schedule", "My List", "History")) { name ->
                NovaButton(name, primary = tab == name, compact = true, onClick = { tab = name })
            }
            item { NovaButton("Refresh", compact = true, onClick = { refresh++ }) }
        }
        if (tab == "Search") {
            NovaTextField(query, { query = it }, label = "", placeholder = "Search anime…",
                modifier = Modifier.fillMaxWidth().padding(horizontal = Lay.side))
        }
        when {
            loading -> SkeletonGrid()
            error != null -> CenterMessage("Anime Hub unavailable", error)
            rows.isEmpty() -> CenterMessage("No anime found", when (tab) {
                "Schedule" -> "No upcoming premieres recorded in your Jellyfin libraries"
                "My List" -> "Favorite anime in Jellyfin to add it here"
                "History" -> "Watched anime will appear here"
                "Search" -> "Enter an anime title"
                else -> "Anime Hub uses server-registered anime libraries and anime metadata"
            })
            else -> LazyColumn(
                contentPadding = PaddingValues(start = Lay.side, end = Lay.side, top = 10.dp, bottom = 60.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.fillMaxSize()
            ) {
                val hero = featured.getOrNull(heroIndex)
                if (hero != null) item(key = "featured") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AsyncImage(api.backdrop(hero), hero.name, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(if (Lay.phone) 190.dp else 300.dp))
                        Text(hero.name, style = NovaType.Title, color = Nova.Text)
                        Text(hero.overview, color = Nova.TextDim, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { NovaButton("Watch now", primary = true, onClick = { Launcher.play(context, scope, hero) }) }
                            item { NovaButton("Details", onClick = { nav.push(Screen.Detail(hero.id)) }) }
                            item {
                                var favorite by remember(hero.id) { mutableStateOf(hero.isFavorite) }
                                NovaButton(if (favorite) "Remove from List" else "Add to List", onClick = {
                                    scope.launch {
                                        try { api.setFavorite(hero.id, !favorite); favorite = !favorite }
                                        catch (e: CancellationException) { throw e }
                                        catch (_: Exception) { android.widget.Toast.makeText(context, "Could not update favorites", android.widget.Toast.LENGTH_SHORT).show() }
                                    }
                                })
                            }
                            item { NovaButton("Previous", onClick = { heroIndex = (heroIndex - 1 + featured.size) % featured.size }) }
                            item { NovaButton("Next", onClick = { heroIndex = (heroIndex + 1) % featured.size }) }
                            item { NovaButton(if (paused) "Resume slides" else "Pause slides", onClick = { paused = !paused }) }
                        }
                    }
                }
                rows.forEach { (title, media) ->
                    item(key = title) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionTitle(title)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                                items(media, key = { it.id }) { entry ->
                                    Column {
                                        if (title == "Continue Watching") {
                                            LandscapeCard(entry, onClick = { Launcher.play(context, scope, entry) }, width = UiScale.landscapeWidth)
                                        } else {
                                            PosterCard(entry, onClick = { nav.push(Screen.Detail(entry.id)) }, width = UiScale.posterWidth, showTitle = true)
                                        }
                                        if (tab == "Schedule") Text(entry.premiereDate?.take(10).orEmpty(), color = Nova.TextDim)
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
