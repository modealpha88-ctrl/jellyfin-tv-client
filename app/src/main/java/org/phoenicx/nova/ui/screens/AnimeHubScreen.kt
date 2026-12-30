package org.phoenicx.nova.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.phoenicx.nova.player.WebPlaybackActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.data.*
import org.phoenicx.nova.player.AnimePlaybackActivity
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.components.*
import org.phoenicx.nova.ui.theme.Lay
import org.phoenicx.nova.ui.theme.Nova
import org.phoenicx.nova.ui.theme.NovaType
import org.phoenicx.nova.ui.theme.UiScale
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private suspend fun <T> hubResult(block: suspend () -> T): Result<T> =
    try { Result.success(block()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }

@Composable
internal fun HubPoster(title: String, poster: String?, subtitle: String? = null,
    onClick: () -> Unit, focusRequester: androidx.compose.ui.focus.FocusRequester? = null, onFocused: (() -> Unit)? = null) {
    val w = UiScale.posterWidth.dp
    FocusSurface(onClick = onClick, modifier = Modifier.width(w).height(w * 1.5f + 60.dp),
        focusRequester = focusRequester, onFocused = onFocused) {
        Column(Modifier.fillMaxSize().background(Nova.Surface)) {
            Box(Modifier.fillMaxWidth().height(w * 1.5f).background(Color.DarkGray), contentAlignment = Alignment.Center) {
                Text(title.take(36), color = Color.White, modifier = Modifier.padding(8.dp))
                if (poster != null) AsyncImage(poster, title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Text(title, color = Nova.Text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp))
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = Nova.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp))
        }
    }
}
@Composable
internal fun AnimePoster(anime: HubAnime, nav: Navigator,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null, onFocused: (() -> Unit)? = null) {
    val info = listOfNotNull(anime.rank?.let { "#$it" }, anime.episode?.let { "EP ${it.stripTrailingZeros().toPlainString()}" },
        anime.year, anime.score?.let { String.format(Locale.US, "%.1f", it) }, if (anime.sub) "SUB" else null, if (anime.dub) "DUB" else null)
    HubPoster(anime.title, anime.poster, info.joinToString(" · "), { nav.push(Screen.AnimeCatalogDetail(anime)) }, focusRequester, onFocused)
}

private data class HubRail(val key: String, val title: String, val cards: List<HubAnime>, val error: String? = null)
private val homeCollections = listOf(
    Triple("trending", "Trending Now", false), Triple("hits", "Top Hits", false), Triple("airing", "Currently Airing", false),
    Triple("latest", "Latest Episodes", true), Triple("dubbed", "Newly Dubbed", true),
    Triple("top-today", "Top 10 Today", false), Triple("top-week", "Top 10 This Week", false), Triple("top-month", "Top 10 This Month", false)
)
private fun historyOrder(profile: HubProfile): List<Int> = profile.history.sortedByDescending { it.updated }.map { it.series }.distinct()
private val catalogEpisodeLimit = BigDecimal("10000")
private val catalogPositionLimit = BigDecimal("86400")

private fun savedTime(position: BigDecimal): String {
    val seconds = position.toInt()
    val secondText = (seconds % 60).toString().padStart(2, '0')
    val minutes = seconds / 60
    if (minutes < 60) return "$minutes:$secondText"
    return "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$secondText"
}

@Composable
fun AnimeHubScreen(nav: Navigator) {
    val catalog = remember(api.server, api.userId) { MegaPlayCatalogApi(api) }
    var tab by rememberSaveable { mutableStateOf("Home") }
    var query by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }
    var season by rememberSaveable { mutableStateOf("") }
    var format by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf("") }
    var genres by remember { mutableStateOf(emptyList<String>()) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var refresh by remember { mutableIntStateOf(0) }
    var rails by remember { mutableStateOf(emptyList<HubRail>()) }
    var results by remember { mutableStateOf<HubPage?>(null) }
    var schedule by remember { mutableStateOf(emptyList<HubAiring>()) }
    var profile by remember { mutableStateOf<HubProfile?>(null) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var heroIndex by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    val activeSearch = if (tab == "Search") query else ""
    LaunchedEffect(tab) {
        if (tab == "Explore" || tab == "Search") {
            genres = hubResult { catalog.genres() }.getOrDefault(emptyList())
        }
    }
    LaunchedEffect(tab, activeSearch, genre, sort, year, season, format, status, page, refresh) {
        busy = true; error = null; rails = emptyList(); results = null; schedule = emptyList(); heroIndex = 0
        try {
            when (tab) {
                "Home" -> supervisorScope {
                    val slots = arrayOfNulls<HubRail>(homeCollections.size + 1)
                    fun publish(index: Int, row: HubRail) {
                        slots[index] = row
                        rails = slots.filterNotNull()
                        if (row.cards.isNotEmpty()) busy = false
                    }
                    launch {
                        val requests = homeCollections.map { (key, title, episode) ->
                            suspend {
                                val result = hubResult { catalog.discovery(key, episodes = episode) }
                                HubRail(key, title, result.getOrNull()?.items.orEmpty(), result.exceptionOrNull()?.message)
                            }
                        }
                        progressive(requests, timeout = 20000) { i, rail ->
                            val (key, title) = homeCollections[i]
                            publish(i + 1, rail ?: HubRail(key, title, emptyList(), "Catalog timed out"))
                        }
                    }
                    val profileResult = hubResult { catalog.profile() }
                    profile = profileResult.getOrNull()
                    val p = profile
                    val resume = if (p != null) {
                        val excluded = p.entries.filter { it.status in setOf("Completed", "Dropped") }.map { it.series }.toSet()
                        val ids = (p.history.filter { it.started || it.watched || it.position?.signum() == 1 }.sortedByDescending { it.updated }.map { it.series } +
                            p.entries.filter { it.status in setOf("Watching", "Rewatching") }.map { it.series })
                            .distinct().filterNot { it in excluded }.take(16)
                        hubResult {
                            val byId = catalog.cards(ids).associateBy { it.seriesId }
                            ids.mapNotNull { id ->
                                val mark = p.history.filter { it.series == id }.maxByOrNull { it.updated }
                                byId[id]?.copy(episode = mark?.takeUnless { it.watched }?.episode)
                            }
                        }
                    } else Result.failure(profileResult.exceptionOrNull() ?: IllegalStateException("Profile unavailable"))
                    publish(0, HubRail("resume", "Continue Watching", resume.getOrDefault(emptyList()), resume.exceptionOrNull()?.message))
                }
                "Explore", "Search" -> {
                    if (tab == "Search" && query.trim().length < 2) return@LaunchedEffect
                    results = catalog.search(activeSearch.trim().take(150), page, HubFilters(genre, year, season, format, status, sort))
                }
                "Schedule" -> {
                    schedule = catalog.schedule()
                    profile = hubResult { catalog.profile() }.getOrNull()
                }
                else -> {
                    val p = catalog.profile(); profile = p
                    val ids = if (tab == "History") historyOrder(p) else p.entries.map { it.series }
                    val slice = ids.drop((page - 1) * 48).take(48)
                    val cards = catalog.cards(slice)
                    val ordered = slice.mapNotNull { id ->
                        cards.firstOrNull { it.seriesId == id }?.let { anime ->
                            if (tab == "History") anime.copy(episode = p.history.filter { it.series == id }.maxByOrNull { it.updated }?.episode)
                            else anime.copy(status = p.entries.firstOrNull { it.series == id }?.status)
                        }
                    }
                    results = HubPage(ordered, ids.size > page * 48)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Anime Hub unavailable" }
        finally { busy = false }
    }
    val featured = rails.filter { it.key in setOf("trending", "hits", "airing") }.flatMap { it.cards.take(12) }
        .filter { it.backdrop != null }.distinctBy { it.aniId?.toString() ?: it.key }.sortedByDescending { it.seriesId != null }.take(6)
    LaunchedEffect(featured.map { it.key }, paused) {
        heroIndex = 0
        while (!paused && featured.size > 1) { delay(10000); heroIndex = (heroIndex + 1) % featured.size }
    }
    Column(Modifier.fillMaxSize()) {
        TopNav(nav, Screen.AnimeHub)
        SectionTitle("Anime Hub", Modifier.padding(horizontal = Lay.side, vertical = 8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = Lay.side, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("Home", "Explore", "Search", "Schedule", "My List", "History")) { name ->
                NovaButton(name, primary = tab == name, compact = true, onClick = { tab = name; page = 1 })
            }
            item { NovaButton("Refresh", compact = true, onClick = { refresh++ }) }
        }
        if (tab in setOf("Search", "Explore")) {
            if (tab == "Search") NovaTextField(query, { query = it; page = 1 }, label = "", placeholder = "Search anime…",
                modifier = Modifier.fillMaxWidth().padding(horizontal = Lay.side))
            LazyRow(contentPadding = PaddingValues(horizontal = Lay.side, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { NovaButton(if (genre.isBlank()) "All genres" else genre, onClick = { genre = ""; page = 1 }) }
                items(genres) { g -> NovaButton(g, primary = genre == g, compact = true, onClick = { genre = g; page = 1 }) }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = Lay.side, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("" to "Relevance", "title" to "Title", "year" to "Year", "score" to "Score")) { (value, label) ->
                    NovaButton(label, primary = sort == value, compact = true, onClick = { sort = value; page = 1 })
                }
                item { NovaButton("Year: ${year.ifBlank { "Any" }}", compact = true, onClick = {
                    val choices = listOf("", java.util.Calendar.getInstance().get(java.util.Calendar.YEAR).toString(),
                        (java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 1).toString())
                    year = choices[(choices.indexOf(year).coerceAtLeast(0) + 1) % choices.size]; page = 1
                }) }
                item { NovaButton("Season: ${season.ifBlank { "Any" }}", compact = true, onClick = {
                    val values = listOf("", "winter", "spring", "summer", "fall"); season = values[(values.indexOf(season).coerceAtLeast(0) + 1) % values.size]; page = 1
                }) }
            }
        }
        when {
            busy -> SkeletonGrid()
            error != null -> CenterMessage("Anime Hub unavailable", error) { NovaButton("Retry", onClick = { refresh++ }) }
            tab == "Home" -> LazyColumn(contentPadding = PaddingValues(start = Lay.side, end = Lay.side, bottom = 60.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.fillMaxSize()) {
                val continuing = rails.firstOrNull { it.key == "resume" }
                item(key = "resume") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("Continue Watching")
                        if (continuing == null) Text("Loading saved episodes…", color = Nova.TextDim)
                        else if (continuing.error != null) NovaButton("Retry Continue Watching", onClick = { refresh++ })
                        else if (continuing.cards.isEmpty()) Text("Start an episode to see it here.", color = Nova.TextDim)
                        else LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                            items(continuing.cards, key = { it.key }) { anime ->
                                val mark = profile?.resumeMark(anime.seriesId)
                                if (mark == null) AnimePoster(anime, nav)
                                else HubPoster(anime.title, anime.poster, "EP ${mark.episode} · ${savedTime(mark.position!!)}",
                                    { nav.push(Screen.AnimeCatalogDetail(anime)) })
                            }
                        }
                    }
                }
                val hero = featured.getOrNull(heroIndex)
                if (hero != null) item(key = "hero") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AsyncImage(hero.backdrop, hero.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(if (Lay.phone) 190.dp else 300.dp))
                        Text(hero.title, style = NovaType.Title, color = Nova.Text)
                        Text(hero.overview.orEmpty(), color = Nova.TextDim, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { NovaButton("Details", primary = true, onClick = { nav.push(Screen.AnimeCatalogDetail(hero)) }) }
                            item { NovaButton("Previous", onClick = { heroIndex = (heroIndex - 1 + featured.size) % featured.size }) }
                            item { NovaButton("Next", onClick = { heroIndex = (heroIndex + 1) % featured.size }) }
                            item { NovaButton(if (paused) "Resume slides" else "Pause slides", onClick = { paused = !paused }) }
                        }
                    }
                }
                items(rails.filter { it.key != "resume" && (it.cards.isNotEmpty() || it.error != null) }, key = { it.key }) { rail ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle(rail.title)
                        if (rail.error != null) Text(rail.error, color = Nova.TextDim)
                        else LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                            items(rail.cards.distinctBy { "${it.key}:${it.episode}" }, key = { "${it.key}:${it.episode}" }) { anime -> AnimePoster(anime, nav) }
                        }
                    }
                }
                if (rails.none { it.cards.isNotEmpty() || it.error != null }) item { Text("No catalog entries available", color = Nova.TextDim) }
            }
            tab == "Schedule" -> {
                var followingOnly by remember { mutableStateOf(false) }
                val day = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
                val time = SimpleDateFormat("HH:mm", Locale.getDefault())
                val entries = schedule.filter { !followingOnly || profile?.following?.contains(it.aniId) == true }
                    .groupBy { day.format(Date(it.airingAt * 1000L)) }
                LazyColumn(contentPadding = PaddingValues(start = Lay.side, end = Lay.side, bottom = 60.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxSize()) {
                    item { NovaButton(if (followingOnly) "Following only" else "All anime", onClick = { followingOnly = !followingOnly }) }
                    entries.forEach { (date, airing) ->
                        item(key = date) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionTitle(date)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    items(airing, key = { "${it.aniId}:${it.episode}" }) { e ->
                                        HubPoster(e.title, e.poster, "EP ${e.episode} · ${time.format(Date(e.airingAt * 1000L))}",
                                            { nav.push(Screen.AnimeCatalogDetail(HubAnime(null, e.aniId, e.title, e.poster))) })
                                    }
                                }
                            }
                        }
                    }
                    if (entries.isEmpty()) item { Text("No scheduled episodes in this view", color = Nova.TextDim) }
                }
            }
            else -> {
                val p = results
                if (p == null || p.items.isEmpty()) CenterMessage("No titles", if (tab == "Search") "Enter at least two characters" else "Nothing available for this selection") {
                    if (page > 1) NovaButton("Previous page", onClick = { page-- })
                }
                else Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = Lay.side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (page > 1) NovaButton("Previous", onClick = { page-- })
                        Text("Page $page" + if (!p.complete) " · Index updating" else "", color = Nova.TextDim)
                        if (p.hasNext) NovaButton("Next", onClick = { page++ })
                    }
                    LazyVerticalGrid(columns = GridCells.Adaptive(UiScale.posterWidth.dp),
                        contentPadding = PaddingValues(start = Lay.side, end = Lay.side, top = 10.dp, bottom = 60.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize().wrapRowFocus()) {
                        items(p.items.distinctBy { it.key }, key = { it.key }) { anime -> AnimePoster(anime, nav) }
                    }
                }
            }
        }
    }
}

@Composable
fun AnimeCatalogDetailScreen(nav: Navigator, input: HubAnime) {
    val context = LocalContext.current
    val catalog = remember(api.server, api.userId) { MegaPlayCatalogApi(api) }
    val profileKey = remember(catalog) { NovaApp.instance.prefs.activeKey }
    var episodeQuery by rememberSaveable(input.key) { mutableStateOf("") }
    var sort by rememberSaveable(input.key) { mutableStateOf("Smart order") }
    var thumbnails by rememberSaveable(input.key) { mutableStateOf(true) }
    var hideWatched by rememberSaveable(input.key) { mutableStateOf(false) }
    var block by rememberSaveable(input.key) { mutableStateOf(-1) }
    var episodeFilter by rememberSaveable(input.key) { mutableStateOf("All") }
    val playbackSupported = remember(context) { AnimePlaybackActivity.isSupported(context) }
    val scope = rememberCoroutineScope()
    var detail by remember(catalog, input.key) { mutableStateOf<HubDetail?>(null) }
    var profile by remember(catalog, input.key) { mutableStateOf<HubProfile?>(null) }
    var busy by remember(catalog, input.key) { mutableStateOf(true) }
    var saving by remember(catalog, input.key) { mutableStateOf(false) }
    var error by remember(catalog, input.key) { mutableStateOf<String?>(null) }
    var profileError by remember(catalog, input.key) { mutableStateOf<String?>(null) }
    var profileRefresh by remember(catalog, input.key) { mutableStateOf<Job?>(null) }
    LaunchedEffect(catalog, input.key) {
        try {
            val resolved = catalog.match(input)
            detail = resolved.seriesId?.let { catalog.detail(it) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message }
        finally { busy = false }
    }
    LifecycleResumeEffect(catalog, input.key) {
        val refresh = scope.launch {
            if (saving) return@launch
            val result = hubResult { catalog.profile() }
            result.onSuccess { profile = it; profileError = null }
                .onFailure { profileError = it.message ?: "Could not load your anime profile" }
        }
        profileRefresh = refresh
        onPauseOrDispose { refresh.cancel() }
    }
    val anime = detail?.show ?: input
    val id = anime.seriesId
    val entry = profile?.entries?.firstOrNull { it.series == id }
    fun update(status: String, favorite: Boolean) {
        if (id == null || profile == null || saving) return
        profileRefresh?.cancel()
        saving = true
        scope.launch {
            try { catalog.saveList(HubListEntry(id, status, favorite, entry?.rating)); profile = catalog.profile(); profileError = null }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { profileError = e.message }
            finally { saving = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopNav(nav, Screen.AnimeHub)
        LazyColumn(contentPadding = PaddingValues(start = Lay.side, end = Lay.side, bottom = 60.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxSize()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AsyncImage(anime.backdrop ?: anime.poster, anime.title, contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().height(if (Lay.phone) 200.dp else 300.dp))
                    Text(anime.title, style = NovaType.Title, color = Nova.Text)
                    Text(listOfNotNull(anime.year, anime.status, anime.score?.let { String.format(Locale.US, "%.1f / 10", it) }).joinToString(" · "), color = Nova.TextDim)
                    val saved = profile?.resumeMark(id)
                    if (saved != null && id != null && playbackSupported) {
                        val ep = detail?.episodes?.firstOrNull { it.number.compareTo(saved.episode) == 0 }
                        val track = saved.language
                        if (ep != null && track != null && ((track == "dub" && ep.dub) || (track == "sub" && ep.sub))) {
                            NovaButton("Resume EP ${saved.episode} · ${track.uppercase()} · ${savedTime(saved.position!!)}", primary = true, onClick = {
                                if (profileKey != null && profileKey == NovaApp.instance.prefs.activeKey)
                                    AnimePlaybackActivity.start(context, id, ep.number, track, anime.title, saved.position)
                            })
                        }
                    }
                    Text(anime.genres.joinToString(" · "), color = Nova.TextDim)
                    Text(anime.overview.orEmpty(), color = Nova.Text)
                    if (busy) Text("Loading episodes…", color = Nova.TextDim)
                    if (error != null) Text(error.orEmpty(), color = Nova.TextDim)
                    if (profileError != null) Text(profileError.orEmpty(), color = Nova.TextDim)
                    if (profile != null && id != null) {
                        SectionTitle("My List")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(listOf("", "Watching", "Completed", "Plan to Watch", "On Hold", "Dropped", "Rewatching")) { s ->
                                NovaButton(s.ifBlank { "Remove status" }, primary = (entry?.status ?: "") == s,
                                    compact = true, onClick = { update(s, entry?.favorite ?: false) })
                            }
                            item { NovaButton(if (entry?.favorite == true) "Remove favorite" else "Favorite",
                                onClick = { update(entry?.status.orEmpty(), entry?.favorite != true) }) }
                        }
                        if (saving) Text("Saving…", color = Nova.TextDim)
                    }
                    if (!playbackSupported && !busy && detail != null) {
                        Text("Anime Hub playback is unavailable on this device.", color = Nova.TextDim)
                    }
                    NovaButton("Find in library", onClick = { nav.searchQuery = anime.title; nav.searchMode = "Movies/TV"; nav.push(Screen.Search) })
                }
            }
            val available = detail?.episodes.orEmpty()
            val marks = profile?.history.orEmpty().filter { it.series == id }
                .sortedBy { it.updated }.associateBy { it.episode.stripTrailingZeros() }
            fun rangeOf(ep: HubEpisode) = (ep.number.toInt() - 1).coerceAtLeast(0) / 50
            val ranges = available.map { rangeOf(it) }.distinct().sorted()
            val last = marks.values.maxByOrNull { it.updated }?.episode ?: BigDecimal.ZERO
            val fresh = available.filter { (it.sub || it.dub) && marks[it.number.stripTrailingZeros()]?.let { m ->
                m.watched || (m.position ?: BigDecimal.ZERO).signum() > 0 } != true }
            val next = (fresh.filter { it.number > last }.minByOrNull { it.number } ?: fresh.minByOrNull { it.number })?.number
            fun group(ep: HubEpisode): Int {
                val mark = marks[ep.number.stripTrailingZeros()]
                return when {
                    mark?.watched == true -> 3
                    (mark?.position ?: BigDecimal.ZERO) >= BigDecimal.ONE -> 0
                    next != null && next.compareTo(ep.number) == 0 -> 1
                    else -> 2
                }
            }
            val eps = available.distinctBy { it.number.stripTrailingZeros() }.filter { ep ->
                val number = ep.number.stripTrailingZeros()
                val query = episodeQuery.trim()
                val matches = if (query.toBigDecimalOrNull() != null) number.compareTo(BigDecimal(query)) == 0
                    else ep.title.contains(query, ignoreCase = true)
                matches && (block == -1 || rangeOf(ep) == block) &&
                    (!hideWatched || marks[number]?.watched != true) && when (episodeFilter) {
                    "Watched" -> marks[number]?.watched == true
                    "Unwatched" -> marks[number]?.watched != true
                    "Sub" -> ep.sub
                    "Dub" -> ep.dub
                    else -> true
                }
            }.let { list ->
                when (sort) {
                    "Smart order" -> list.sortedWith(compareBy<HubEpisode> { group(it) }
                        .thenByDescending { if (group(it) == 0) marks[it.number.stripTrailingZeros()]?.updated else null }
                        .thenBy { it.number })
                    "Newest first" -> list.sortedByDescending { it.number }
                    else -> list.sortedBy { it.number }
                }
            }
            if (available.isNotEmpty()) item(key = "episode-controls") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Episodes · ${eps.size} of ${available.size}")
                    NovaTextField(episodeQuery, { episodeQuery = it; block = -1 }, label = "",
                        placeholder = "Find episode by number or title", modifier = Modifier.fillMaxWidth())
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { NovaButton(sort, compact = true, onClick = {
                            sort = when (sort) { "Smart order" -> "Oldest first"; "Oldest first" -> "Newest first"; else -> "Smart order" }
                        }) }
                        item { NovaButton("Hide watched", primary = hideWatched, compact = true, onClick = {
                            hideWatched = !hideWatched
                            if (hideWatched && episodeFilter == "Watched") episodeFilter = "All"
                        }) }
                        item { NovaButton(if (thumbnails) "Thumbnails" else "Compact", compact = true, onClick = { thumbnails = !thumbnails }) }
                    }
                    if (ranges.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(-1) + ranges) { b ->
                            NovaButton(if (b < 0) "All episodes" else "%03d–%03d".format(b * 50 + 1, b * 50 + 50),
                                compact = true, primary = b == block, onClick = { block = b })
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf("All", "Sub", "Dub", "Unwatched", "Watched")) { option ->
                            NovaButton(option, primary = episodeFilter == option, compact = true,
                                onClick = { episodeFilter = option; if (option == "Watched") hideWatched = false })
                        }
                        item { NovaButton("Reset", compact = true, onClick = {
                            episodeQuery = ""
                            episodeFilter = "All"
                            sort = "Smart order"
                            thumbnails = true
                            hideWatched = false
                            block = -1
                        }) }
                    }
                    if (eps.isEmpty()) Text("No matching episodes", color = Nova.TextDim)
                }
            }
            items(eps.size, key = { eps[it].number.stripTrailingZeros().toPlainString() }) { index ->
                val ep = eps[index]
                if (sort == "Smart order" && (index == 0 || group(eps[index - 1]) != group(ep))) {
                    SectionTitle(listOf("Continue watching", "Next unwatched", "Unwatched", "Watched")[group(ep)])
                }
                val number = ep.number.stripTrailingZeros()
                val episodeLabel = number.toPlainString()
                val mark = marks[number]
                val watched = mark?.watched == true
                val position = mark?.position?.takeIf { !watched && it >= BigDecimal.ONE && it <= catalogPositionLimit }
                val hasTrack = ep.sub || ep.dub
                val wholeEpisode = number.scale() <= 0 && number.signum() > 0 && number < catalogEpisodeLimit
                Column(Modifier.fillMaxWidth().background(Nova.Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (thumbnails) AsyncImage(model = ep.thumbnail ?: anime.backdrop ?: anime.poster,
                            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(112.dp, 63.dp))
                        Text("$episodeLabel · ${ep.title}", color = Nova.Text)
                    }
                    val details = listOfNotNull(if (ep.sub) "SUB" else null, if (ep.dub) "DUB" else null, ep.airDate, "Watched".takeIf { watched })
                    if (details.isNotEmpty()) Text(details.joinToString(" · "), color = Nova.TextDim)
                    if (playbackSupported && hasTrack && number.scale() > 0) {
                        Text("Anime Hub playback supports whole episode numbers.", color = Nova.TextDim)
                    }
                    if (id != null && playbackSupported && hasTrack && wholeEpisode) {
                        if (position != null) Text("Saved at ${savedTime(position)}", color = Nova.TextDim)
                        Row(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            fun play(language: String) {
                                if (profileKey == null || profileKey != NovaApp.instance.prefs.activeKey) return
                                AnimePlaybackActivity.start(context, id, ep.number, language, anime.title, position)
                            }
                            if (ep.sub) NovaButton("Play sub", compact = true, onClick = { play("sub") })
                            if (ep.dub) NovaButton("Play dub", compact = true, onClick = { play("dub") })
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RemoteCatalogDetailScreen(nav: Navigator, entry: HubRemote) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopNav(nav, Screen.Search)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(Lay.side), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AsyncImage(entry.poster, entry.title, contentScale = ContentScale.Fit, modifier = Modifier.height(220.dp).fillMaxWidth())
            Text(entry.title, style = NovaType.Title, color = Nova.Text)
            Text(listOfNotNull(entry.year, entry.kind, entry.source).joinToString(" · "), color = Nova.TextDim)
            if (!entry.itemId.isNullOrBlank()) NovaButton(if (busy) "Checking library…" else "Open registered item", primary = true, onClick = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            val item = api.item(entry.itemId)
                            if (item.id.isNotBlank() && item.type in setOf("Movie", "Series", "Episode")) nav.push(Screen.Detail(item.id))
                            else error = "No accessible registered item"
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message }
                        finally { busy = false }
                    }
                }
            }) else CatalogPlayControls(entry)
            if (error != null) Text(error.orEmpty(), color = Nova.TextDim)
        }
    }
}

@Composable
private fun CatalogPlayControls(entry: HubRemote) {
    val context = LocalContext.current
    var season by rememberSaveable(entry.providerId) { mutableStateOf(1) }
    var episode by rememberSaveable(entry.providerId) { mutableStateOf(1) }
    if (CatalogEmbeds.sources(entry.kind, entry.providerId, season, episode).isEmpty()) {
        Text("No supported catalog ID for playback.", color = Nova.TextDim)
        return
    }
    if (entry.kind == "tv") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            NovaButton("−", compact = true) { if (season > 1) { season--; episode = 1 } }
            Text("Season $season", color = Nova.Text)
            NovaButton("+", compact = true) { if (season < 9999) { season++; episode = 1 } }
            NovaButton("−", compact = true) { if (episode > 1) episode-- }
            Text("Episode $episode", color = Nova.Text)
            NovaButton("+", compact = true) { if (episode < 99999) episode++ }
        }
    }
    NovaButton("Play · Choose server", primary = true) {
        WebPlaybackActivity.startCatalog(context, entry.kind, entry.providerId, season, episode)
    }
    Text("Progress requires a matching library movie and a player that reports time.", color = Nova.TextDim)
}
