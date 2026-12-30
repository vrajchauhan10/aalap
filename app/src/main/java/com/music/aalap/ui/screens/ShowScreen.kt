package com.music.aalap.ui.screens

import com.music.aalap.ui.theme.statusBarsSteady
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.ui.components.SongOptionsSheet
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.aalap.R
import com.music.aalap.data.api.Response
import com.music.aalap.di.SongPlayer
import com.music.aalap.ui.components.Loader
import com.music.aalap.ui.theme.AppBackground
import com.music.aalap.ui.viewmodel.ShowViewModel

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
fun ShowScreen(navController: NavController, showId: String, showName: String = "") {
    val vm: ShowViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(showId) { vm.loadShow(showId, showName) }
    // Where you stopped in each episode, read once when the page opens.
    val progress = remember(showId) { com.music.aalap.data.local.Podcasts.all(context).associateBy { it.episode.url } }

    val episodesState by vm.episodes.collectAsState()
    val show by vm.show.collectAsState()
    val episodes = (episodesState as? Response.Success)?.data.orEmpty()

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    LazyColumn(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = com.music.aalap.ui.components.BottomClearance),
        modifier = Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
            .statusBarsSteady(),
    ) {
        item {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                tint = com.music.aalap.ui.theme.TextPrimary,
                contentDescription = "Back",
                modifier = Modifier
                    .padding(16.dp)
                    .size(26.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { navController.navigateUp() },
            )
        }
        item {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) {
                GlideImage(
                    model = show?.coverUri ?: episodes.firstOrNull()?.coverUri,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier.size(180.dp).clip(RoundedCornerShape(8.dp)),
                    contentDescription = null,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = show?.name ?: showName,
                    color = com.music.aalap.ui.theme.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                show?.publisher?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = com.music.aalap.ui.theme.TextMuted, fontSize = 13.sp)
                }
                // Follow: it joins "Your podcasts" and its new episodes show on the Podcasts page.
                var following by remember(showId) { mutableStateOf(com.music.aalap.data.local.Podcasts.isFollowed(context, showId)) }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (following) "Following" else "Follow",
                    color = if (following) com.music.aalap.ui.theme.OnSaffron else com.music.aalap.ui.theme.Saffron,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (following) com.music.aalap.ui.theme.Saffron else androidx.compose.ui.graphics.Color.Transparent)
                        .border(1.dp, com.music.aalap.ui.theme.Saffron, RoundedCornerShape(50))
                        .clickable {
                            val model = com.music.aalap.data.entity.PodcastModel(showId, show?.name ?: showName, show?.publisher.orEmpty(),
                                show?.coverUri ?: episodes.firstOrNull()?.coverUri.orEmpty())
                            following = !following
                            com.music.aalap.data.local.Podcasts.setFollowed(context, model, following)
                        }
                        .padding(horizontal = 22.dp, vertical = 8.dp),
                )
            }
        }

        if (episodesState is Response.Loading) {
            item { Loader() }
        }

        items(episodes.size) { i ->
            val ep = episodes[i]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = { menuSong = ep },
                        onClick = {
                            com.music.aalap.data.local.Podcasts.rememberShow(ep.url, showId)
                            vm.updateQueue(listOf(ep))
                            SongPlayer.playSong(ep.url, context)
                            vm.updateSongState(ep.coverUri, ep.title, ep.singer, true, ep.id, 0, ep.album)
                        },
                    )
                    .padding(16.dp, 10.dp),
            ) {
                GlideImage(
                    model = ep.coverUri,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
                    contentDescription = null,
                )
                Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(
                        ep.title,
                        color = if (ep.id == vm.currentSongId.value) com.music.aalap.ui.theme.Saffron else com.music.aalap.ui.theme.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(ep.singer, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, maxLines = 1)
                    // Started before: how far you got (it continues from there).
                    progress[ep.url]?.let { pr ->
                        if (pr.finished) Text("Played", color = com.music.aalap.ui.theme.TextMuted, fontSize = 11.sp)
                        else if (pr.positionMs > 30_000L) Column(Modifier.padding(top = 4.dp)) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { pr.fraction },
                                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                                color = com.music.aalap.ui.theme.Saffron, trackColor = com.music.aalap.ui.theme.SurfaceHigh,
                            )
                            if (pr.durationMs > 0) Text("${(pr.durationMs - pr.positionMs) / 60_000} min left", color = com.music.aalap.ui.theme.TextMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(com.music.aalap.ui.components.BottomClearance)) }
    }
}
