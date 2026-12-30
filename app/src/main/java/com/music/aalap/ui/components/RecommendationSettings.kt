package com.music.aalap.ui.components

import com.music.aalap.ui.theme.glass
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.aalap.data.preferences.RecoPrefs
import com.music.aalap.data.recommendation.engine.Feedback as F
import com.music.aalap.ui.theme.AppPalette

/**
 * Settings → Recommendations: the discovery dial, the language mix and your feedback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecommendationSettings() {
    val context = LocalContext.current
    var dial by remember { mutableStateOf(RecoPrefs.discovery(context)) }
    var levels by remember { mutableStateOf(RecoPrefs.languageLevels(context)) }

    // Your pace lately: what the mixes lean towards (worked out off the main thread).
    val pace by androidx.compose.runtime.produceState<com.music.aalap.data.recommendation.engine.Pace.Target?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.music.aalap.data.recommendation.engine.RecentPace.measured(context) }
    }

    Column(Modifier.padding(vertical = 8.dp)) {
        // Your pace lately: shown always; mixes follow it only while the switch is on.
        var followPace by remember { mutableStateOf(RecoPrefs.followPace(context)) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().toggleable(value = followPace, role = androidx.compose.ui.semantics.Role.Switch) {
                followPace = it; RecoPrefs.setFollowPace(context, it)
            },
        ) {
            Column(Modifier.weight(1f)) {
                Text("Follow my pace", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    (pace?.let { p ->
                        "Lately: " + p.label + (p.bpm?.let { " \u00B7 about ${it.toInt()} bpm" } ?: "") + " (your last ${p.songs} songs). "
                    } ?: "Aalap learns your pace (tempo and energy) as you play. ") +
                        if (followPace) "Your Mix and language mixes (\u201Cplay Hindi songs\u201D) lean this way, in any language."
                        else "Off: mixes don't look at your pace.",
                    color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, end = 12.dp),
                )
            }
            androidx.compose.material3.Switch(
                checked = followPace, onCheckedChange = null,
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedThumbColor = com.music.aalap.ui.theme.OnSaffron, checkedTrackColor = AppPalette,
                    uncheckedThumbColor = com.music.aalap.ui.theme.TextMuted, uncheckedTrackColor = com.music.aalap.ui.theme.SurfaceHigh,
                ),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text("Discovery", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RecoPrefs.Discovery.entries.forEach { d ->
                Chip(d.label, d == dial) { dial = d; RecoPrefs.setDiscovery(context, d) }
            }
        }
        Text(dial.blurb, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 6.dp))

        Spacer(Modifier.height(18.dp))
        // Your languages (Off / Low / Medium / High each) have their own page; a summary here.
        // Mix on: each with its level. Mix off: your main language first, one language per queue.
        val mixOn = RecoPrefs.mixing(RecoPrefs.mixLanguages(context), levels.mapValues { it.value.toDouble() })
        val main = RecoPrefs.mainLanguage(levels.mapValues { it.value.toDouble() })
        val on = RecoPrefs.LANGUAGES.filter { (levels[it.first] ?: 0) > 0 }
        val summary = if (mixOn) on.map { (code, label) -> "$label ${RecoPrefs.LEVELS[levels[code] ?: 0]}" } + "mixed"
            else on.sortedByDescending { it.first == main }.map { it.second } + (if (on.size > 1) listOf("one language per queue") else emptyList())
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .clickable { com.music.aalap.ui.navigation.LanguagesNav.open.value = true }.padding(vertical = 6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Your languages", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(summary.joinToString(" · ").ifBlank { "Not chosen yet" } + ". Only these play, everywhere.",
                    color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
            }
            Text("›", color = com.music.aalap.ui.theme.TextMuted, fontSize = 22.sp)
        }

        // The music model learns quietly in the background; only test (debug) builds show it.
        if (com.music.aalap.BuildConfig.DEBUG) {
            Spacer(Modifier.height(18.dp))
            MusicModelRow()
        }

        Spacer(Modifier.height(18.dp))
        FeedbackPanel()
    }
}

/**
 * Aalap's music model, learned on this phone from playlists and your listening: how many songs it
 * knows, when it last learned, and a button to learn now (it also learns by itself).
 */
@Composable
private fun MusicModelRow() {
    val context = LocalContext.current
    var stats by remember { mutableStateOf(com.music.aalap.data.recommendation.engine.MusicModel.stats(context)) }
    var asked by remember { mutableStateOf(false) }
    // Re-read while the screen shows a training just asked for (once every 3 s, for a minute at most).
    androidx.compose.runtime.LaunchedEffect(asked) {
        if (!asked) return@LaunchedEffect
        repeat(20) { kotlinx.coroutines.delay(3_000); stats = com.music.aalap.data.recommendation.engine.MusicModel.stats(context) }
        asked = false
    }
    val whenText = if (stats.trainedAt == 0L) "not trained yet" else {
        val days = (System.currentTimeMillis() - stats.trainedAt) / 86_400_000L
        "trained " + when (days) { 0L -> "today"; 1L -> "yesterday"; else -> "$days days ago" }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text("Music model", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                (if (stats.songs > 0) "Knows %,d songs, ".format(stats.songs) else "") + whenText +
                    ". Learned on this phone from playlists and your listening (time of day, headphones, skips), and the key of each song.",
                color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            if (asked) "Learning…" else "Train now",
            color = com.music.aalap.ui.theme.Saffron, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(com.music.aalap.ui.theme.Saffron.copy(alpha = 0.14f))
                .clickable(enabled = !asked) {
                    asked = true
                    com.music.aalap.data.recommendation.engine.Trainer.maybeRun(context, force = true)
                    com.music.aalap.data.recommendation.engine.MusicModel.maybeTrain(context, force = true)
                }.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/**
 * What your "more / less like this" adds up to: for each side, the artists, the kinds of
 * song and their pace (not a list of songs), each with ✕ to forget just that, and Clear all.
 * Then who you've blocked.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedbackPanel() {
    val context = LocalContext.current
    var version by remember { mutableStateOf(0) }
    val data by androidx.compose.runtime.produceState<Triple<F.Summary, F.Summary, Pair<List<String>, Int>>?>(null, version) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            Triple(F.summary(context, F.Kind.MORE), F.summary(context, F.Kind.LESS), F.blocked(context))
        }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun clear(kind: F.Kind, artist: String? = null, feel: com.music.aalap.data.recommendation.engine.Feel? = null) {
        scope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { F.clear(context, kind, artist, feel) }
            version++
        }
    }
    Text("Your feedback", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    Text("From \u201CMore like this\u201D and \u201CLess like this\u201D on songs. Tap \u2715 to forget one part.",
        color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
    val d = data ?: return
    for ((title, kind, sum) in listOf(Triple("More like this", F.Kind.MORE, d.first), Triple("Less like this", F.Kind.LESS, d.second))) {
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (sum.songs > 0) Text("Clear all", color = com.music.aalap.ui.theme.Saffron, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { clear(kind) }.padding(horizontal = 10.dp, vertical = 4.dp))
        }
        if (sum.songs == 0) {
            Text("Nothing yet", color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
            continue
        }
        Text("${sum.songs} song" + (if (sum.songs == 1) "" else "s") + (sum.pace?.let { " \u00B7 $it" } ?: ""),
            color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            sum.artists.take(12).forEach { (key, name, n) -> ClearChip(if (n > 1) "$name \u00D7$n" else name) { clear(kind, artist = key) } }
            sum.feels.forEach { (feel, n) -> ClearChip(feel.label + if (n > 1) " \u00D7$n" else "", accent = true) { clear(kind, feel = feel) } }
        }
    }
    val (artists, songs) = d.third
    if (artists.isNotEmpty() || songs > 0) {
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Never play", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("Clear all", color = com.music.aalap.ui.theme.Saffron, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { clear(F.Kind.BLOCK_ARTIST); clear(F.Kind.BLOCK_SONG) }.padding(horizontal = 10.dp, vertical = 4.dp))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            artists.forEach { a -> ClearChip(a.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }) { clear(F.Kind.BLOCK_ARTIST, artist = a) } }
            if (songs > 0) ClearChip("$songs song" + if (songs == 1) "" else "s") { clear(F.Kind.BLOCK_SONG) }
        }
    }
}

/** A chip with ✕: tapping it forgets that part. */
@Composable
private fun ClearChip(label: String, accent: Boolean = false, onClear: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.glass(RoundedCornerShape(50))
            .background(if (accent) com.music.aalap.ui.theme.Saffron.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
            .clickable { onClear() }.padding(start = 12.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
    ) {
        Text(label, color = if (accent) com.music.aalap.ui.theme.Saffron else com.music.aalap.ui.theme.TextPrimary, fontSize = 13.sp)
        Text("  \u2715", color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, strong: Boolean = selected, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) com.music.aalap.ui.theme.OnSaffron else com.music.aalap.ui.theme.TextPrimary,
        fontSize = 13.sp,
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) (if (strong) AppPalette else AppPalette.copy(alpha = 0.6f)) else com.music.aalap.ui.theme.SurfaceHigh)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
