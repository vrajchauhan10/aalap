package com.music.aalap.ui.share

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.music.aalap.data.entity.SongsModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sharing a song to a story (Instagram, Snapchat, WhatsApp status…), as Spotify does: only a
 * picture of the song, or a short video when the song has a moving cover (Spotify Canvas).
 * No link or text is sent. The sheet that offers it is [StoryShareHost]; this does the work,
 * and only when you share (nothing runs in the background or per song).
 */
object StoryShare {
    /** The song whose share sheet is open, or null. Any screen can open it with [open]. */
    val request = MutableStateFlow<SongsModel?>(null)

    fun open(song: SongsModel?) { if (song != null && song.title.isNotBlank()) request.value = song }

    data class App(val pkg: String, val label: String)

    /** The story apps that get their own button, when they're installed. */
    val apps = listOf(
        App("com.instagram.android", "Instagram"),
        App("com.snapchat.android", "Snapchat"),
        App("com.whatsapp", "WhatsApp"),
    )

    private fun dir(ctx: Context) = File(ctx.cacheDir, "share").apply { mkdirs() }

    /** The cover and the overlay for the video, made once per sheet. */
    class Cards(val art: Bitmap?, val overlay: Bitmap)

    suspend fun cards(ctx: Context, song: SongsModel): Cards = withContext(Dispatchers.IO) {
        val art = runCatching {
            com.bumptech.glide.Glide.with(ctx).asBitmap().load(song.coverUri).submit(900, 900).get()
        }.getOrNull()
        Cards(art, ShareCards.videoOverlay(ctx, art, song.title, song.singer))
    }

    /** The poster in one background [style], saved for sharing. */
    suspend fun poster(ctx: Context, song: SongsModel, art: Bitmap?, style: ShareCards.PosterStyle): Pair<Bitmap, File> = withContext(Dispatchers.IO) {
        val card = ShareCards.songCard(ctx, art, song.title, song.singer, style)
        val file = File(dir(ctx), "aalap-story-${style.name.lowercase()}.png")
        file.outputStream().use { card.compress(Bitmap.CompressFormat.PNG, 100, it) }
        card to file
    }

    /**
     * The song's moving cover, downloaded (they're small: about 1–3 MB), or null when it has none.
     * Only Spotify's Canvas loops: the full music videos are long and belong to the label.
     */
    suspend fun canvas(ctx: Context, song: SongsModel): File? = withContext(Dispatchers.IO) {
        if (song.spotifyTrackId.isBlank()) return@withContext null
        val url = runCatching {
            if (!com.music.aalap.data.api.SpotifyTokenProvider.ensureToken(ctx)) null
            else com.metrolist.spotify.Spotify.canvasUrl(song.spotifyTrackId)
        }.getOrNull() ?: return@withContext null
        val out = File(dir(ctx), "aalap-canvas.mp4")
        runCatching {
            val c = java.net.URL(url).openConnection().apply { connectTimeout = 10_000; readTimeout = 15_000 }
            c.getInputStream().use { input -> out.outputStream().use { input.copyTo(it) } }
            out.takeIf { it.length() > 10_000 }
        }.getOrNull()
    }

    /**
     * The story video: the moving cover filling a 9:16 frame with [overlay] on top, played
     * round until it's at least 9 s (Canvas loops are 3–8 s), no sound. Made with Media3's
     * Transformer on the phone's video hardware: a few seconds.
     */
    suspend fun video(ctx: Context, canvas: File, overlay: Bitmap): File {
        val lengthMs = withContext(Dispatchers.IO) {
            runCatching {
                android.media.MediaMetadataRetriever().run {
                    setDataSource(canvas.path)
                    (extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L).also { release() }
                }
            }.getOrDefault(0L)
        }
        val rounds = if (lengthMs <= 0) 1 else ((9_000 + lengthMs - 1) / lengthMs).toInt().coerceIn(1, 4)
        val out = File(dir(ctx), "aalap-story.mp4").apply { delete() }
        val item = androidx.media3.transformer.EditedMediaItem.Builder(androidx.media3.common.MediaItem.fromUri(Uri.fromFile(canvas)))
            .setRemoveAudio(true)
            .setEffects(
                androidx.media3.transformer.Effects(
                    emptyList(),
                    listOf(
                        androidx.media3.effect.Presentation.createForWidthAndHeight(
                            720, 1280, androidx.media3.effect.Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP,
                        ),
                        androidx.media3.effect.OverlayEffect(
                            com.google.common.collect.ImmutableList.of<androidx.media3.effect.TextureOverlay>(
                                androidx.media3.effect.BitmapOverlay.createStaticBitmapOverlay(overlay),
                            ),
                        ),
                    ),
                ),
            )
            .build()
        val composition = androidx.media3.transformer.Composition.Builder(
            androidx.media3.transformer.EditedMediaItemSequence(List(rounds) { item }),
        ).build()
        // Transformer reports back on the thread that started it, so start it on the main one.
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val t = androidx.media3.transformer.Transformer.Builder(ctx)
                    .setVideoMimeType(androidx.media3.common.MimeTypes.VIDEO_H264)
                    .addListener(object : androidx.media3.transformer.Transformer.Listener {
                        override fun onCompleted(composition: androidx.media3.transformer.Composition, result: androidx.media3.transformer.ExportResult) {
                            if (cont.isActive) cont.resume(out)
                        }
                        override fun onError(
                            composition: androidx.media3.transformer.Composition,
                            result: androidx.media3.transformer.ExportResult,
                            e: androidx.media3.transformer.ExportException,
                        ) { if (cont.isActive) cont.resumeWithException(e) }
                    })
                    .build()
                t.start(composition, out.path)
                cont.invokeOnCancellation { t.cancel() }
            }
        }
    }

    /**
     * Aalap's Snap Kit app ("Aalap" in Snap's developer portal). Staging works for the Snapchat
     * accounts listed there as testers; after Snap approves the app, switch to the Production
     * id (e21b490b-68f6-492d-88cd-c7bc49f02eec) and it works for everyone. Both are public ids.
     */
    private const val SNAP_CLIENT_ID = "aec57c73-d4ba-4d6e-88cf-ebb3b429f4c2"

    /**
     * Off until Snap approves Aalap's Snap Kit app: before that Snapchat refuses Creative Kit shares
     * ("Something went wrong") for everyone but the listed testers. Off, the Snapchat button uses
     * Snapchat's ordinary share, which works for everyone. After approval: the Production id above, true.
     */
    // Off until Snap approves Aalap: before that, Creative Kit works only for the listed tester
    // account and shows "Something went wrong" to everyone else. Off, Snapchat gets the ordinary share.
    private const val SNAP_KIT_LIVE = false
    private const val SNAPCHAT = "com.snapchat.android"

    /**
     * Opens Snapchat's snap editor with the picture or video filling the snap, ready to send to a
     * friend or a story as a real snap (Snap's Creative Kit "share to preview", done with a plain
     * intent as Snap's own sample does, no Snap library). A plain share would arrive as a file.
     */
    private fun sendToSnapchat(ctx: Context, uri: Uri, video: Boolean) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            setPackage(SNAPCHAT)
            putExtra("CLIENT_ID", SNAP_CLIENT_ID)
            putExtra("CLIENT_APP_NAME", "Aalap")
            setDataAndType(Uri.parse("snapchat://creativekit/preview"), if (video) "video/*" else "image/*")
            putExtra(Intent.EXTRA_STREAM, uri)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION
            putExtra(
                "RESULT_INTENT",
                android.app.PendingIntent.getActivity(
                    ctx, 1001, Intent(),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) android.app.PendingIntent.FLAG_IMMUTABLE else android.app.PendingIntent.FLAG_ONE_SHOT,
                ),
            )
        }
        ctx.grantUriPermission(SNAPCHAT, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(intent)
    }

    /** Hands the file to one app ([pkg]), or to the share sheet when [pkg] is null. No text, no link. */
    fun send(ctx: Context, file: File, video: Boolean, pkg: String?) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        if (pkg == SNAPCHAT && SNAP_KIT_LIVE) {
            // An older Snapchat without Creative Kit gets the plain share below.
            if (runCatching { sendToSnapchat(ctx, uri, video) }.isSuccess) return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (video) "video/mp4" else "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (pkg != null) setPackage(pkg)
        }
        val start = if (pkg != null) intent else Intent.createChooser(intent, "Share")
        ctx.startActivity(start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Keeps a copy in the phone's gallery (Pictures/Aalap or Movies/Aalap). Android 10 and later. */
    suspend fun save(ctx: Context, file: File, video: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "Aalap-${System.currentTimeMillis()}.${if (video) "mp4" else "png"}")
                put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/Aalap" else "Pictures/Aalap")
            }
            val where = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = ctx.contentResolver.insert(where, values) ?: return@runCatching false
            ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            true
        }.getOrDefault(false)
    }
}
