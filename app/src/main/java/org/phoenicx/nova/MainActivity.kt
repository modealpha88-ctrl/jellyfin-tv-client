package org.phoenicx.nova

import kotlinx.coroutines.launch
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.components.GlassLayer
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.screens.DetailScreen
import org.phoenicx.nova.ui.screens.HomeScreen
import org.phoenicx.nova.ui.screens.HomeState
import org.phoenicx.nova.ui.screens.LibraryScreen
import org.phoenicx.nova.ui.screens.LoginScreen
import org.phoenicx.nova.ui.screens.SearchScreen
import org.phoenicx.nova.ui.screens.PersonScreen
import org.phoenicx.nova.ui.screens.FavoritesScreen
import org.phoenicx.nova.ui.screens.SettingsScreen
import org.phoenicx.nova.ui.theme.NovaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Draw behind the system bars and camera cut-out (Android 15+ default), handled with insets
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (NovaApp.instance.tvDiagnostics) {
            val metrics = TvFrameMetrics()
            window.addOnFrameMetricsAvailableListener(metrics, android.os.Handler(mainLooper))
            lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                    window.removeOnFrameMetricsAvailableListener(metrics)
                }
            })
        }
        org.phoenicx.nova.ui.theme.Lay.update(resources.configuration)
        if (!NovaApp.instance.isTv) {
            requestedOrientation = if (NovaApp.instance.isTablet) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            @Suppress("DEPRECATION")
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        immersiveOnPhone()
        setContent {
            NovaTheme {
                androidx.compose.foundation.layout.Box {
                    NovaRoot()
                    // SyncPlay: its menu, its short messages, and opening the player when the group starts something
                    org.phoenicx.nova.syncplay.SyncPlaySheet()
                    org.phoenicx.nova.syncplay.SyncPlayNotice(
                        androidx.compose.ui.Alignment.BottomCenter,
                        androidx.compose.ui.Modifier.padding(bottom = if (org.phoenicx.nova.ui.theme.Lay.phone) 96.dp else 40.dp),
                    )
                    val pending = org.phoenicx.nova.syncplay.SyncPlay.pendingStart.value
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    androidx.compose.runtime.LaunchedEffect(pending) {
                        if (pending != null) {
                            org.phoenicx.nova.syncplay.SyncPlay.pendingStart.value = null
                            org.phoenicx.nova.player.PlayerActivity.start(ctx, pending.first, pending.second, sync = true)
                        }
                    }
                    // TVs: messages from the server owner
                    org.phoenicx.nova.tv.ServerMessageBanner()
                }
            }
        }
        org.phoenicx.nova.tv.ServerMessages.watch(this)
        openFromTvHome(intent)
        openFromNotification(intent)
        askNotifyPermission()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        openFromTvHome(intent)
        openFromNotification(intent)
    }

    /** Tapped a "New on PHOENIXA" notification: open that title */
    private fun openFromNotification(intent: android.content.Intent?) {
        // The download progress notification: open Settings → Downloads
        if (intent?.getBooleanExtra(org.phoenicx.nova.download.Downloads.OPEN_DOWNLOADS, false) == true) {
            intent.removeExtra(org.phoenicx.nova.download.Downloads.OPEN_DOWNLOADS)
            pendingOpen.value = DOWNLOADS
            return
        }
        val id = intent?.getStringExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_OPEN_ID) ?: return
        intent.removeExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_OPEN_ID)
        if (NovaApp.instance.api.isLoggedIn) pendingOpen.value = id
    }

    private val notifyPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }

    /** Phones (Android 13+): ask once if PHOENIXA may show notifications for new titles */
    /** Phones, Android 13+: ask once, as soon as someone is signed in (first sign-in included) */
    fun askNotifyPermission() {
        val app = NovaApp.instance
        if (app.isTv || android.os.Build.VERSION.SDK_INT < 33 || app.prefs.askedNotify || !app.prefs.notifyNewTitles) return
        if (!app.api.isLoggedIn) return
        app.prefs.askedNotify = true
        runCatching { notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    }

    companion object {
        /** A title to open as soon as the app is showing (from a notification) */
        val pendingOpen = androidx.compose.runtime.mutableStateOf<String?>(null)
        /** pendingOpen value meaning "the Downloads page" */
        const val DOWNLOADS = "#downloads"
    }

    /** Picked from the TV home screen's "Continue watching" row: start playing straight away */
    private fun openFromTvHome(intent: android.content.Intent?) {
        val id = intent?.getStringExtra(org.phoenicx.nova.tv.WatchNext.EXTRA_PLAY_ID) ?: return
        intent.removeExtra(org.phoenicx.nova.tv.WatchNext.EXTRA_PLAY_ID)
        if (!NovaApp.instance.api.isLoggedIn) return
        val ticks = intent.getLongExtra(org.phoenicx.nova.tv.WatchNext.EXTRA_PLAY_TICKS, 0L)
        org.phoenicx.nova.player.PlayerActivity.start(this, id, ticks)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        org.phoenicx.nova.ui.theme.Lay.update(newConfig)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersiveOnPhone()
    }
}

@Composable
fun NovaRoot() {
    val app = NovaApp.instance
    val activity = androidx.compose.ui.platform.LocalContext.current as? MainActivity
    val prefs = app.prefs
    val nav = remember {
        val profiles = prefs.profiles
        val start = when {
            // More than one person on this device: ask who's watching
            profiles.size > 1 -> Screen.Profiles
            app.api.isLoggedIn -> Screen.Home
            profiles.size == 1 -> { prefs.switchTo(profiles[0]); Screen.Home }
            else -> Screen.Login
        }
        Navigator(start)
    }
    var homeState by remember { mutableStateOf(HomeState()) }

    // Everything that belongs to the signed-in person starts fresh
    fun freshSession() {
        org.phoenicx.nova.tv.WatchNext.sync(app)
        org.phoenicx.nova.notify.Push.syncLater(app)
        // A different person now: leave any watch party the previous one was in
        if (org.phoenicx.nova.syncplay.SyncPlay.inGroup) org.phoenicx.nova.syncplay.SyncPlay.leave()
        activity?.askNotifyPermission()
        homeState = HomeState()
        nav.libraries.value = emptyList()
        nav.torvia.value = null
        nav.libraryPos.clear()
        nav.gridPos.clear()
        nav.searchQuery = ""
        nav.searchMode = "All"
        nav.searchResults = emptyList()
    }

    BackHandler(enabled = nav.stack.size > 1) { nav.back() }

    // Opened from a "New on PHOENIXA" notification: show that title
    val toOpen = MainActivity.pendingOpen.value
    androidx.compose.runtime.LaunchedEffect(toOpen, nav.current) {
        val id = toOpen ?: return@LaunchedEffect
        if (nav.current == Screen.Login || nav.current == Screen.Profiles) return@LaunchedEffect
        MainActivity.pendingOpen.value = null
        nav.push(if (id == MainActivity.DOWNLOADS) Screen.Downloads else Screen.Detail(id))
    }

    // Phones: a bottom bar (Home · Movies · Shows · Search · Profile) on the main pages
    val showBottom = org.phoenicx.nova.ui.theme.Lay.phone &&
        nav.current != Screen.Login && nav.current != Screen.Profiles
    // TV: the shared glass pane that glides between highlighted cards
    val glass = remember { org.phoenicx.nova.ui.components.GlassState() }
    // Opening another page: the glass must not stay on the picked card while the old page fades away
    remember(nav.current) { glass.leavePage(); 0 }
    androidx.compose.runtime.CompositionLocalProvider(
        org.phoenicx.nova.ui.components.LocalGlass provides (if (app.isTv) glass else null)
    ) {
    // Every list and grid scrolls calmly: only when the next tile would be off-screen, and just enough.
    // (Android TV's default keeps the highlight pinned a third of the way down, so the whole screen
    // jumped on every move.) Home and movie pages set their own margins on top of this.
    org.phoenicx.nova.ui.components.EdgeScroll(48.dp, 48.dp) {
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
    AnimatedContent(
        targetState = nav.current,
        transitionSpec = {
            fadeIn(tween(180)) togetherWith fadeOut(tween(120))
        },
        label = "screens",
        modifier = Modifier.weight(1f).fillMaxSize(),
    ) { screen ->
        when (screen) {
            Screen.Login -> LoginScreen(
                onLoggedIn = { freshSession(); nav.reset(Screen.Home) },
                // Adding a profile: Back returns to "Who's watching?" (and keeps the previous sign-in)
                onCancel = if (prefs.profiles.isNotEmpty()) ({
                    prefs.profiles.firstOrNull { it.key == prefs.activeKey }?.let { prefs.switchTo(it) }
                        ?: prefs.profiles.firstOrNull()?.let { prefs.switchTo(it) }
                    nav.reset(Screen.Profiles)
                }) else null,
            )
            Screen.Profiles -> org.phoenicx.nova.ui.screens.ProfilesScreen(
                onChoose = { p ->
                    val same = p.key == prefs.activeKey && app.api.isLoggedIn
                    prefs.switchTo(p)
                    if (!same) freshSession()
                    if (same && nav.stack.size > 1) nav.back() else nav.reset(Screen.Home)
                },
                onAdd = { prefs.prepareNewSignIn(); nav.reset(Screen.Login) },
                onBack = if (nav.stack.size > 1) ({ if (app.api.isLoggedIn) nav.back() }) else null,
            )
            Screen.Home -> HomeScreen(nav, homeState)
            is Screen.Lib -> LibraryScreen(nav, screen.library)
            Screen.Search -> SearchScreen(nav)
            Screen.AnimeHub -> org.phoenicx.nova.ui.screens.AnimeHubScreen(nav)
            is Screen.AnimeCatalogDetail -> org.phoenicx.nova.ui.screens.AnimeCatalogDetailScreen(nav, screen.anime)
            is Screen.RemoteCatalogDetail -> org.phoenicx.nova.ui.screens.RemoteCatalogDetailScreen(nav, screen.entry)
            Screen.Favorites -> FavoritesScreen(nav)
            Screen.Libraries -> org.phoenicx.nova.ui.screens.LibrariesScreen(nav)
            Screen.Settings -> SettingsScreen(nav, onSignOut = {
                val tok = prefs.token
                val me = prefs.profiles.firstOrNull { it.key == prefs.activeKey }
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    me?.let { org.phoenicx.nova.notify.Push.unregister(it) }
                    app.api.logout(tok)
                }
                if (me != null) prefs.removeProfile(me) else prefs.signOut()
                freshSession()
                nav.reset(if (prefs.profiles.isNotEmpty()) Screen.Profiles else Screen.Login)
            })
            is Screen.Detail -> DetailScreen(nav, screen.itemId)
            Screen.Downloads -> org.phoenicx.nova.ui.screens.DownloadsScreen(nav)
            is Screen.Person -> PersonScreen(nav, screen.id, screen.name)
            Screen.Torvia -> org.phoenicx.nova.ui.screens.TorviaScreen(nav)
            is Screen.TorviaTitle -> org.phoenicx.nova.ui.screens.TorviaTitleScreen(nav, screen.type, screen.tmdbId, screen.name)
        }
    }
    if (showBottom) org.phoenicx.nova.ui.components.BottomNav(nav)
    }
    if (app.isTv) GlassLayer(glass)
    }
    }
    }
}
