package com.music.aalap.ui.components

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.File

/** Draws every Aaj ka Aalap poster as the Android card does (352 × 212 dp at 2×) and saves it. */
fun main(args: Array<String>) {
    val dir = File(args[0]).apply { mkdirs() }
    val w = 704; val h = 424
    val json = StringBuilder("[\n")
    PosterDesigns.forEachIndexed { i, d ->
        val bmp = ImageBitmap(w, h)
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, Canvas(bmp), Size(w.toFloat(), h.toFloat())) { d.paint(this) }
        val img = org.jetbrains.skia.Image.makeFromBitmap(bmp.asSkiaBitmap())
        File(dir, "poster_%03d.jpg".format(i)).writeBytes(img.encodeToData(org.jetbrains.skia.EncodedImageFormat.JPEG, 86)!!.bytes)
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
        json.append("""  {"craft": "${esc(d.craft)}", "origin": "${esc(d.origin)}", "panel": "%08X"}""".format(d.panel.toArgb()))
        json.append(if (i < PosterDesigns.size - 1) ",\n" else "\n")
    }
    File(dir, "posters.json").writeText(json.append("]\n").toString())
    println("exported ${PosterDesigns.size}")
}
