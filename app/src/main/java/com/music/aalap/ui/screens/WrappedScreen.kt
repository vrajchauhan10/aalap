package com.music.aalap.ui.screens

import com.music.aalap.ui.theme.statusBarsSteady
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.aalap.R
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.preferences.HistoryEntry
import com.music.aalap.data.preferences.ListeningPeriod
import com.music.aalap.data.preferences.WrappedStats
import com.music.aalap.ui.share.ShareCards
import com.music.aalap.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

private val Cream = Color(0xFFFAEEDA)
private val SaffronC = Color(0xFFFF8A3D)
private val GoldC = Color(0xFFFFC56B)

/** One colour per slide, so each feels like its own page of the story. */
private val SlideColours = listOf(
    Color(0xFF412402), // minutes: ember
    Color(0xFF4B1528), // the song you loved: deep rose
    Color(0xFF26215C), // top artist: indigo
    Color(0xFF04342C), // top songs: deep teal
    Color(0xFF173404), // new discoveries: forest
    Color(0xFF042C53), // when you listen: night blue
    Color(0xFF3C3489), // your languages: violet
    Color(0xFF4A1B0C), // your rasa: terracotta
    Color(0xFF2C2C2A), // summary: charcoal
)
private const val SLIDES = 9
private const val SLIDE_MS = 7_000

private data class WrappedData(
    val periodLabel: String,
    val plays: Int,
    val minutes: Long,
    val topArtist: Pair<String, String>?, // name to cover image
    val topArtistPlays: Int,
    val topSongs: List<Pair<HistoryEntry, Int>>,
    val topSongMinutes: Long,
    val topArtists: List<Pair<String, Int>>,
    val manySongs: List<Pair<HistoryEntry, Int>>, // up to 40, for the mood
    val perHour: IntArray,
    val streakDays: Int,
    val activeDays: Int,
    val distinctSongs: Int,
    val newArtists: Int,
    val newSongs: Int,
    val topNewArtist: Triple<String, String, Int>?, // name, cover, plays
)

/** What Aalap knows about the songs themselves: your mood (rasa) and your languages. */
private data class Insights(
    val mood: List<Pair<WrappedStats.Rasa, Double>> = emptyList(),
    val languages: List<Pair<String, Double>> = emptyList(),
)

/** Minutes listened in [period] (for the comparison with the one before). */
private fun minutesIn(all: List<HistoryEntry>, period: ListeningPeriod): Long =
    com.music.aalap.data.preferences.ListeningStats.plays(all).filter { it.entry.date() in period }.sumOf { it.listenedMs } / 60_000

private fun HistoryEntry.date(): LocalDate = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate()
private fun HistoryEntry.hour(): Int = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).hour
private fun HistoryEntry.artist() = singer.substringBefore(",").trim()
private fun HistoryEntry.toSong() = SongsModel(songId, title, album, singer, image, url, spotifyTrackId, durationMs = durationMs)

private fun buildWrapped(all: List<HistoryEntry>, period: ListeningPeriod): WrappedData {
    // Counted exactly like History (ListeningStats): real listening time, skips left out.
    val timed = com.music.aalap.data.preferences.ListeningStats.plays(all).filter { it.entry.date() in period }
    val plays = timed.map { it.entry }
    val finished = timed.filter { !it.skipped }
    val artists = finished.map { it.entry }.filter { it.artist().isNotBlank() }.groupBy { it.artist().lowercase() }
        .map { (_, p) -> (p.firstOrNull { it.artist() != it.artist().uppercase() }?.artist() ?: p.first().artist()) to p }
        .sortedByDescending { it.second.size }
    val bySong = finished.groupBy { "${it.entry.title.lowercase().substringBefore(" (")}|${it.entry.artist().lowercase()}" }
        .values.sortedByDescending { it.size }
    val perHour = IntArray(24).also { h -> plays.forEach { h[it.hour()]++ } }
    // New to you: artists and songs whose first-ever play falls in this period.
    val start = period.from.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val heardBefore = all.filter { it.ts < start }
    val oldArtists = heardBefore.mapTo(HashSet()) { it.artist().lowercase() }
    val oldSongs = heardBefore.mapTo(HashSet()) { "${it.title.lowercase().substringBefore(" (")}|${it.artist().lowercase()}" }
    val newArtistList = artists.filter { it.first.lowercase() !in oldArtists }
    // Longest run of consecutive days with at least one play.
    val days = plays.map { it.date() }.toSortedSet().toList()
    var best = if (days.isEmpty()) 0 else 1; var run = best
    for (i in 1 until days.size) {
        run = if (days[i - 1].plusDays(1) == days[i]) run + 1 else 1
        best = maxOf(best, run)
    }
    return WrappedData(
        periodLabel = period.label,
        plays = finished.size,
        minutes = timed.sumOf { it.listenedMs } / 60_000,
        // The cover of their most-played song (their latest play's album could be anyone's compilation).
        topArtist = artists.firstOrNull()?.let { (a, p) ->
            a to (p.groupBy { it.title.lowercase() }.maxByOrNull { it.value.size }?.value?.first()?.image ?: p.first().image)
        },
        topArtistPlays = artists.firstOrNull()?.second?.size ?: 0,
        topSongs = bySong.take(5).map { it.first().entry to it.size },
        topSongMinutes = bySong.firstOrNull()?.sumOf { it.listenedMs }?.div(60_000) ?: 0,
        topArtists = artists.take(5).map { (a, p) -> a to p.size },
        manySongs = bySong.take(40).map { it.first().entry to it.size },
        perHour = perHour,
        streakDays = best,
        activeDays = days.size,
        distinctSongs = bySong.size,
        newArtists = newArtistList.size,
        newSongs = bySong.count { g -> "${g.first().entry.title.lowercase().substringBefore(" (")}|${g.first().entry.artist().lowercase()}" !in oldSongs },
        topNewArtist = newArtistList.firstOrNull()?.let { (a, p) -> Triple(a, p.first().image, p.size) },
    )
}

/** Your mood and languages over the period, from what Aalap knows of your most-played songs. IO thread. */
private fun insightsOf(context: android.content.Context, songs: List<Pair<HistoryEntry, Int>>): Insights = runCatching {
    if (songs.isEmpty()) return Insights()
    val db = com.music.aalap.data.recommendation.engine.RecoDb.get(context)
    val canon = db.resolveAll(songs.map { com.music.aalap.data.recommendation.engine.SongBridge.toCandidate(it.first.toSong()) })
    val vibes = com.music.aalap.data.recommendation.engine.VibeStore.vibes(context, canon)
    val feels = HashMap<com.music.aalap.data.recommendation.engine.Feel, Double>()
    val langs = HashMap<String, Double>()
    songs.zip(canon).forEach { (p, s) ->
        com.music.aalap.data.recommendation.engine.VibeStore.language(context, s).lowercase().takeIf { it.isNotBlank() }?.let {
            val l = if (it == "urdu") "hindi" else it
            langs[l] = (langs[l] ?: 0.0) + p.second
        }
        val v = vibes[s.id]?.takeIf { it.known } ?: return@forEach
        v.weights.forEach { (f, w) -> feels[f] = (feels[f] ?: 0.0) + w * p.second }
    }
    val total = langs.values.sum()
    Insights(
        WrappedStats.rasas(feels),
        if (total <= 0) emptyList() else langs.entries.sortedByDescending { it.value }.map { it.key.replaceFirstChar { c -> c.uppercase() } to it.value / total },
    )
}.getOrDefault(Insights())

/**
 * "Aalap Wrapped" as a story: nine slides (minutes, the song you loved, top artist, top songs,
 * new discoveries, when you listen, languages, your rasa, and a summary to share as a picture
 * or a video), with your most-played song playing behind it. Tap right for the
 * next, left for the one before, hold to pause.
 * Each slide moves on by itself after 7 s; the animation clock only runs while the screen is
 * showing, so nothing ticks in the background.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun WrappedScreen(navController: NavController) {
    val context = LocalContext.current
    val playerViewModel: PlayerViewModel = hiltViewModel()
    // The year-end story opens straight on the year.
    val openYear = remember { com.music.aalap.data.preferences.WrappedSource.openYear.also { com.music.aalap.data.preferences.WrappedSource.openYear = null } }
    // This week first: a week fills up fast enough to be worth a look every few days.
    val periods = remember {
        val today = LocalDate.now()
        val years = listOfNotNull(
            openYear?.takeIf { it != today.year }?.let { ListeningPeriod.year(it) to "$it" },
            ListeningPeriod.year(today.year) to "This year",
        )
        listOf(
            ListeningPeriod.week(today) to "This week",
            ListeningPeriod.week(today.minusDays(7)) to "Last week",
            ListeningPeriod.month(YearMonth.now()) to "This month",
            ListeningPeriod.month(YearMonth.now().minusMonths(1)) to "Last month",
        ) + years
    }
    // Read once, in the background: every play (earlier ones tell which artists are new to you).
    var history by remember { mutableStateOf<List<HistoryEntry>?>(null) }
    var period by remember { mutableStateOf(periods[0].first) }
    LaunchedEffect(Unit) {
        val all = withContext(Dispatchers.IO) { com.music.aalap.data.preferences.WrappedSource.plays(context, 0L) }
        // The year-end story opens on the year; early in the week, last week (little to show yet).
        period = openYear?.let { y -> periods.first { it.first.isYear && it.first.from.year == y }.first } ?: run {
            val thisWeek = periods[0].first
            val few = com.music.aalap.data.preferences.ListeningStats.plays(all).count { it.entry.date() in thisWeek && !it.skipped } < 5
            if (few) periods[1].first else thisWeek
        }
        history = all
    }
    val loaded = history ?: emptyList()
    val data = remember(period, history) { buildWrapped(loaded, period) }
    val before = remember(period, history) { minutesIn(loaded, period.previous()) }
    var insights by remember(period, history) { mutableStateOf(Insights()) }
    LaunchedEffect(period, history) { if (history != null) insights = withContext(Dispatchers.IO) { insightsOf(context, data.manySongs) } }
    val mood = insights.mood
    var making by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // Your most-played song plays behind the story (the period's own, so switching to the year
    // switches the song). The speaker button turns it off and on; leaving keeps it playing.
    var sound by remember { mutableStateOf(true) }
    val topSong = data.topSongs.firstOrNull()?.first
    LaunchedEffect(topSong?.url) {
        if (history == null || topSong == null || topSong.url.isBlank()) return@LaunchedEffect
        playerViewModel.playWithRadio(topSong.toSong(), context, showPlayer = false)
        sound = true
    }
    var slide by remember(period, history) { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    val progress = remember(period, history, slide) { Animatable(0f) }
    LaunchedEffect(period, history, slide, paused) {
        if (paused || history == null || data.plays == 0) return@LaunchedEffect
        val left = ((1f - progress.value) * SLIDE_MS).toInt()
        progress.animateTo(1f, tween(left, easing = LinearEasing))
        if (slide < SLIDES - 1) slide++
    }

    val bg = SlideColours[slide]
    Box(
        Modifier
            .fillMaxSize()
            .background(bg)
            // Keyed on everything the slide counter is keyed on: a stale handler kept changing
            // the counter from before your plays loaded, so taps did nothing.
            .pointerInput(period, history) {
                detectTapGestures(
                    onPress = { paused = true; tryAwaitRelease(); paused = false },
                    onTap = { o ->
                        if (o.x > size.width / 3f) { if (slide < SLIDES - 1) slide++ }
                        else if (slide > 0) slide--
                    },
                )
            }
    ) {
        Column(Modifier.fillMaxSize().statusBarsSteady().navigationBarsPadding().padding(horizontal = 18.dp)) {
            // Story bars: one per slide, filling while it shows.
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(SLIDES) { i ->
                    val f = when { i < slide -> 1f; i == slide -> progress.value; else -> 0f }
                    Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Cream.copy(alpha = 0.28f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(f).background(Cream))
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    periods.forEach { (m, label) ->
                        val sel = m == period
                        Text(
                            label, color = if (sel) Color(0xFF1A0E05) else Cream, fontSize = 12.sp,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.padding(end = 6.dp).clip(RoundedCornerShape(50))
                                .background(if (sel) GoldC else Cream.copy(alpha = 0.12f))
                                .clickable { period = m }.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                if (topSong?.url?.isNotBlank() == true) Icon(
                    androidx.compose.ui.res.painterResource(if (sound) R.drawable.ic_volume_on else R.drawable.ic_volume_off),
                    if (sound) "Turn the music off" else "Turn the music on", tint = Cream,
                    modifier = Modifier.padding(start = 8.dp).size(24.dp).clickable {
                        sound = !sound
                        if (sound) com.music.aalap.di.SongPlayer.play() else com.music.aalap.di.SongPlayer.pause()
                    },
                )
                Icon(Icons.Default.Close, "Close", tint = Cream,
                    modifier = Modifier.padding(start = 8.dp).size(26.dp).clickable { navController.navigateUp() })
            }

            Box(Modifier.weight(1f).fillMaxWidth().padding(top = 20.dp)) {
                if (history == null) {
                    Text("Gathering your music…", color = Cream.copy(alpha = 0.8f), fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
                } else if (data.plays == 0) {
                    Column(Modifier.align(Alignment.Center)) {
                        Text("Nothing yet", color = Cream, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                        Text("Play some music this ${period.unit} and your Wrapped fills itself in.",
                            color = Cream.copy(alpha = 0.7f), fontSize = 15.sp)
                    }
                } else AnimatedContent(slide, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(200)) }, label = "slide") { s ->
                    when (s) {
                        0 -> MinutesSlide(data, before, period.unit)
                        1 -> LovedSongSlide(data, sound)
                        2 -> ArtistSlide(data)
                        3 -> TopSongsSlide(data)
                        4 -> DiscoverSlide(data)
                        5 -> ClockSlide(data)
                        6 -> LanguagesSlide(insights.languages)
                        7 -> RasaSlide(mood)
                        else -> SummarySlide(data, insights, making,
                            onShareImage = {
                                val card = ShareCards.wrappedCard(
                                    context, period = data.periodLabel, minutes = data.minutes, plays = data.plays,
                                    topArtist = data.topArtist?.first.orEmpty(),
                                    topSongs = data.topSongs.map { it.first.title },
                                    topArtists = data.topArtists.map { it.first },
                                    personality = mood.firstOrNull()?.first?.let { "${it.title} · ${it.meaning}" }
                                        ?: WrappedStats.listener(data.perHour).first,
                                )
                                ShareCards.share(context, card, "aalap-wrapped", "My ${data.periodLabel} on Aalap")
                            },
                            onShareVideo = {
                                if (!making) {
                                    making = true
                                    paused = true
                                    scope.launch {
                                        val file = withContext(Dispatchers.Default) {
                                            runCatching { com.music.aalap.ui.share.WrappedVideo.make(context, videoSlides(data, insights, before, period.unit)) }.getOrNull()
                                        }
                                        making = false
                                        paused = false
                                        if (file != null) com.music.aalap.ui.share.WrappedVideo.share(context, file, "My ${data.periodLabel} on Aalap")
                                        else android.widget.Toast.makeText(context, "Couldn't make the video. Try again.", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        )
                    }
                }
            }
            Text("Tap to continue · hold to pause", color = Cream.copy(alpha = 0.45f), fontSize = 11.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 10.dp))
        }
    }
}

@Composable
private fun Kicker(text: String) =
    Text(text.uppercase(), color = GoldC, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)

@Composable
private fun MinutesSlide(data: WrappedData, before: Long, unit: String) {
    // The number counts up as the slide opens.
    val shown = remember { Animatable(0f) }
    LaunchedEffect(data.minutes) { shown.animateTo(data.minutes.toFloat(), tween(1_400)) }
    Column(Modifier.fillMaxSize()) {
        Kicker("Your ${data.periodLabel} in music")
        Spacer(Modifier.weight(1f))
        Text("%,d".format(shown.value.toLong()), color = Cream, fontSize = 84.sp, fontWeight = FontWeight.Bold, lineHeight = 88.sp)
        Text("minutes of music", color = Cream, fontSize = 20.sp)
        val hours = data.minutes / 60
        Text(if (hours >= 24) "That's ${hours / 24} full days and ${hours % 24} hours." else "That's about $hours hours.",
            color = GoldC, fontSize = 16.sp, modifier = Modifier.padding(top = 14.dp))
        if (before > 0) {
            val diff = data.minutes - before
            val span = "the $unit"
            Text(when {
                diff > 0 -> "$diff minutes more than $span before"
                diff < 0 -> "${-diff} minutes less than $span before"
                else -> "Same as $span before"
            }, color = Cream.copy(alpha = 0.75f), fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("${data.plays}", "plays")
            Stat("${data.distinctSongs}", "songs")
            Stat("${data.streakDays}", "day streak")
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Stat(value: String, label: String) {
    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Cream.copy(alpha = 0.10f)).padding(12.dp)) {
        Text(value, color = Cream, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Cream.copy(alpha = 0.7f), fontSize = 12.sp)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun LovedSongSlide(data: WrappedData, playing: Boolean) {
    val (song, plays) = data.topSongs.firstOrNull() ?: return
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Kicker("The song you couldn't stop playing")
        Spacer(Modifier.weight(1f))
        GlideImage(model = song.image, contentDescription = song.title, contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
            modifier = Modifier.fillMaxWidth(0.78f).aspectRatio(1f).clip(RoundedCornerShape(20.dp)))
        Spacer(Modifier.height(20.dp))
        Text(song.title, color = Cream, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(song.singer, color = Cream.copy(alpha = 0.75f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(14.dp))
        Text("Played $plays ${if (plays == 1) "time" else "times"}" + if (data.topSongMinutes > 0) " · ${data.topSongMinutes} minutes" else "",
            color = GoldC, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        if (song.url.isNotBlank() && playing) Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(Cream.copy(alpha = 0.14f)).padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_volume_on), null, tint = Cream, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Playing now", color = Cream, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ArtistSlide(data: WrappedData) {
    val (name, image) = data.topArtist ?: return
    val share = if (data.plays > 0) data.topArtistPlays * 100 / data.plays else 0
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Kicker("Your top artist")
        Spacer(Modifier.weight(1f))
        GlideImage(model = image, contentDescription = name, contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
            modifier = Modifier.size(200.dp).clip(CircleShape).border(4.dp, GoldC, CircleShape))
        Spacer(Modifier.height(18.dp))
        Text(name, color = Cream, fontSize = 32.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("${data.topArtistPlays} plays · $share% of everything you played", color = GoldC, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.weight(1f))
        data.topArtists.drop(1).forEachIndexed { i, (a, n) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Text("${i + 2}", color = GoldC, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp))
                Text(a, color = Cream, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$n plays", color = Cream.copy(alpha = 0.7f), fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun TopSongsSlide(data: WrappedData) {
    Column(Modifier.fillMaxSize()) {
        Kicker("Your top songs")
        Spacer(Modifier.height(24.dp))
        data.topSongs.forEachIndexed { i, (entry, plays) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                Text("${i + 1}", color = if (i == 0) GoldC else Cream.copy(alpha = 0.7f), fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp))
                GlideImage(model = entry.image, contentDescription = null, contentScale = ContentScale.Crop,
                    loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier.size(if (i == 0) 72.dp else 58.dp).clip(RoundedCornerShape(12.dp)))
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(entry.title, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(entry.singer, color = Cream.copy(alpha = 0.7f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("$plays×", color = GoldC, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ClockSlide(data: WrappedData) {
    val (title, line) = WrappedStats.listener(data.perHour)
    val peak = WrappedStats.peakHour(data.perHour)
    val max = (data.perHour.maxOrNull() ?: 0).coerceAtLeast(1)
    Column(Modifier.fillMaxSize()) {
        Kicker("When you listen")
        Spacer(Modifier.weight(1f))
        Text(title, color = Cream, fontSize = 38.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
        Text(line, color = Cream.copy(alpha = 0.8f), fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(28.dp))
        // Your day, hour by hour: the tallest bar is when you listen most.
        BoxWithConstraints(Modifier.fillMaxWidth().height(140.dp)) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                data.perHour.forEachIndexed { h, n ->
                    Box(Modifier.weight(1f).fillMaxHeight(0.04f + 0.96f * n / max).clip(RoundedCornerShape(3.dp))
                        .background(if (h == peak) GoldC else Cream.copy(alpha = 0.35f)))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("12 am", "6 am", "12 pm", "6 pm", "11 pm").forEach { Text(it, color = Cream.copy(alpha = 0.6f), fontSize = 11.sp) }
        }
        peak?.let { Text("Your peak: ${WrappedStats.hourLabel(it)}", color = GoldC, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 18.dp)) }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("${data.activeDays}", "days with music")
            Stat("${data.streakDays}", "days in a row")
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun RasaSlide(mood: List<Pair<WrappedStats.Rasa, Double>>) {
    Column(Modifier.fillMaxSize()) {
        Kicker("Your rasa")
        Spacer(Modifier.weight(1f))
        val top = mood.firstOrNull()
        if (top == null) {
            Text("Still listening", color = Cream, fontSize = 40.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
            Text("Aalap is still learning the mood of your songs.", color = Cream.copy(alpha = 0.8f), fontSize = 16.sp)
        } else {
            Text(top.first.title, color = Cream, fontSize = 52.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, lineHeight = 56.sp)
            Text("The rasa of ${top.first.meaning}. ${top.first.line}", color = Cream.copy(alpha = 0.85f), fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(26.dp))
            ShareBars(mood.take(5).map { (r, v) -> "${r.title} · ${r.meaning}" to v })
        }
        Spacer(Modifier.weight(1.4f))
    }
}

/** Labelled bars of shares (0..1), the first one in gold. */
@Composable
private fun ShareBars(rows: List<Pair<String, Double>>) {
    rows.forEachIndexed { i, (label, share) ->
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(label, color = Cream, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text("${Math.round(share * 100)}%", color = GoldC, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Cream.copy(alpha = 0.15f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(share.toFloat().coerceIn(0.02f, 1f)).background(if (i == 0) GoldC else Cream.copy(alpha = 0.55f)))
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun DiscoverSlide(data: WrappedData) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Kicker("New to you")
        Spacer(Modifier.weight(1f))
        Text("${data.newArtists}", color = Cream, fontSize = 84.sp, fontWeight = FontWeight.Bold, lineHeight = 88.sp)
        Text(if (data.newArtists == 1) "artist you'd never played before" else "artists you'd never played before", color = Cream, fontSize = 18.sp)
        Text("and ${data.newSongs} new songs", color = GoldC, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
        data.topNewArtist?.let { (name, image, plays) ->
            Spacer(Modifier.height(30.dp))
            Text("YOUR BEST FIND", color = GoldC, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Spacer(Modifier.height(12.dp))
            GlideImage(model = image, contentDescription = name, contentScale = ContentScale.Crop,
                loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
                modifier = Modifier.size(130.dp).clip(CircleShape).border(3.dp, GoldC, CircleShape))
            Text(name, color = Cream, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$plays plays already", color = Cream.copy(alpha = 0.75f), fontSize = 14.sp)
        }
        Spacer(Modifier.weight(1.2f))
    }
}

@Composable
private fun LanguagesSlide(languages: List<Pair<String, Double>>) {
    Column(Modifier.fillMaxSize()) {
        Kicker("Your languages")
        Spacer(Modifier.weight(1f))
        val top = languages.firstOrNull()
        if (top == null) {
            Text("Still listening", color = Cream, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        } else {
            Text(top.first, color = Cream, fontSize = 52.sp, fontWeight = FontWeight.Bold)
            Text(if (languages.size == 1) "Every song in one language." else "${Math.round(top.second * 100)}% of your songs, across ${languages.size} languages.",
                color = Cream.copy(alpha = 0.85f), fontSize = 16.sp)
            Spacer(Modifier.height(26.dp))
            ShareBars(languages.take(5))
        }
        Spacer(Modifier.weight(1.4f))
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SummarySlide(data: WrappedData, insights: Insights, making: Boolean, onShareImage: () -> Unit, onShareVideo: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Kicker("Your ${data.periodLabel}, wrapped")
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlideImage(model = data.topSongs.firstOrNull()?.first?.image, contentDescription = null, contentScale = ContentScale.Crop,
                loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
                modifier = Modifier.size(120.dp).clip(RoundedCornerShape(18.dp)))
            Spacer(Modifier.width(16.dp))
            Column {
                Text("%,d".format(data.minutes), color = Cream, fontSize = 40.sp, fontWeight = FontWeight.Bold, lineHeight = 42.sp)
                Text("minutes", color = Cream.copy(alpha = 0.75f), fontSize = 14.sp)
                insights.mood.firstOrNull()?.let { Text("${it.first.title} · ${it.first.meaning}", color = GoldC, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
            }
        }
        Spacer(Modifier.height(22.dp))
        Row {
            Column(Modifier.weight(1f)) {
                Text("TOP ARTISTS", color = GoldC, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                data.topArtists.take(5).forEachIndexed { i, (a, _) ->
                    Text("${i + 1}  $a", color = Cream, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("TOP SONGS", color = GoldC, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                data.topSongs.take(5).forEachIndexed { i, (e, _) ->
                    Text("${i + 1}  ${e.title}", color = Cream, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("${data.plays}", "plays")
            Stat("${data.newArtists}", "new artists")
            Stat(insights.languages.firstOrNull()?.first ?: "–", "top language")
        }
        Spacer(Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(SaffronC).clickable(enabled = !making, onClick = onShareVideo).padding(vertical = 15.dp),
        ) {
            if (making) androidx.compose.material3.CircularProgressIndicator(color = Color(0xFF1A0E05), strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            else Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color(0xFF1A0E05), modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (making) "Making your video…" else "Share as video", color = Color(0xFF1A0E05), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).border(1.dp, Cream.copy(alpha = 0.5f), RoundedCornerShape(50)).clickable(onClick = onShareImage).padding(vertical = 13.dp),
        ) {
            Icon(Icons.Default.Share, contentDescription = null, tint = Cream, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Share as picture", color = Cream, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** The story as video cards: one per slide, drawn by [com.music.aalap.ui.share.WrappedVideo]. */
private fun videoSlides(data: WrappedData, insights: Insights, before: Long, unit: String): List<com.music.aalap.ui.share.WrappedVideo.Card> {
    val c = { col: Color -> android.graphics.Color.argb(255, (col.red * 255).toInt(), (col.green * 255).toInt(), (col.blue * 255).toInt()) }
    val C = com.music.aalap.ui.share.WrappedVideo::Card
    val song = data.topSongs.firstOrNull()
    val diff = data.minutes - before
    return listOfNotNull(
        C(c(SlideColours[0]), "MY ${data.periodLabel.uppercase()} IN MUSIC", "%,d".format(data.minutes), "minutes of music",
            if (before > 0 && diff != 0L) "${kotlin.math.abs(diff)} minutes ${if (diff > 0) "more" else "less"} than the $unit before" else "${data.plays} plays · ${data.streakDays}-day streak",
            null, false, emptyList()),
        song?.let { (e, n) -> C(c(SlideColours[1]), "THE SONG I COULDN'T STOP PLAYING", e.title, e.singer.substringBefore(","), "Played $n times", e.image, false, emptyList()) },
        data.topArtist?.let { (a, img) -> C(c(SlideColours[2]), "MY TOP ARTIST", a, "${data.topArtistPlays} plays", "", img, true, emptyList()) },
        C(c(SlideColours[3]), "MY TOP SONGS", "", "", "", null, false, data.topSongs.mapIndexed { i, (e, n) -> "${i + 1}  ${e.title}" to "$n×" }),
        C(c(SlideColours[4]), "NEW TO ME", "${data.newArtists}", "new artists", "and ${data.newSongs} new songs", data.topNewArtist?.second, true, emptyList()),
        WrappedStats.listener(data.perHour).let { (t, l) ->
            C(c(SlideColours[5]), "WHEN I LISTEN", t, l, WrappedStats.peakHour(data.perHour)?.let { "Peak: ${WrappedStats.hourLabel(it)}" } ?: "", null, false, emptyList())
        },
        insights.languages.takeIf { it.isNotEmpty() }?.let { l ->
            C(c(SlideColours[6]), "MY LANGUAGES", l.first().first, "", "", null, false, l.take(5).map { it.first to "${Math.round(it.second * 100)}%" })
        },
        insights.mood.firstOrNull()?.let { (r, _) ->
            C(c(SlideColours[7]), "MY RASA", r.title, "The rasa of ${r.meaning}", r.line, null, false, insights.mood.take(4).map { "${it.first.title} · ${it.first.meaning}" to "${Math.round(it.second * 100)}%" })
        },
        C(c(SlideColours[8]), "MY ${data.periodLabel.uppercase()}, WRAPPED", "%,d minutes".format(data.minutes),
            listOfNotNull(data.topArtist?.first, song?.first?.title).joinToString(" · "), insights.mood.firstOrNull()?.first?.title ?: "",
            song?.first?.image, false, data.topArtists.take(3).mapIndexed { i, (a, n) -> "${i + 1}  $a" to "$n plays" }),
    )
}
