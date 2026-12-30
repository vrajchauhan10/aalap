package com.music.aalap.ui.share

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.ui.theme.Saffron
import com.music.aalap.ui.theme.TextMuted
import kotlinx.coroutines.launch
import java.io.File

/** The layer windows (player, queue, pages over the player) that can show the sheet, top last. */
private val layers = androidx.compose.runtime.mutableStateListOf<Any>()

/**
 * Shows the story share sheet whenever [StoryShare.open] is called: placed at the app's root and
 * in each layer window ([layer]). Only the top one shows it, so it opens over whatever is on
 * screen; a sheet from the root window would sit under the player's window, unseen.
 */
@Composable
fun StoryShareHost(layer: Boolean = false) {
    val me = remember { Any() }
    if (layer) DisposableEffect(me) { layers.add(me); onDispose { layers.remove(me) } }
    val song by StoryShare.request.collectAsState()
    val top = if (layer) layers.lastOrNull() === me else layers.isEmpty()
    if (top) song?.let { StoryShareSheet(it) { StoryShare.request.value = null } }
}

/**
 * "Share to your story": a preview of exactly what's sent (the song's moving cover with its
 * title, or the picture card), Video / Photo when the song has a moving cover, and one tap to
 * Instagram, Snapchat, WhatsApp, the gallery or any other app. Only the picture or video goes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StoryShareSheet(song: SongsModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var cards by remember(song) { mutableStateOf<StoryShare.Cards?>(null) }
    var canvas by remember(song) { mutableStateOf<File?>(null) }
    var lookingForVideo by remember(song) { mutableStateOf(true) }
    // The poster first, as Spotify does; Video is one tap away when the song has a moving cover.
    var useVideo by remember(song) { mutableStateOf(false) }
    var video by remember(song) { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }
    var style by remember(song) { mutableStateOf(ShareCards.PosterStyle.COVER) }
    var poster by remember(song) { mutableStateOf<Pair<android.graphics.Bitmap, File>?>(null) }

    LaunchedEffect(song) { cards = runCatching { StoryShare.cards(app, song) }.getOrNull() }
    // The poster again whenever the background changes (a fraction of a second).
    LaunchedEffect(cards, style) { cards?.let { c -> poster = runCatching { StoryShare.poster(app, song, c.art, style) }.getOrNull() } }
    LaunchedEffect(song) { canvas = StoryShare.canvas(app, song); lookingForVideo = false }

    val showVideo = useVideo && canvas != null
    val installed = remember {
        StoryShare.apps.mapNotNull { a ->
            runCatching { context.packageManager.getApplicationIcon(a.pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()?.let { a to it }
        }
    }

    /** Makes the file (the video takes a few seconds the first time), then hands it on. */
    fun go(action: suspend (File, Boolean) -> Unit) {
        if (busy) return
        val c = cards ?: return
        val p = poster
        if (!showVideo && p == null) return
        busy = true
        scope.launch {
            runCatching {
                if (showVideo) {
                    val v = video ?: StoryShare.video(app, canvas!!, c.overlay).also { video = it }
                    action(v, true)
                } else action(p!!.second, false)
            }.onFailure {
                // Closing the sheet mid-way stops the work: that's not a failure to report.
                if (it is kotlinx.coroutines.CancellationException) throw it
                // The video couldn't be made on this phone: the picture still works.
                Toast.makeText(app, if (showVideo) "Couldn't make the video. Try Photo." else "Couldn't share that. Try again.", Toast.LENGTH_SHORT).show()
            }
            busy = false
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Color(0xFF16101F)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp).navigationBarsPadding().padding(bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Share to your story", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                "${song.title} · ${song.singer}", color = TextMuted, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
            )
            // The preview, in the story's own 9:16 shape.
            Box(
                Modifier.height(340.dp).aspectRatio(9f / 16f).clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF241A35)).border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val c = cards
                val p = poster
                when {
                    c != null && showVideo -> {
                        LoopPreview(canvas!!, Modifier.fillMaxSize())
                        Image(c.overlay.asImageBitmap(), null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                    }
                    p != null -> Image(p.first.asImageBitmap(), null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                    else -> CircularProgressIndicator(color = Saffron, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                }
                if (busy) Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Saffron, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                        Text(if (showVideo) "Making your video…" else "Getting it ready…", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // The poster's background, as Spotify lets you pick: the cover's colour, the cover
            // blurred, or night.
            if (!showVideo) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val tint = cards?.art?.let { Color(ShareCards.coverColor(it)) } ?: Color(0xFF3A1A08)
                listOf(
                    ShareCards.PosterStyle.COVER to Modifier.background(tint),
                    ShareCards.PosterStyle.BLUR to Modifier.background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(tint, Color(0xFF8C6A9E), tint))),
                    ShareCards.PosterStyle.NIGHT to Modifier.background(Color(0xFF241A35)),
                ).forEach { (st, fill) ->
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).then(fill)
                            .border(if (style == st) 2.dp else 1.dp, if (style == st) Color.White else Color(0x33FFFFFF), CircleShape)
                            .clickable(enabled = !busy) { style = st },
                    )
                }
            } else Spacer(Modifier.height(28.dp))
            Spacer(Modifier.height(10.dp))
            // Video or Photo, when the song has a moving cover.
            when {
                lookingForVideo -> Text("Looking for the song's moving cover…", color = TextMuted, fontSize = 12.sp, modifier = Modifier.height(34.dp).padding(top = 8.dp))
                canvas != null -> Row(
                    Modifier.clip(CircleShape).background(Color(0x1AFFFFFF)).padding(3.dp),
                ) {
                    listOf(false to "Photo", true to "Video").forEach { (v, label) ->
                        val on = useVideo == v
                        Text(
                            label, color = if (on) Color(0xFF1A0E05) else Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(CircleShape).background(if (on) Saffron else Color.Transparent)
                                .clickable(enabled = !busy) { useVideo = v }.padding(horizontal = 22.dp, vertical = 7.dp),
                        )
                    }
                }
                else -> Spacer(Modifier.height(34.dp))
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                installed.forEach { (a, icon) ->
                    Target(a.label, icon = icon) { go { f, v -> StoryShare.send(app, f, v, a.pkg); onDismiss() } }
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    Target("Save", vector = painterResource(com.music.aalap.R.drawable.ic_download)) {
                        go { f, v ->
                            val ok = StoryShare.save(app, f, v)
                            Toast.makeText(app, if (ok) "Saved to your gallery" else "Couldn't save it", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                Target("More", vector = painterResource(com.music.aalap.R.drawable.ic_share)) { go { f, v -> StoryShare.send(app, f, v, null); onDismiss() } }
            }
        }
    }
}

@Composable
private fun Target(label: String, icon: ImageBitmap? = null, vector: Painter? = null, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(66.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
    ) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0x1AFFFFFF)), contentAlignment = Alignment.Center) {
            if (icon != null) Image(icon, label, modifier = Modifier.size(52.dp).clip(CircleShape))
            else if (vector != null) Icon(vector, label, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Text(label, color = Color.White, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
    }
}

/** The moving cover, muted and looping, only while the sheet is open. */
@Composable
private fun LoopPreview(file: File, modifier: Modifier) {
    val context = LocalContext.current
    val exo = remember(file) {
        androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
            setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(file)))
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
            volume = 0f
            playWhenReady = true
            prepare()
        }
    }
    DisposableEffect(exo) { onDispose { exo.release() } }
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier,
        factory = { ctx ->
            androidx.media3.ui.PlayerView(ctx).apply {
                player = exo
                useController = false
                setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_NEVER)
                resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
    )
}
