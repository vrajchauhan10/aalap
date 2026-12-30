package com.music.aalap.ui.share

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.music.aalap.R

/**
 * Story-sized (1080×1920) share images drawn with Android's Canvas, so they can be
 * produced off-screen and handed to any app (WhatsApp, Instagram, …).
 */
object ShareCards {
    private const val W = 1080
    private const val H = 1920
    private const val INDIGO = 0xFF100B1C.toInt()
    private const val SAFFRON = 0xFFFF8A3D.toInt()
    private const val GOLD = 0xFFFFC56B.toInt()
    private const val MUTED = 0xFFB8AFC9.toInt()

    private fun font(ctx: Context, bold: Boolean): Typeface =
        runCatching { ResourcesCompat.getFont(ctx, if (bold) R.font.poppins_bold else R.font.poppins_regular) }
            .getOrNull() ?: Typeface.DEFAULT

    private fun text(ctx: Context, size: Float, color: Int, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; this.color = color; typeface = font(ctx, bold)
    }

    /** Draws wrapped text and returns the height used. */
    private fun Canvas.block(text: String, paint: TextPaint, x: Float, y: Float, width: Int, maxLines: Int = 6): Float {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.08f)
            .setMaxLines(maxLines)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        save(); translate(x, y); layout.draw(this); restore()
        return layout.height.toFloat()
    }

    private fun Canvas.background(top: Int) {
        val p = Paint().apply { shader = LinearGradient(0f, 0f, 0f, H.toFloat(), top, INDIGO, Shader.TileMode.CLAMP) }
        drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
    }

    /** Aalap's own app icon + name at the bottom of every card (the same icon as on the phone). */
    private fun Canvas.footer(ctx: Context) {
        val cx = 150f; val cy = H - 110f; val r = 56f
        val icon = androidx.core.content.ContextCompat.getDrawable(ctx, com.music.aalap.R.mipmap.ic_launcher)
        if (icon != null) {
            save()
            val box = RectF(cx - r, cy - r, cx + r, cy + r)
            clipPath(android.graphics.Path().apply { addRoundRect(box, r * 0.46f, r * 0.46f, android.graphics.Path.Direction.CW) })
            icon.setBounds(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
            icon.draw(this)
            restore()
        }
        drawText("Aalap", cx + 84, cy + 18, text(ctx, 52f, 0xFFFFFFFF.toInt(), true))
    }

    /** A lyric line as a quote card, tinted with the song's artwork colour. */
    fun lyricCard(ctx: Context, line: String, title: String, artist: String, accent: Int): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            background(accent)
            drawText("“", 100f, 560f, text(ctx, 320f, GOLD, true))
            val used = block(line, text(ctx, 86f, 0xFFFFFFFF.toInt(), true), 110f, 640f, W - 220, maxLines = 7)
            drawRect(110f, 700f + used, 230f, 712f + used, Paint().apply { color = SAFFRON })
            block(title, text(ctx, 48f, 0xFFFFFFFF.toInt(), true), 110f, 760f + used, W - 220, maxLines = 2)
            block(artist, text(ctx, 40f, MUTED, false), 110f, 830f + used, W - 220, maxLines = 1)
            footer(ctx)
        }
        return bmp
    }

    /** The poster's background, chosen in the share sheet as on Spotify. */
    enum class PosterStyle { COVER, BLUR, NIGHT }

    /** The cover's dark vibrant colour (the poster's glow), or a warm brown. */
    fun coverColor(artwork: Bitmap?): Int = artwork?.let {
        runCatching { androidx.palette.graphics.Palette.from(it).generate().getDarkVibrantColor(0xFF3A1A08.toInt()) }.getOrNull()
    } ?: 0xFF3A1A08.toInt()

    private fun shade(c: Int, f: Float): Int = android.graphics.Color.rgb(
        (android.graphics.Color.red(c) * f).toInt(), (android.graphics.Color.green(c) * f).toInt(), (android.graphics.Color.blue(c) * f).toInt(),
    )

    /** "crafted by V" (the splash's own signature picture), [w] pixels wide, centred at [cx], bottom at [bottom]. */
    private fun Canvas.signature(ctx: Context, cx: Float, bottom: Float, w: Float, alpha: Int = 235) {
        val sig = android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.splash_signature) ?: return
        val h = w * sig.height / sig.width
        drawBitmap(sig, null, RectF(cx - w / 2, bottom - h, cx + w / 2, bottom), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha })
    }

    private fun Canvas.cover(artwork: Bitmap?, rect: RectF, radius: Float, topOnly: Boolean = false) {
        val path = android.graphics.Path().apply {
            if (topOnly) addRoundRect(rect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), android.graphics.Path.Direction.CW)
            else addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
        }
        if (artwork == null) { drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A2140.toInt() }); return }
        val shader = android.graphics.BitmapShader(artwork, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = maxOf(rect.width() / artwork.width, rect.height() / artwork.height)
        shader.setLocalMatrix(android.graphics.Matrix().apply {
            setScale(scale, scale)
            postTranslate(rect.left + (rect.width() - artwork.width * scale) / 2f, rect.top + (rect.height() - artwork.height * scale) / 2f)
        })
        drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader })
    }

    /**
     * The song poster for stories (1080×1920), laid out as Spotify's: one card in the middle with
     * the cover on top and the song and artist on a panel in the cover's colour, Aalap's mark on
     * the card, and "crafted by V" at the foot. [style] picks the background.
     */
    fun songCard(ctx: Context, artwork: Bitmap?, title: String, artist: String, style: PosterStyle = PosterStyle.COVER): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val accent = coverColor(artwork)
        Canvas(bmp).apply {
            when (style) {
                PosterStyle.COVER -> {
                    val p = Paint().apply { shader = LinearGradient(0f, 0f, 0f, H.toFloat(), shade(accent, 1.25f).let { lift(it) }, shade(accent, 0.55f), Shader.TileMode.CLAMP) }
                    drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
                }
                PosterStyle.BLUR -> {
                    // A cheap, strong blur: the cover shrunk to a few pixels and stretched back.
                    if (artwork != null) {
                        val tiny = Bitmap.createScaledBitmap(artwork, 12, 21, true)
                        drawBitmap(tiny, null, RectF(0f, 0f, W.toFloat(), H.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
                    } else drawColor(accent)
                    drawColor(0x59000000)
                }
                PosterStyle.NIGHT -> background(0xFF241A35.toInt())
            }
            // The card.
            val cw = 820f; val left = (W - cw) / 2f; val panel = 300f
            val top = (H - (cw + panel)) / 2f - 40f
            val card = RectF(left, top, left + cw, top + cw + panel)
            drawRoundRect(RectF(card.left, card.top + 18f, card.right, card.bottom + 18f), 48f, 48f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 })
            drawRoundRect(card, 48f, 48f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (style == PosterStyle.NIGHT) 0xFF16101F.toInt() else shade(accent, 0.62f) })
            cover(artwork, RectF(left, top, left + cw, top + cw), 48f, topOnly = true)
            val tx = left + 56f; val tw = (cw - 112f).toInt()
            var y = top + cw + 42f
            y += block(title, text(ctx, 62f, 0xFFFFFFFF.toInt(), true), tx, y, tw, maxLines = 2)
            block(artist, text(ctx, 40f, 0xFFE6DDF2.toInt(), false), tx, y + 4f, tw - 150, maxLines = 1)
            // Aalap's icon, bottom-right of the card (Spotify puts its mark on the card too).
            androidx.core.content.ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher)?.let { icon ->
                val r = 40f; val cx = card.right - 56f - r; val cy = card.bottom - 46f - r
                save()
                val box = RectF(cx - r, cy - r, cx + r, cy + r)
                clipPath(android.graphics.Path().apply { addRoundRect(box, r * 0.46f, r * 0.46f, android.graphics.Path.Direction.CW) })
                icon.setBounds(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
                icon.draw(this)
                restore()
            }
            signature(ctx, W / 2f, H - 90f, 560f, alpha = 255)
        }
        return bmp
    }

    /** Lifts very dark cover colours so the poster still glows. */
    private fun lift(c: Int): Int {
        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c, hsv)
        hsv[2] = hsv[2].coerceAtLeast(0.32f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    /**
     * What's drawn over the song's moving video in a story video (720×1280, see [StoryShare]):
     * see-through in the middle so the video shows, darker at the top and bottom so the words
     * read, with the cover, title, artist and Aalap's name. No link, as a Spotify story share.
     */
    fun videoOverlay(ctx: Context, artwork: Bitmap?, title: String, artist: String): Bitmap {
        val w = 720; val h = 1280
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawRect(0f, 0f, w.toFloat(), 260f, Paint().apply {
                shader = LinearGradient(0f, 0f, 0f, 260f, 0x99000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
            })
            drawRect(0f, 620f, w.toFloat(), h.toFloat(), Paint().apply {
                shader = LinearGradient(0f, 620f, 0f, h.toFloat(), 0x00000000, 0xE6000000.toInt(), Shader.TileMode.CLAMP)
            })
            drawText("NOW LISTENING", 56f, 120f, text(ctx, 26f, GOLD, true))
            val size = 176f; val left = 56f; val top = 900f
            val rect = RectF(left, top, left + size, top + size)
            if (artwork != null) {
                val shader = android.graphics.BitmapShader(artwork, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val scale = maxOf(size / artwork.width, size / artwork.height)
                shader.setLocalMatrix(android.graphics.Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(left + (size - artwork.width * scale) / 2f, top + (size - artwork.height * scale) / 2f)
                })
                drawRoundRect(rect, 22f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
            } else {
                drawRoundRect(rect, 22f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A2140.toInt() })
            }
            val tx = left + size + 28f; val tw = (w - tx - 48f).toInt()
            val used = block(title, text(ctx, 40f, 0xFFFFFFFF.toInt(), true), tx, top + 8f, tw, maxLines = 2)
            block(artist, text(ctx, 28f, MUTED, false), tx, top + 16f + used, tw, maxLines = 2)
            // Aalap's icon and name, as on the picture card.
            val cx = 90f; val cy = h - 92f; val r = 34f
            androidx.core.content.ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher)?.let { icon ->
                save()
                val box = RectF(cx - r, cy - r, cx + r, cy + r)
                clipPath(android.graphics.Path().apply { addRoundRect(box, r * 0.46f, r * 0.46f, android.graphics.Path.Direction.CW) })
                icon.setBounds(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
                icon.draw(this)
                restore()
            }
            drawText("Aalap", cx + 52f, cy + 12f, text(ctx, 34f, 0xFFFFFFFF.toInt(), true))
            signature(ctx, w - 56f - 120f, h - 64f, 240f)
        }
        return bmp
    }

    /** The Wrapped summary card. */
    fun wrappedCard(
        ctx: Context, period: String, minutes: Long, plays: Int, topArtist: String,
        topSongs: List<String>, topArtists: List<String>, personality: String,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            background(0xFF7A3A12.toInt())
            var y = 150f
            y += block("MY $period IN MUSIC".uppercase(), text(ctx, 40f, GOLD, true), 100f, y, W - 200)
            y += block("$minutes", text(ctx, 170f, 0xFFFFFFFF.toInt(), true), 90f, y, W - 200, maxLines = 1)
            y += block("minutes · $plays plays", text(ctx, 50f, MUTED, false), 100f, y, W - 200)
            y += 50f
            y += block("TOP ARTIST", text(ctx, 36f, SAFFRON, true), 100f, y, W - 200)
            y += block(topArtist, text(ctx, 84f, 0xFFFFFFFF.toInt(), true), 100f, y, W - 200, maxLines = 1)
            y += 70f
            val half = (W - 260) / 2
            val songsTop = y
            block("TOP SONGS", text(ctx, 36f, SAFFRON, true), 100f, y, half)
            block("TOP ARTISTS", text(ctx, 36f, SAFFRON, true), 160f + half, y, half)
            y += 70f
            var ys = y; var ya = y
            // One line per item so long titles can't push the list into the footer.
            topSongs.take(5).forEachIndexed { i, s -> ys += block("${i + 1}  $s", text(ctx, 40f, 0xFFFFFFFF.toInt(), false), 100f, ys, half, 1) + 18f }
            topArtists.take(5).forEachIndexed { i, a -> ya += block("${i + 1}  $a", text(ctx, 40f, 0xFFFFFFFF.toInt(), false), 160f + half, ya, half, 1) + 18f }
            y = maxOf(ys, ya, songsTop + 200f) + 50f
            y += block("YOU'RE A", text(ctx, 36f, SAFFRON, true), 100f, y, W - 200)
            block(personality, text(ctx, 70f, GOLD, true), 100f, y, W - 200, maxLines = 1)
            footer(ctx)
        }
        return bmp
    }

    /** Colour of a Blend score's band (cool for opposites, warm and gold for soulmates). */
    fun blendColor(score: Int): Int = when {
        score < 30 -> 0xFF1F5C7A.toInt()
        score < 50 -> 0xFF4B3A8C.toInt()
        score < 70 -> 0xFF9C2F5A.toInt()
        score < 85 -> 0xFFB8461B.toInt()
        else -> 0xFFC98A0E.toInt()
    }

    /** The Blend result: both names, the score, its name, and the artists you share. */
    fun blendCard(ctx: Context, me: String, friend: String, score: Int, band: String, blurb: String, shared: List<String>, songs: List<String>): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            background(blendColor(score))
            // Two overlapping circles, closer the better you match.
            val gap = 260f * (1f - score / 100f)
            val cy = 470f; val r = 190f
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            ring.color = 0x66FF8A3D; drawCircle(W / 2f - 95f - gap / 2, cy, r, ring)
            ring.color = 0x66FFC56B; drawCircle(W / 2f + 95f + gap / 2, cy, r, ring)
            val initials = text(ctx, 120f, 0xFFFFFFFF.toInt(), true).apply { textAlign = Paint.Align.CENTER }
            drawText(me.take(1).uppercase(), W / 2f - 150f - gap / 2, cy + 42f, initials)
            drawText(friend.take(1).uppercase(), W / 2f + 150f + gap / 2, cy + 42f, initials)
            var y = 760f
            y += block("OUR AALAP BLEND", text(ctx, 40f, GOLD, true), 110f, y, W - 220)
            y += block("$me + $friend", text(ctx, 62f, 0xFFFFFFFF.toInt(), true), 110f, y + 10f, W - 220, maxLines = 1) + 10f
            y += block("$score%", text(ctx, 230f, 0xFFFFFFFF.toInt(), true), 100f, y, W - 200, maxLines = 1) - 20f
            y += block(band, text(ctx, 72f, GOLD, true), 110f, y, W - 220, maxLines = 1)
            y += block(blurb, text(ctx, 40f, MUTED, false), 110f, y + 6f, W - 220, maxLines = 2) + 40f
            if (shared.isNotEmpty()) {
                y += block("WE BOTH LOVE", text(ctx, 36f, SAFFRON, true), 110f, y, W - 220)
                y += block(shared.take(4).joinToString(" · "), text(ctx, 44f, 0xFFFFFFFF.toInt(), false), 110f, y + 6f, W - 220, maxLines = 2) + 30f
            }
            if (songs.isNotEmpty() && y < H - 420f) {
                y += block("ON OUR BLEND", text(ctx, 36f, SAFFRON, true), 110f, y, W - 220)
                songs.take(3).forEach { y += block(it, text(ctx, 40f, 0xFFFFFFFF.toInt(), false), 110f, y + 6f, W - 220, maxLines = 1) + 4f }
            }
            footer(ctx)
        }
        return bmp
    }

    /** Draws [img] cropped to fill [rect] with rounded corners (a plain tile when missing). */
    private fun Canvas.image(img: Bitmap?, rect: RectF, radius: Float) {
        if (img == null) { drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A2140.toInt() }); return }
        val shader = android.graphics.BitmapShader(img, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = maxOf(rect.width() / img.width, rect.height() / img.height)
        shader.setLocalMatrix(android.graphics.Matrix().apply {
            setScale(scale, scale)
            postTranslate(rect.left + (rect.width() - img.width * scale) / 2f, rect.top + (rect.height() - img.height * scale) / 2f)
        })
        drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
    }

    private fun accentOf(img: Bitmap?, fallback: Int = 0xFF3A1A08.toInt()) = img?.let {
        runCatching { androidx.palette.graphics.Palette.from(it).generate().getDarkVibrantColor(fallback) }.getOrNull()
    } ?: fallback

    /** Numbered song lines ("1  Title — Artist"), returns the height used. */
    private fun Canvas.songList(ctx: Context, songs: List<Pair<String, String>>, x: Float, y0: Float): Float {
        var y = y0
        songs.take(5).forEachIndexed { i, (t, a) ->
            // Stop before the Aalap mark at the bottom.
            if (y + 110f > H - 200f) return y - y0
            drawText("${i + 1}", x, y + 46f, text(ctx, 44f, GOLD, true))
            block(t, text(ctx, 42f, 0xFFFFFFFF.toInt(), true), x + 70f, y, W - 290, maxLines = 1)
            block(a, text(ctx, 32f, MUTED, false), x + 70f, y + 54f, W - 290, maxLines = 1)
            y += 118f
        }
        return y - y0
    }

    /**
     * A playlist or album as a poster: up to four covers in a grid (one large cover when
     * there's only one), its name, how many songs, and the first five songs.
     */
    fun listCard(ctx: Context, kind: String, covers: List<Bitmap>, title: String, subtitle: String, songs: List<Pair<String, String>>): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            background(accentOf(covers.firstOrNull()))
            drawText(kind.uppercase(), 110f, 220f, text(ctx, 40f, GOLD, true))
            val size = 640f; val left = (W - size) / 2f; val top = 280f
            if (covers.size >= 4) {
                val half = size / 2f
                // Four covers inside one rounded square.
                save()
                clipPath(android.graphics.Path().apply { addRoundRect(RectF(left, top, left + size, top + size), 40f, 40f, android.graphics.Path.Direction.CW) })
                covers.take(4).forEachIndexed { i, c ->
                    val x = left + (i % 2) * half; val y = top + (i / 2) * half
                    image(c, RectF(x, y, x + half, y + half), 0f)
                }
                restore()
            } else image(covers.firstOrNull(), RectF(left, top, left + size, top + size), 40f)
            var y = top + size + 70f
            y += block(title, text(ctx, 72f, 0xFFFFFFFF.toInt(), true), 110f, y, W - 220, maxLines = 2)
            y += 10f + block(subtitle, text(ctx, 38f, MUTED, false), 110f, y + 10f, W - 220, maxLines = 1)
            songList(ctx, songs, 110f, y + 50f)
            footer(ctx)
        }
        return bmp
    }

    /** An artist: their photo in a circle, name, and their top songs. */
    fun artistCard(ctx: Context, photo: Bitmap?, name: String, songs: List<Pair<String, String>>): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            background(accentOf(photo))
            drawText("ARTIST", 110f, 220f, text(ctx, 40f, GOLD, true))
            val size = 560f; val left = (W - size) / 2f; val top = 290f
            image(photo, RectF(left, top, left + size, top + size), size / 2f)
            var y = top + size + 80f
            y += block(name, text(ctx, 84f, 0xFFFFFFFF.toInt(), true), 110f, y, W - 220, maxLines = 2)
            if (songs.isNotEmpty()) {
                drawText("TOP SONGS", 110f, y + 80f, text(ctx, 34f, GOLD, true))
                songList(ctx, songs, 110f, y + 110f)
            }
            footer(ctx)
        }
        return bmp
    }

    /** A Blend invite: your name, the artists and languages you play most, and how to blend. */
    fun tasteCard(ctx: Context, name: String, artists: List<String>, languages: List<String>): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            background(0xFF5A1F4A.toInt())
            drawText("BLEND WITH ME", 110f, 300f, text(ctx, 44f, GOLD, true))
            var y = 360f
            y += block("${name.ifBlank { "My" }}${if (name.isBlank()) "" else "'s"} music taste", text(ctx, 96f, 0xFFFFFFFF.toInt(), true), 110f, y, W - 220, maxLines = 3)
            y += 60f
            if (artists.isNotEmpty()) {
                drawText("ARTISTS I PLAY MOST", 110f, y + 40f, text(ctx, 34f, GOLD, true))
                y += 70f
                artists.take(6).forEach { a -> block("•  $a", text(ctx, 50f, 0xFFFFFFFF.toInt(), true), 110f, y, W - 220, maxLines = 1); y += 74f }
            }
            if (languages.isNotEmpty()) {
                y += 30f
                block("In " + languages.take(3).joinToString(", ") { it.replaceFirstChar { c -> c.uppercase() } }, text(ctx, 42f, MUTED, false), 110f, y, W - 220, maxLines = 1)
                y += 70f
            }
            block("Copy my message and open Aalap → Blend to see how well our music matches.", text(ctx, 40f, MUTED, false), 110f, y + 40f, W - 220, maxLines = 3)
            footer(ctx)
        }
        return bmp
    }

    /** Saves [bitmap] to the share cache and opens the Android share sheet. */
    fun share(ctx: Context, bitmap: Bitmap, name: String, message: String, link: String? = null) {
        val dir = java.io.File(ctx.cacheDir, "share").apply { mkdirs() }
        val file = java.io.File(dir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            // The link is never shown as a raw URL: plain-text apps get just the message;
            // apps that render rich text get "Listen on Aalap" as a hyperlink.
            putExtra(Intent.EXTRA_TEXT, message)
            if (link != null) {
                putExtra(Intent.EXTRA_HTML_TEXT, "${android.text.TextUtils.htmlEncode(message)}<br><a href=\"$link\">Listen on Aalap</a>")
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
