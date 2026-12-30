@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.music.aalap.ui.screens

import com.music.aalap.ui.theme.fadeTopWhen
import com.music.aalap.ui.theme.statusBarsSteady
import com.music.aalap.ui.theme.glass
import com.music.aalap.ui.theme.aalapBackdrop
import com.music.aalap.ui.components.pressSquish
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.aalap.R
import com.music.aalap.data.api.Response
import com.music.aalap.data.entity.AlbumsModel
import com.music.aalap.data.entity.ArtistsModel
import com.music.aalap.data.entity.HomeFeedModel
import com.music.aalap.data.entity.HomeItem
import com.music.aalap.data.entity.HomeSection
import com.music.aalap.ui.components.Loader
import com.music.aalap.ui.navigation.Routes
import com.music.aalap.ui.navigation.albumRoute
import com.music.aalap.ui.navigation.artistRoute
import com.music.aalap.ui.navigation.playlistRoute
import com.music.aalap.ui.theme.AppBackground
import com.music.aalap.ui.theme.AppPalette
import com.music.aalap.ui.theme.GridBackground
import com.music.aalap.ui.viewmodel.HomeViewModel
import java.time.LocalTime


@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun HomeScreen(navController: NavController){

    val homeViewModel : HomeViewModel = hiltViewModel()
    val home by homeViewModel.home.collectAsState()
    val albums by homeViewModel.albums.collectAsState()
    val artists by homeViewModel.artists.collectAsState()

    // Coming back to Home on a new day rebuilds the daily sections.
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) { homeViewModel.refreshIfNewDay(); homeViewModel.onResumeRefresh() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Surface(
        // The glow fills the whole page, so pulling down never reveals a differently tinted band.
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxSize()
            .aalapBackdrop()
            .statusBarsSteady()
    ) {
        // Aalap's pull-to-refresh (same on every screen); double-tapping Home triggers it too.
        com.music.aalap.ui.components.AalapRefresh(
            modifier = Modifier.fillMaxSize(),
            trigger = com.music.aalap.ui.navigation.HomeTabEvents.refresh,
            onRefresh = { homeViewModel.refresh().join() },
        ) {
        Box(Modifier.fillMaxSize()) {
        val feed = (home as? Response.Success)?.data
        // Each feed resolves independently — albums (new releases) often succeeds
        // while artists (personalized) gets rate-limited. Render whatever arrived
        // instead of casting blindly (which crashed when one feed was an Error).
        val albumsList = (albums as? Response.Success)?.data.orEmpty()
        val artistsList = (artists as? Response.Success)?.data.orEmpty()

        when {
            // Offline: no feed, just what's on the phone.
            com.music.aalap.data.preferences.OfflineState.isOffline -> {
                OfflineHome(navController)
            }

            // Aalap's own sections always show; Spotify's discovery rows join when they load
            // (a failed Spotify feed is retried when you come back to Home).
            feed != null || home is Response.Error -> {
                HomeFeedContent(navController, feed ?: com.music.aalap.data.entity.HomeFeedModel(greeting = "", sections = emptyList()))
            }

            // Still resolving the real personalized home feed. Show the loader even
            // if the new-releases/artists fallbacks already arrived from cache —
            // otherwise the old "Sum up" layout flashes for a beat before the real
            // Spotify-style feed swaps in.
            home is Response.Loading -> {
                com.music.aalap.ui.components.HomeSkeleton()
            }

            // Fallback: home feed errored but new-releases / artists came through.
            albumsList.isNotEmpty() || artistsList.isNotEmpty() -> {
                SumUpHomeScreen(navController = navController, albums = albumsList, artists = artistsList)
            }

            else -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Couldn't load music.\nCheck your connection and try again.",
                        color = com.music.aalap.ui.theme.TextPrimary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        }
        }
    }
}

private fun onHomeItemClick(navController: NavController, item: HomeItem) {
    when (item) {
        is HomeItem.Album -> navController.navigate(albumRoute(item.name, item.artists.ifBlank { item.subtitle }))
        is HomeItem.Artist -> navController.navigate(artistRoute(item.name, item.id))
        // Load the real playlist content by its Spotify id (daily mixes, etc).
        is HomeItem.Playlist ->
            if (item.id.isNotBlank()) navController.navigate(playlistRoute(item.id, item.name))
            else navController.navigate(albumRoute(item.name))
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun HomeFeedContent(navController: NavController, feed: HomeFeedModel) {
    // Aalap home: greeting + shortcut chips, a featured banner, a "Jump back in" tile
    // row (the feed's untitled shortcuts section), then the titled carousels in feed order.
    val sections = feed.sections
    // The personal rows (Jump back in, Made for you, stations, recently played, radios)
    // are built by Aalap from every service below; only general discovery rows are
    // kept from the Spotify feed.
    val personal = Regex("jump back|made for|station|recently played|radio|mix|for you|discover|on repeat|repeat rewind|your top|recents|recommended|artists you follow|for today|based on|because you", RegexOption.IGNORE_CASE)
    val carousels = sections.filter { it.title.isNotBlank() && !personal.containsMatchIn(it.title) }
    val homeViewModel: HomeViewModel = hiltViewModel()
    val quick by homeViewModel.quickPicks.collectAsState()
    val quickStatus by homeViewModel.quickPicksStatus.collectAsState()
    val recent by homeViewModel.recentlyPlayed.collectAsState()
    val jump by homeViewModel.jumpBackIn.collectAsState()
    val mixes by homeViewModel.dailyMixes.collectAsState()
    val stations by homeViewModel.stations.collectAsState()
    val releases by homeViewModel.newReleases.collectAsState()
    val radar by homeViewModel.releaseRadar.collectAsState()
    val today by homeViewModel.today.collectAsState()

    val gen by homeViewModel.refreshGen.collectAsState()
    val homeContext = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) { com.music.aalap.data.preferences.HomeSections.load(homeContext) }
    fun show(key: String) = com.music.aalap.data.preferences.HomeSections.shows(key)
    var editHome by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (editHome) com.music.aalap.ui.components.HomeSectionsDialog { editHome = false }
    // "More for you" opened: stays open until Aalap is closed.
    var showAllHome by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.music.aalap.ui.navigation.HomeTabEvents.refresh.collect { listState.animateScrollToItem(0) }
    }
    val homeScrolled by androidx.compose.runtime.remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = com.music.aalap.ui.components.BottomClearance),
        // Songs melt away under the clock bar once scrolled (they were cut in a hard line).
        modifier = Modifier.fillMaxSize().fadeTopWhen(homeScrolled)
    ) {
        item { BounceIn(0, gen) { HomeHeaderRow(navController) } }
        item { GenuineWarning() }
        item { com.music.aalap.ui.components.UpdateBanner() }
        item { ContinueCard() }
        item { LastWeekCard(navController) }
        // Aaj ka Aalap always first (it opens today's 30). Then the sections in the order you set
        // in "Edit Home" (each can be hidden there too). After a refresh, every section drops in
        // one after another, top to bottom.
        item { BounceIn(1, gen) { com.music.aalap.ui.components.TodayPlaylistSection(today) { navController.navigate(com.music.aalap.ui.navigation.Routes.Today.route) } } }
        // Minimal Home: the first few sections, then "More for you" opens the rest in place.
        var shownCount = 0
        val minimalCut = com.music.aalap.data.preferences.HomeSections.minimal && !showAllHome
        com.music.aalap.data.preferences.HomeSections.order.forEachIndexed { pos, key ->
            if (!show(key)) return@forEachIndexed
            if (minimalCut && shownCount >= com.music.aalap.data.preferences.HomeSections.MINIMAL_COUNT) return@forEachIndexed
            if (key != "recent" || recent.isNotEmpty()) if (key != "jump" || jump.isNotEmpty()) shownCount++
            val step = 2 + pos
            when (key) {
                "recent" -> if (recent.isNotEmpty()) item(key = "recent") { BounceIn(step, gen) { SongTileRow("Recently played", recent) } }
                "quick" -> item(key = "quick") { BounceIn(step, gen) { QuickPicksSection(quick, quickStatus, navController = navController) { homeViewModel.retryQuickPicks() } } }
                "radio" -> item(key = "radio") { BounceIn(step, gen) { com.music.aalap.ui.components.AalapRadioSection() } }
                "podcasts" -> item(key = "podcasts") { BounceIn(step, gen) { PodcastsHomeSection(navController) } }
                "charts" -> item(key = "charts") { BounceIn(step, gen) { ChartsRow(navController) } }
                "mixes" -> item(key = "mixes") { BounceIn(step, gen) { MadeForYouSection(mixes) } }
                "jump" -> if (jump.isNotEmpty()) item(key = "jump") { BounceIn(step, gen) { JumpBackInRow(navController, jump) } }
                "daily" -> item(key = "daily") { BounceIn(step, gen) { DailySongRows() } }
                "artistRadios" -> item(key = "artistRadios") { BounceIn(step, gen) { ArtistRadiosSection(stations) } }
                "releases" -> item(key = "releases") { BounceIn(step, gen) { NewReleasesSection(navController, releases, radar) } }
                "more" -> items(carousels.size) { i -> BounceIn(step + i, gen) { HomeFeedSection(navController, carousels[i]) } }
            }
        }
        if (minimalCut) item(key = "more-for-you") {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(top = 22.dp), contentAlignment = Alignment.Center) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .glass(RoundedCornerShape(50))
                        .clickable { showAllHome = true }
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                ) {
                    Text("More for you", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    Text("⌄", color = com.music.aalap.ui.theme.Saffron, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) {
                androidx.compose.material3.TextButton(onClick = { editHome = true }) {
                    Text("Edit Home", color = com.music.aalap.ui.theme.TextMuted, fontSize = 13.sp)
                }
            }
        }
        // The maker's mark, at the end of Home.
        item {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(top = 28.dp, end = 24.dp), contentAlignment = Alignment.CenterEnd) {
                com.music.aalap.ui.components.Signature()
            }
        }
    }
}

/**
 * Drops a section in from above with a soft spring each time [gen] changes (after a
 * refresh), [index] sections after the first, so the page fills top to bottom.
 */
@Composable
private fun BounceIn(index: Int, gen: Int, content: @Composable () -> Unit) {
    val t = remember { androidx.compose.animation.core.Animatable(1f) }
    // The section hides in the very frame the new content arrives (not a frame later),
    // so the swap and the bounce read as one motion.
    var shownGen by remember { androidx.compose.runtime.mutableIntStateOf(gen) }
    androidx.compose.runtime.LaunchedEffect(gen) {
        if (gen == 0 || gen == shownGen && t.value >= 1f) { shownGen = gen; return@LaunchedEffect }
        t.snapTo(0f)
        shownGen = gen
        kotlinx.coroutines.delay(minOf(index, 10) * 40L)
        t.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow))
    }
    // Starts invisible a little above its place and drops in with a slight overshoot,
    // so sections never show on top of each other mid-animation.
    // A Column (not a Box): some sections are several pieces that must stack, not overlap.
    Column(Modifier.graphicsLayer {
        val p = if (shownGen != gen) 0f else t.value
        translationY = (1f - p) * -20.dp.toPx()
        alpha = (p * 1.6f).coerceIn(0f, 1f) // fades in quickly as it drops
    }) { content() }
}

/** Greeting with the listener's name, profile avatar (opens Profile), and shortcut chips. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeHeaderRow(navController: NavController) {
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.music.aalap.data.api.ProfileCache.ensure(context)
    }
    // The Aalap name the user chose, else the connected account's name.
    val firstName = com.music.aalap.data.preferences.aalapDisplayName(
        context, com.music.aalap.data.api.ProfileCache.name.orEmpty(),
    ).trim().substringBefore(' ').ifBlank { null }
        // An account id that slipped in as a name (old cache) isn't shown either.
        ?.takeUnless { it.length >= 20 && it.all { c -> c.isLetterOrDigit() } && it.any { c -> c.isDigit() } }
    val greeting = when (java.time.LocalTime.now().hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Late-night listening"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 4.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(greeting, color = com.music.aalap.ui.theme.TextMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    firstName ?: "Aalap",
                    color = com.music.aalap.ui.theme.TextPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                // Which Aalap this is, at a glance (handy when phones run different builds).
                // When a newer one is already known (remembered answer, no network), the chip
                // says so and opens Profile's Update now.
                val chipContext = androidx.compose.ui.platform.LocalContext.current
                val newer = remember { com.music.aalap.AppUpdate.knownNewer(chipContext) }
                Text(
                    "v${com.music.aalap.BuildConfig.VERSION_NAME}" + if (newer != null) " · Update" else "",
                    // Smaller than the greeting above it: a quiet tag, not a heading.
                    color = if (newer != null) Color.White else com.music.aalap.ui.theme.Saffron.copy(alpha = 0.85f),
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    fontWeight = if (newer != null) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (newer != null) com.music.aalap.ui.theme.Saffron else com.music.aalap.ui.theme.Saffron.copy(alpha = 0.10f))
                        // Always opens Profile's update row, which checks for a newer Aalap.
                        .clickable { com.music.aalap.AppUpdate.openRequest.value = true }
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        // Ask Aalap: say a song, an artist or a mood.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(end = 10.dp)
                .size(44.dp)
                .glass(CircleShape)
                .clickable { com.music.aalap.di.VoiceAsk.start() },
        ) {
            androidx.compose.material3.Icon(
                painter = androidx.compose.ui.res.painterResource(R.drawable.ic_mic),
                contentDescription = "Ask Aalap: say a song, artist or mood",
                tint = com.music.aalap.ui.theme.Saffron,
                modifier = Modifier.size(22.dp),
            )
        }
        val photoVersion by com.music.aalap.data.preferences.ProfilePhoto.version.collectAsState()
        val avatarUrl: Any? = remember(photoVersion) { com.music.aalap.data.preferences.ProfilePhoto.get(context) }
            ?: com.music.aalap.data.api.ProfileCache.imageUrl
        // The photo opens the same account menu as in Library (profile, Blend, history, share).
        var showAccount by remember { androidx.compose.runtime.mutableStateOf(false) }
        if (showAccount) AccountSheet(
            account = com.music.aalap.data.entity.AccountModel(
                name = com.music.aalap.data.api.ProfileCache.name.orEmpty(),
                email = com.music.aalap.data.preferences.getAalapEmail(context),
                imageUrl = (avatarUrl as? java.io.File)?.path ?: (avatarUrl as? String).orEmpty(),
            ),
            navController = navController,
            onDismiss = { showAccount = false },
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(com.music.aalap.ui.theme.Saffron)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { showAccount = true },
        ) {
            if (avatarUrl != null) {
                GlideImage(
                    model = avatarUrl,
                    contentScale = ContentScale.Crop,
                    contentDescription = "Profile",
                    modifier = Modifier.size(44.dp),
                )
            } else {
                Text(firstName?.firstOrNull()?.uppercase() ?: "A", color = com.music.aalap.ui.theme.OnSaffron, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        HomeChip(androidx.compose.ui.graphics.vector.rememberVectorPainter(androidx.compose.material.icons.Icons.Default.Favorite), "Liked") {
            navController.navigate(Routes.Liked.route)
        }
        val newDownloads by com.music.aalap.di.Downloads.unseen.collectAsState()
        HomeChip(androidx.compose.ui.res.painterResource(R.drawable.ic_download), "Downloads", dot = newDownloads > 0) {
            navController.navigate(Routes.Downloads.route)
        }
        HomeChip(androidx.compose.ui.graphics.vector.rememberVectorPainter(androidx.compose.material.icons.Icons.Default.DateRange), "History") {
            navController.navigate(Routes.History.route)
        }
        HomeChip(androidx.compose.ui.res.painterResource(R.drawable.ic_blend), "Blend") {
            com.music.aalap.ui.components.BlendUi.open()
        }
        HomeChip(androidx.compose.ui.res.painterResource(R.drawable.ic_library_big), "Local files") {
            navController.navigate(Routes.LocalFiles.route)
        }
    }
}

@Composable
private fun HomeChip(icon: androidx.compose.ui.graphics.painter.Painter, label: String, dot: Boolean = false, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .then(Modifier.pressSquish(0.94f))
            .glass(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        androidx.compose.material3.Icon(icon, contentDescription = null, tint = com.music.aalap.ui.theme.Saffron, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (dot) NewDot(Modifier.padding(start = 6.dp))
    }
}

/**
 * Shown only when this copy of Aalap wasn't signed with Aalap's own key: someone rebuilt or
 * changed it, and it may not be safe. Points to the official download.
 */
@Composable
private fun GenuineWarning() {
    val context = LocalContext.current
    if (remember { com.music.aalap.AppUpdate.genuine(context) }) return
    Column(
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF7A1F1F))
            .clickable {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/vrajchauhan10/aalap/releases/latest"))) }
            }
            .padding(16.dp),
    ) {
        Text("This isn't the official Aalap", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(
            "This copy was changed by someone else and may not be safe. Tap to get the official app, then uninstall this one.",
            color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp,
        )
    }
}

/** The small "something new" dot (a new download). */
@Composable
fun NewDot(modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0xFFFF4D4D)))
}

/** Large card for the top item of the feed. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun FeaturedBanner(item: HomeItem, onClick: () -> Unit) {
    val subtitle = when (item) {
        is HomeItem.Album -> item.subtitle
        is HomeItem.Playlist -> item.subtitle
        is HomeItem.Artist -> "Artist"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .fillMaxWidth()
            .height(150.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(com.music.aalap.ui.theme.Saffron.copy(alpha = 0.85f), com.music.aalap.ui.theme.SaffronDeep.copy(alpha = 0.55f), com.music.aalap.ui.theme.Surface)
                )
            )
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("FOR YOU", color = com.music.aalap.ui.theme.OnSaffron.copy(alpha = 0.8f), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Spacer(Modifier.height(4.dp))
            Text(item.name, color = com.music.aalap.ui.theme.OnSaffron, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, lineHeight = 24.sp)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = com.music.aalap.ui.theme.OnSaffron.copy(alpha = 0.75f), fontSize = 12.sp, maxLines = 1)
            }
        }
        GlideImage(
            model = item.imageUrl,
            contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder),
            failure = placeholder(R.drawable.placeholder),
            contentDescription = item.name,
            modifier = Modifier
                .size(122.dp)
                .clip(if (item is HomeItem.Artist) CircleShape else RoundedCornerShape(18.dp)),
        )
    }
}

/**
 * "Continue listening": the song you were in the middle of when Aalap was closed, with how
 * far you got. Shown only until it's played again (the mini player has it too, but it's
 * easy to miss that tapping play there picks up where you left off).
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ContinueCard() {
    val player: com.music.aalap.ui.viewmodel.PlayerViewModel = hiltViewModel()
    val playing by player.currentSongPlayingState
    val songId by player.currentSongId
    val song = player.queue.value.firstOrNull { it.id == songId } ?: return
    var used by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val atMs = com.music.aalap.di.SongPlayer.pendingResumeMs(song.url) ?: return
    if (used || playing || !com.music.aalap.playback.PlaybackSync.worthContinuing(atMs, song.durationMs.toLong())) return
    fun clock(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .fillMaxWidth()
            .glass(RoundedCornerShape(18.dp))
            .clickable {
                used = true
                com.music.aalap.di.SongPlayer.play()
                player.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
            }
            .padding(10.dp),
    ) {
        GlideImage(
            model = song.coverUri, contentDescription = null, contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)),
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text("CONTINUE LISTENING", color = com.music.aalap.ui.theme.Saffron, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text(song.title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val total = song.durationMs.toLong()
            Text(
                if (total > 0) "${clock(atMs)} of ${clock(total)} · ${song.singer}" else "From ${clock(atMs)} · ${song.singer}",
                color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            if (total > 0) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { (atMs.toFloat() / total).coerceIn(0f, 1f) },
                    color = com.music.aalap.ui.theme.Saffron, trackColor = com.music.aalap.ui.theme.Hairline,
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                )
            }
        }
        androidx.compose.material3.Icon(
            painter = painterResource(R.drawable.play_svgrepo_com), contentDescription = "Continue",
            tint = com.music.aalap.ui.theme.Saffron, modifier = Modifier.size(30.dp),
        )
    }
}

/**
 * Mondays and Tuesdays: last week in one line (minutes and top artist), opening Wrapped.
 * From 24 December to 7 January: the year's Wrapped instead, and it opens by itself once
 * (the first time you come to Home in that week). Read in the background from the play log
 * (the History list keeps only a day, so the card had stopped showing).
 */
@Composable
private fun LastWeekCard(navController: NavController) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val today = remember { java.time.LocalDate.now() }
    val yearEnd = remember { com.music.aalap.data.preferences.WrappedStats.yearEndDue(today.year, today.monthValue, today.dayOfMonth, 0) }
    val summary by androidx.compose.runtime.produceState<Triple<String, Long, String?>?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val period = when {
                yearEnd != null -> com.music.aalap.data.preferences.ListeningPeriod.year(yearEnd)
                today.dayOfWeek.value <= 2 -> com.music.aalap.data.preferences.ListeningPeriod.week(today.minusDays(7))
                else -> return@withContext null
            }
            val since = period.from.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val plays = com.music.aalap.data.preferences.ListeningStats.plays(com.music.aalap.data.preferences.WrappedSource.plays(context, since))
                .filter { java.time.Instant.ofEpochMilli(it.entry.ts).atZone(java.time.ZoneId.systemDefault()).toLocalDate() in period }
            val finished = plays.filter { !it.skipped }
            if (finished.size < (if (period.isYear) 20 else 5)) return@withContext null
            val top = finished.map { it.entry.singer.substringBefore(",").trim() }.filter { it.isNotBlank() }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            Triple(if (period.isYear) "YOUR ${period.label} WRAPPED IS HERE" else "YOUR WEEK IN MUSIC", plays.sumOf { it.listenedMs } / 60_000, top)
        }
    }
    val s = summary ?: return
    fun open() {
        if (yearEnd != null) com.music.aalap.data.preferences.WrappedSource.openYear = yearEnd
        navController.navigate(Routes.Wrapped.route)
    }
    // The year-end story opens by itself, once a year.
    androidx.compose.runtime.LaunchedEffect(s) {
        val due = com.music.aalap.data.preferences.WrappedStats.yearEndDue(today.year, today.monthValue, today.dayOfMonth, com.music.aalap.data.preferences.WrappedSource.shownYear(context))
        if (due != null && due == yearEnd) {
            com.music.aalap.data.preferences.WrappedSource.setShownYear(context, due)
            kotlinx.coroutines.delay(1_200) // let Home settle first
            open()
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFF7A3A12), Color(0xFF2A1636))))
            .clickable { open() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.first, color = Color(0xFFFFC56B), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text(
                "${s.second} minutes" + (s.third?.let { " · most of all $it" } ?: ""),
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        Text("›", color = Color.White, fontSize = 24.sp)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun JumpBackInRow(navController: NavController, items: List<HomeItem>) {
    SectionHeader("Jump back in")
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) {
        items(items.size) { i ->
            val item = items[i]
            Box(
                contentAlignment = Alignment.BottomStart,
                modifier = Modifier
                    .size(124.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { onHomeItemClick(navController, item) },
            ) {
                GlideImage(
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    model = item.imageUrl,
                    loading = placeholder(R.drawable.placeholder),
                    failure = placeholder(R.drawable.placeholder),
                    contentDescription = item.name,
                )
                // Scrim so the name stays readable on any artwork.
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f)
                            )
                        )
                )
                Text(
                    text = item.name,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

/** Section title with Aalap's saffron accent bar. */
@Composable
private fun SectionHeader(title: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
    ) {
        Box(
            Modifier
                .size(width = 4.dp, height = 20.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(com.music.aalap.ui.theme.Saffron)
        )
        Spacer(Modifier.width(10.dp))
        Text(title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun HomeFeedSection(navController: NavController, section: HomeSection) {
    SectionHeader(section.title)
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp),
    ) {
        items(section.items.size) { i ->
            HomeFeedCard(section.items[i]) { onHomeItemClick(navController, section.items[i]) }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeFeedCard(item: HomeItem, onClick: () -> Unit) {
    val isArtist = item is HomeItem.Artist
    val subtitle = when (item) {
        is HomeItem.Album -> item.subtitle
        is HomeItem.Playlist -> item.subtitle
        is HomeItem.Artist -> "Artist"
    }
    Column(
        horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
        modifier = Modifier
            .width(140.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        GlideImage(
            modifier = Modifier
                .size(140.dp)
                .clip(if (isArtist) CircleShape else RoundedCornerShape(20.dp)),
            contentScale = ContentScale.Crop,
            model = item.imageUrl,
            loading = placeholder(R.drawable.placeholder),
            failure = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = item.name,
            color = com.music.aalap.ui.theme.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
        )
        Text(
            text = subtitle,
            color = com.music.aalap.ui.theme.TextMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun SumUpHomeScreen(navController : NavController, albums: List<AlbumsModel>, artists: List<ArtistsModel>) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .background(Color(AppBackground.toArgb()))
    ){

        GreetingSection()
        //ChipSection(chip = listOf(" All ", "Music", "Podcasts"))

        if (albums.isNotEmpty()) {
            HomePlaylistGrid(navController, albums)
            HomeAlbums(album = albums, navController)
        }
        //HomeRecentlyPlayed(navController, albums = listOf("karan aujla", "diljit", "fudfu", "frref", "frrf"))
        if (artists.isNotEmpty()) {
            HomeArtists(artists = artists, navController)
        }
        if (albums.isNotEmpty()) {
            ImageCard(navController, albums)
        }
    }
}



@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun GreetingSection(name : String = "User") {
    val currentHour = LocalTime.now().hour
    val greeting = when {
        currentHour < 12 -> "Good Morning"
        currentHour < 17 -> "Good Afternoon"
        else -> "Good Evening"
    }
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.Center) {
            Text(
                text = greeting,
                style = MaterialTheme.typography.headlineSmall,
                color = com.music.aalap.ui.theme.TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
                )
            Text(
                text = "Have a Nice Day",
                style = MaterialTheme.typography.bodyMedium,
                color = com.music.aalap.ui.theme.TextPrimary,
                fontSize = 13.sp
                )
        }
//        Icon(imageVector = Icons.Outlined.Person, contentDescription = "Profile", tint = com.music.aalap.ui.theme.TextPrimary)
    }
}

//@Composable
//fun ChipSection(
//    chip : List<String>
//) {
//    var selectedChip by remember {
//        mutableStateOf(0)
//    }
//    LazyRow{
//        items(chip.size){
//            Box(contentAlignment = Alignment.Center,
//                modifier = Modifier
//                    .padding(15.dp, 0.dp, 0.dp, 0.dp)
//                    .clickable {
//                        selectedChip = it
//                    }
//                    .clip(RoundedCornerShape(50.dp))
//                    .background(
//                        if (selectedChip == it) Color.Green
//                        else Color.Gray
//                    )
//                    .padding(10.dp, 5.dp)
//
//            ){
//                Text(text = chip[it], color = com.music.aalap.ui.theme.TextPrimary)
//            }
//        }
//    }
//}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HomePlaylistGrid(navController: NavController, albums: List<AlbumsModel>) {
    // Use up to 8 albums, but don't assume there are at least 8 (rate-limited /
    // small feeds can return fewer) — that previously caused IndexOutOfBounds.
    val gridAlbums = albums.take(8)

    val chunkedAlbums = gridAlbums.chunked(2)
    Log.d("giveme", chunkedAlbums.toString())
    Column(
        modifier = Modifier
            .padding(0.dp, 10.dp)
    ){
        repeat(chunkedAlbums.size){
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .padding(15.dp, 5.dp, 7.dp, 0.dp)
                    .fillMaxWidth()
            )
            {
                repeat(chunkedAlbums[it].size){ album ->
                    Row(
                        horizontalArrangement = Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(2.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(GridBackground.toArgb()))
                            .width(180.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                val albumModel = chunkedAlbums[it][album]
                                Log.d("check", albumModel.name)
                                navController.navigate(albumRoute(albumModel.name, albumModel.artists))
                            }
                    ) {
                        GlideImage(modifier = Modifier
                            .size(55.dp),
                            contentScale = ContentScale.Crop,
                            model = chunkedAlbums[it][album].coverUri,
                            loading = placeholder(R.drawable.placeholder),
                            failure = placeholder(R.drawable.placeholder),
                            contentDescription = "Profile")
                        Text(modifier = Modifier.padding(5.dp),
                            text = chunkedAlbums[it][album].name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = com.music.aalap.ui.theme.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )

                    }
                }

            }
        }
    }
}


@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HomeAlbums(
    album : List<AlbumsModel>,
    navController: NavController
) {
    val reversedAlbum = album.reversed().dropLast(1)
    Text(modifier = Modifier
        .padding(20.dp, 10.dp, 0.dp, 0.dp),
        text = "Albums",
        color = com.music.aalap.ui.theme.TextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold)
        LazyRow(modifier = Modifier.padding(6.dp)){
            items(reversedAlbum.size){ album ->
                Box(modifier = Modifier
                    .padding(10.dp)
                    .width(150.dp)
                    .height(195.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        navController.navigate(albumRoute(reversedAlbum[album].name, reversedAlbum[album].artists))
                    }
            ){
                Column(
                    horizontalAlignment = Alignment.Start,
                    ) {

                    GlideImage(modifier = Modifier
                        .size(150.dp),
                        contentScale = ContentScale.Crop,
                        model = reversedAlbum[album].coverUri,
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                        contentDescription = "Albums")
                    Text(
                        fontSize = 13.sp,
                        text = reversedAlbum[album].name,
                        textAlign = TextAlign.Center,
                        color = com.music.aalap.ui.theme.TextPrimary,
                        fontWeight = FontWeight.Bold)
                    Text(
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        text = reversedAlbum[album].artists,
                        color = Color.LightGray)
                }

            }
        }
    }
}

@Composable
fun HomeRecentlyPlayed(
    navController: NavController,
    albums : List<String>
) {
    Text(modifier = Modifier
        .padding(20.dp, 10.dp, 0.dp, 0.dp),
        text = "Recently Played",
        color = com.music.aalap.ui.theme.TextPrimary,
        fontSize = 23.sp,
        fontWeight = FontWeight.Bold)
    LazyRow(modifier = Modifier.padding(6.dp)){
        items(albums.size){
            Box(modifier = Modifier
                .padding(10.dp)
                .width(130.dp)
                .height(140.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    navController.navigate(Routes.Player.route)
                }
            ){
                Column(horizontalAlignment = Alignment.Start) {
                    Image(modifier = Modifier
                        .size(120.dp)
                        .background(Color.Green),
                        contentScale = ContentScale.Crop,
                        painter = painterResource(id = R.drawable.album),
                        contentDescription = "Albums")
                    Text(modifier = Modifier.padding(2.dp),
                        text = "Album name",
                        color = com.music.aalap.ui.theme.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp)
                }

            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HomeArtists(
    artists : List<ArtistsModel>,
    navController: NavController
) {
    Text(modifier = Modifier
        .padding(20.dp, 10.dp, 0.dp, 0.dp),
        text = "Best of Artists",
        color = com.music.aalap.ui.theme.TextPrimary,
        fontSize = 23.sp,
        fontWeight = FontWeight.Bold)
    LazyRow(modifier = Modifier.padding(6.dp)){
        items(artists.size){artist ->
            Box(modifier = Modifier
                .padding(10.dp)
                .width(150.dp)
                .height(200.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    Log.d("check", artists[artist].name)
                    navController.navigate(artistRoute(artists[artist].name, artists[artist].id))
                }
            ){
                Column(horizontalAlignment = Alignment.Start) {



                    GlideImage(modifier = Modifier
                        .size(150.dp),
                        contentScale = ContentScale.Crop,
                        model = artists[artist].coverUri,
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                        contentDescription = "Albums")
                    Text(modifier = Modifier.padding(2.dp),
                        text = "This is ${artists[artist].name}",
                        color = Color.LightGray,
                        fontSize = 11.sp)
                }

            }
        }
    }
}


@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ImageCard(
    navController: NavController,
    allAlbums: List<AlbumsModel>,
    modifier: Modifier = Modifier
) {

    val albums = allAlbums.takeLast(3)
    Text(modifier = Modifier
        .padding(20.dp, 10.dp, 0.dp, 0.dp),
        text = "Discover",
        color = com.music.aalap.ui.theme.TextPrimary,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold)
    Column(
        modifier = Modifier.padding(0.dp, 10.dp, 0.dp, 50.dp)
    ) {
        repeat(albums.size) { album ->
            Card(
                shape = RoundedCornerShape(15.dp),
                elevation = CardDefaults.cardElevation(
                    defaultElevation = 5.dp
                ),
                modifier = Modifier
                    .padding(15.dp)
                    .fillMaxWidth()
                    .height(380.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                       navController.navigate(albumRoute(albums[album].name, albums[album].artists))
                    }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                ) {
                    GlideImage(
                        modifier = Modifier.fillMaxSize(),
                        model = albums[album].coverUri,
                        contentDescription = "artists",
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                        contentScale = ContentScale.Crop
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color(AppBackground.toArgb())
                                    ),
                                    startY = 150f
                                )
                            )
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(0.dp, 0.dp, 0.dp, 30.dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            text = "Album : ${albums[album].name}",
                            style = TextStyle(color = com.music.aalap.ui.theme.TextPrimary, fontSize = 20.sp),
                            textAlign = TextAlign.Center
                        )

                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(100.dp))
    }
}

/** Offline banner, shown on Home and Library while offline. */
@Composable
fun OfflineBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val count = remember { com.music.aalap.data.preferences.getDownloadedSongs(context).size }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(com.music.aalap.ui.theme.SaffronDeep.copy(alpha = 0.22f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text("●", color = com.music.aalap.ui.theme.Saffron, fontSize = 10.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            "Offline · showing $count downloaded ${if (count == 1) "song" else "songs"}",
            color = com.music.aalap.ui.theme.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
        )
    }
}

/** Home while offline: your downloads, ready to play. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun OfflineHome(navController: NavController) {
    val context = LocalContext.current
    val playerViewModel: com.music.aalap.ui.viewmodel.PlayerViewModel = hiltViewModel()
    val songs = remember { com.music.aalap.data.preferences.getDownloadedSongs(context) }
    val offline = com.music.aalap.data.preferences.OfflineState

    fun playFrom(list: List<com.music.aalap.data.entity.SongsModel>, index: Int) {
        if (list.isEmpty()) return
        playerViewModel.updateQueue(list)
        playerViewModel.playSongAt(list, index, context)
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = com.music.aalap.ui.components.BottomClearance),
        modifier = Modifier.fillMaxSize().background(com.music.aalap.ui.theme.AppBackground),
    ) {
        item {
            Text(
                "You're offline",
                color = com.music.aalap.ui.theme.TextPrimary, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp),
            )
            Text(
                if (offline.manual) "Offline mode is on. Only downloaded music plays." else "No internet. Only downloaded music plays.",
                color = com.music.aalap.ui.theme.TextMuted, fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            OfflineBanner(Modifier.padding(top = 8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                if (songs.isNotEmpty()) {
                    OfflineAction("Play", filled = true) { playFrom(songs, 0) }
                    OfflineAction("Shuffle") { playFrom(songs.shuffled(), 0) }
                }
                if (offline.manual) OfflineAction("Go online") { offline.setManual(context, false) }
            }
        }
        if (songs.isEmpty()) {
            item {
                Text(
                    "Nothing downloaded yet. Go online and tap the download button on any song, album or playlist.",
                    color = com.music.aalap.ui.theme.TextMuted, fontSize = 14.sp,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
        items(songs.size) { i ->
            val song = songs[i]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { playFrom(songs, i) }
                    .padding(horizontal = 20.dp, vertical = 7.dp),
            ) {
                GlideImage(
                    model = song.coverUri, contentDescription = null, contentScale = ContentScale.Crop,
                    loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier.size(50.dp).clip(RoundedCornerShape(12.dp)),
                )
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(song.title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(com.music.aalap.ui.components.shortArtists(song.singer), color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun OfflineAction(label: String, filled: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = if (filled) com.music.aalap.ui.theme.OnSaffron else com.music.aalap.ui.theme.TextPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .glass(RoundedCornerShape(50))
            .background(if (filled) com.music.aalap.ui.theme.Saffron else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    )
}

/** Mood categories: calm pills in one scrolling row, each with a small colour dot. */
@Composable
private fun MoodRow(navController: NavController) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 20.dp),
        modifier = Modifier.padding(vertical = 4.dp),
    ) {
        val moods = com.music.aalap.data.api.Mood.entries
        items(moods.size) { i ->
            val mood = moods[i]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .glass(RoundedCornerShape(50))
                    .clickable { navController.navigate("mood/${mood.name}") }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color(mood.colors.first)))
                Spacer(Modifier.width(8.dp))
                Text(mood.label, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/**
 * Today's charts. "Top 50" is what's played the most; "Trending" (Spotify's Viral 50)
 * is what's rising fastest and being shared most right now, often new songs before
 * they reach the Top 50.
 */
@Composable
private fun ChartsRow(navController: NavController) {
    HomeHeader("Today's charts", "Top 50: played the most · Trending: rising the fastest")
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) {
        items(com.music.aalap.data.api.CHARTS.size) { i ->
            val chart = com.music.aalap.data.api.CHARTS[i]
            val accent = Color(chart.colors.first)
            Column(
                modifier = Modifier
                    .size(width = 148.dp, height = 132.dp)
                    .glass(RoundedCornerShape(20.dp))
                    .clickable { navController.navigate(playlistRoute(chart.id, chart.title)) },
            ) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(accent))
                Column(Modifier.padding(14.dp)) {
                    val trending = chart.title.startsWith("Viral")
                    Text(if (trending) "TRENDING" else "TOP 50", color = accent, fontSize = if (trending) 19.sp else 22.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    Text(chart.title.substringAfter(" 50 "), color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(chart.subtitle, color = com.music.aalap.ui.theme.TextMuted, fontSize = 11.sp, maxLines = 2, lineHeight = 13.sp)
                }
            }
        }
    }
}

/** Fresh picks for today and your all-time favourites, as playable tile rows. */
@Composable
private fun DailySongRows() {
    val homeViewModel: HomeViewModel = hiltViewModel()
    val picks by homeViewModel.dailyPicks.collectAsState()
    val favourites by homeViewModel.favourites.collectAsState()
    // Each fresh pick starts its own radio; favourites play as a list. New picks
    // cross-fade in after a refresh instead of snapping.
    androidx.compose.animation.Crossfade(
        targetState = picks,
        animationSpec = androidx.compose.animation.core.tween(450),
        label = "freshPicks",
    ) { list ->
        if (list.isNotEmpty()) Column { SongTileRow("Fresh picks for you", list, radio = true) }
    }
    androidx.compose.animation.Crossfade(
        targetState = favourites,
        animationSpec = androidx.compose.animation.core.tween(450),
        label = "favourites",
    ) { list ->
        if (list.isNotEmpty()) Column { SongTileRow("Your all-time favourites", list) }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SongTileRow(title: String, songs: List<com.music.aalap.data.entity.SongsModel>, radio: Boolean = false) {
    val context = LocalContext.current
    val playerViewModel: com.music.aalap.ui.viewmodel.PlayerViewModel = hiltViewModel()
    SectionHeader(title)
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) {
        items(songs.size) { i ->
            val song = songs[i]
            Column(
                modifier = Modifier
                    .width(132.dp)
                    .clickable {
                        if (radio) {
                            playerViewModel.playWithRadio(song, context)
                        } else {
                            playerViewModel.updateQueue(songs)
                            playerViewModel.playSongAt(songs, i, context)
                        }
                    },
            ) {
                GlideImage(
                    model = song.coverUri, contentDescription = song.title, contentScale = ContentScale.Crop,
                    loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier.size(132.dp).clip(RoundedCornerShape(18.dp)),
                )
                Spacer(Modifier.height(8.dp))
                Text(song.title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(com.music.aalap.ui.components.shortArtists(song.singer), color = com.music.aalap.ui.theme.TextMuted, fontSize = 11.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}
