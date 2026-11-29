package com.music.aalap.ui.share

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.music.aalap.R
import java.io.File

/**
 * Wrapped as a short video for stories (9:16, 720×1280): each slide as a card, held for about
 * 2.5 s, with a short fade into the next. Encoded with the phone's own H.264 encoder (no extra
 * library). No sound: the song belongs to its label, so share apps add their own music.
 * Runs off the main thread, only when you ask for the video (a few seconds).
 */
object WrappedVideo {
    /** One slide: colour, small heading, a big line, two smaller ones, an optional cover, and rows. */
    data class Card(
        val bg: Int,
        val kicker: String,
        val big: String,
        val line: String,
        val sub: String,
        val image: String?,
        val round: Boolean,
        val rows: List<Pair<String, String>>,
    )

    private const val W = 720
    private const val H = 1280
    private const val HOLD_FRAMES = 5      // at 2 frames a second: 2.5 s per slide
    private const val HOLD_STEP_US = 500_000L
    private const val FADE_FRAMES = 5      // at 10 frames a second: 0.5 s fade
    private const val FADE_STEP_US = 100_000L

    fun make(context: Context, cards: List<Card>): File {
        val frames = cards.map { Yuv.of(render(context, it)) }
        val out = File(File(context.cacheDir, "share").apply { mkdirs() }, "aalap-wrapped.mp4")
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val info = MediaCodec.BufferInfo()
        fun drain(untilEnd: Boolean) {
            var idle = 0
            while (true) {
                val i = enc.dequeueOutputBuffer(info, 10_000)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!untilEnd || ++idle > 300) return }
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = mux.addTrack(enc.outputFormat); mux.start() }
                    i >= 0 -> {
                        val buf = enc.getOutputBuffer(i)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0 && buf != null) mux.writeSampleData(track, buf, info)
                        enc.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }
        try {
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            var pts = 0L
            fun put(frame: Yuv, end: Boolean = false) {
                var idx: Int
                do { idx = enc.dequeueInputBuffer(10_000); if (idx < 0) drain(false) } while (idx < 0)
                if (end) enc.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else {
                    enc.getInputImage(idx)?.let { frame.into(it) }
                    enc.queueInputBuffer(idx, 0, W * H * 3 / 2, pts, 0)
                }
                drain(false)
            }
            frames.forEachIndexed { n, f ->
                repeat(HOLD_FRAMES) { put(f); pts += HOLD_STEP_US }
                frames.getOrNull(n + 1)?.let { next ->
                    for (k in 1..FADE_FRAMES) { put(Yuv.mix(f, next, k / (FADE_FRAMES + 1f))); pts += FADE_STEP_US }
                }
            }
            put(frames.last()); pts += HOLD_STEP_US
            put(frames.last(), end = true)
            drain(true)
        } finally {
            runCatching { enc.stop() }; enc.release()
            runCatching { if (track >= 0) mux.stop() }; runCatching { mux.release() }
        }
        return out
    }

    fun share(context: Context, file: File, message: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, message)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ── drawing ─────────────────────────────────────────────────────────────

    private fun font(c: Context, bold: Boolean): Typeface =
        runCatching { ResourcesCompat.getFont(c, if (bold) R.font.poppins_bold else R.font.poppins_regular) }.getOrNull() ?: Typeface.DEFAULT

    private fun paint(c: Context, size: Float, color: Int, bold: Boolean) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = font(c, bold) }

    private fun Canvas.block(text: String, p: TextPaint, x: Float, y: Float, width: Int, maxLines: Int = 2, center: Boolean = false): Float {
        if (text.isBlank()) return 0f
        val l = StaticLayout.Builder.obtain(text, 0, text.length, p, width)
            .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        save(); translate(x, y); l.draw(this); restore()
        return l.height.toFloat()
    }

    private fun cover(c: Context, url: String?, size: Int): Bitmap? = if (url.isNullOrBlank()) null else runCatching {
        com.bumptech.glide.Glide.with(c).asBitmap().load(url).centerCrop().submit(size, size).get(6, java.util.concurrent.TimeUnit.SECONDS)
    }.getOrNull()

    /** A card drawn at 1080×1920 and scaled to the video's size. */
    private fun render(c: Context, card: Card): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.scale(W / 1080f, H / 1920f)
        cv.drawColor(card.bg)
        val cream = 0xFFFAEEDA.toInt(); val gold = 0xFFFFC56B.toInt()
        val inner = 1080 - 180
        var y = 170f
        y += cv.block(card.kicker, paint(c, 40f, gold, true).apply { letterSpacing = 0.12f }, 90f, y, inner, 2, center = true) + 70f
        val img = cover(c, card.image, 620)
        if (img != null) {
            val left = (1080 - 620) / 2f
            val box = RectF(left, y, left + 620, y + 620)
            cv.save()
            cv.clipPath(Path().apply { if (card.round) addOval(box, Path.Direction.CW) else addRoundRect(box, 44f, 44f, Path.Direction.CW) })
            cv.drawBitmap(img, null, box, Paint(Paint.FILTER_BITMAP_FLAG))
            cv.restore()
            y += 680f
        } else if (card.rows.isEmpty()) y = 640f
        val bigSize = if (card.big.length <= 9) 150f else 92f
        y += cv.block(card.big, paint(c, bigSize, cream, true), 90f, y, inner, 2, center = true) + 20f
        y += cv.block(card.line, paint(c, 50f, cream, false), 90f, y, inner, 2, center = true) + 16f
        y += cv.block(card.sub, paint(c, 44f, gold, true), 90f, y, inner, 2, center = true) + 40f
        val rowText = paint(c, 48f, cream, false); val rowValue = paint(c, 48f, gold, true)
        card.rows.forEach { (label, value) ->
            cv.block(label, rowText, 110f, y, inner - 240, 1)
            val w = rowValue.measureText(value)
            cv.drawText(value, 1080 - 110 - w, y + 50f, rowValue)
            y += 96f
        }
        // Aalap's icon and name at the bottom, as on the picture cards.
        val icon = androidx.core.content.ContextCompat.getDrawable(c, R.mipmap.ic_launcher)
        val cx = 1080 / 2f - 110; val cy = 1920 - 130f; val r = 48f
        if (icon != null) {
            cv.save()
            val box = RectF(cx - r, cy - r, cx + r, cy + r)
            cv.clipPath(Path().apply { addRoundRect(box, r * 0.46f, r * 0.46f, Path.Direction.CW) })
            icon.setBounds(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
            icon.draw(cv)
            cv.restore()
        }
        cv.drawText("Aalap", cx + 70, cy + 18, paint(c, 50f, cream, true))
        return bmp
    }

    // ── colour conversion ──────────────────────────────────────────────────

    /** A frame as Y, U and V (BT.601), ready to copy into the encoder's input. */
    private class Yuv(val y: ByteArray, val u: ByteArray, val v: ByteArray) {
        fun into(img: Image) {
            val p = img.planes
            write(p[0], y, W, H); write(p[1], u, W / 2, H / 2); write(p[2], v, W / 2, H / 2)
        }

        private fun write(plane: Image.Plane, src: ByteArray, w: Int, h: Int) {
            val b = plane.buffer; val rs = plane.rowStride; val ps = plane.pixelStride
            for (r in 0 until h) {
                if (ps == 1) { b.position(r * rs); b.put(src, r * w, w) }
                else { var pos = r * rs; val base = r * w; for (col in 0 until w) { b.put(pos, src[base + col]); pos += ps } }
            }
        }

        companion object {
            fun of(bmp: Bitmap): Yuv {
                val px = IntArray(W * H).also { bmp.getPixels(it, 0, W, 0, 0, W, H) }
                val y = ByteArray(W * H); val u = ByteArray(W * H / 4); val v = ByteArray(W * H / 4)
                for (i in px.indices) {
                    val c = px[i]; val r = (c shr 16) and 255; val g = (c shr 8) and 255; val bl = c and 255
                    y[i] = (((66 * r + 129 * g + 25 * bl + 128) shr 8) + 16).toByte()
                }
                for (row in 0 until H / 2) for (col in 0 until W / 2) {
                    val c = px[(row * 2) * W + col * 2]; val r = (c shr 16) and 255; val g = (c shr 8) and 255; val bl = c and 255
                    val k = row * (W / 2) + col
                    u[k] = (((-38 * r - 74 * g + 112 * bl + 128) shr 8) + 128).toByte()
                    v[k] = (((112 * r - 94 * g - 18 * bl + 128) shr 8) + 128).toByte()
                }
                return Yuv(y, u, v)
            }

            /** [a] fading into [b] ([t] 0..1). */
            fun mix(a: Yuv, b: Yuv, t: Float): Yuv {
                fun m(x: ByteArray, z: ByteArray) = ByteArray(x.size) { i -> ((x[i].toInt() and 255) * (1 - t) + (z[i].toInt() and 255) * t).toInt().toByte() }
                return Yuv(m(a.y, b.y), m(a.u, b.u), m(a.v, b.v))
            }
        }
    }
}
