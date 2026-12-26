package io.github.sadmansaq1b.noorwallpaper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The colours of the text: light or dark, in shades that go with the photo. As Ink in wallpaper_core.py. */
class Ink(val dark: Boolean, val white: Int, val soft: Int, val muted: Int, val accent: Int)

/**
 * Picks the text colours for a photo: cream or a deep shade of the photo's own colour, whichever stands out more.
 * The photo itself is never darkened for the text. The same as Tones in wallpaper_core.py: change both together.
 * from and to are the sides of the text, as a share of the width.
 */
class Tones(photo: Bitmap, from: Float = .08f, to: Float = .92f) {
    /** A part of the photo between two heights, from 0 to 1. need is how much of a haze light letters want there. */
    class Band(val ink: Ink, val need: Float)

    private val px = IntArray(W * H)
    private val light: Ink
    private val dark: Ink
    private var main: Ink
    private var first = true

    init {
        var part = Rect((photo.width * from).toInt(), 0, max((photo.width * to).toInt(), (photo.width * from).toInt() + 1), photo.height)
        var now = photo
        // half by half, so that every pixel counts
        while (true) {
            val w = max(W, part.width() / 2)
            val h = max(H, part.height() / 2)
            val half = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(half).drawBitmap(now, part, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            if (now !== photo) now.recycle()
            now = half
            if (w == W && h == H) break
            part = Rect(0, 0, w, h)
        }
        now.getPixels(px, 0, W, 0, 0, W, H)
        now.recycle()

        fun mean(shift: Int) = px.sumOf { it shr shift and 255 } / px.size / 255f
        val r = mean(16); val g = mean(8); val b = mean(0)
        val high = max(r, max(g, b)); val low = min(r, min(g, b))
        val span = high - low
        val sum = high + low
        val colour = if (span == 0f) 0f else if (sum <= 1) span / sum else span / (2 - sum)
        var hue = if (span == 0f) 0f else when (high) { r -> (g - b) / span; g -> 2 + (b - r) / span; else -> 4 + (r - g) / span } / 6
        hue -= kotlin.math.floor(hue)
        val warm = hue < .19f || hue > .88f
        val grey = colour < .10f
        val own = if (grey) .35f else min(.75f, .35f + colour)
        if (grey) hue = if (hue < .75f) .62f else if (warm) .9f else hue
        light = Ink(false, Color.rgb(255, 253, 247), Color.rgb(255, 251, 242), Color.rgb(247, 241, 228),
            if (grey || !warm) Color.rgb(255, 233, 190) else Color.rgb(255, 240, 208))
        dark = Ink(true, hls(hue, .075f, own), hls(hue, .10f, own), hls(hue, .12f, own), hls(if (grey || !warm) .02f else .94f, .17f, .75f))
        main = better(.08f, .92f).first
    }

    private fun better(top: Float, bottom: Float): Triple<Ink, Float, Float> {
        val a = (top * H).toInt().coerceIn(0, H - 2)
        val b = max(a + 2, min(H, ceil(bottom * H).toInt()))
        val levels = px.copyOfRange(a * W, b * W).map(::luminance).sorted()
        val onLight = contrast(luminance(light.white), levels[levels.size * 9 / 10])
        val onDark = contrast(levels[levels.size / 10], luminance(dark.white))
        return Triple(if (onDark > onLight) dark else light, onLight, onDark)
    }

    /** How well a text would stand out between these heights: the contrast of its weakest part. */
    fun clear(top: Float, bottom: Float) = better(top, bottom).let { max(it.second, it.third) }

    /** For a block of text between these heights. It keeps to the ink of the block above it unless the other is clearly better. */
    fun at(top: Float, bottom: Float): Band {
        val (best, onLight, onDark) = better(top, bottom)
        if (best !== main && max(onLight, onDark) > 1.3f * min(onLight, onDark) && min(onLight, onDark) < (if (first) 4.5f else 3f)) main = best
        first = false
        val reached = if (main.dark) onDark else onLight
        val ink = if (reached < 4.5f) Ink(main.dark, main.white, main.white, main.white, main.accent) else main  // no fainter shades where every bit counts
        return Band(ink, if (main.dark) 0f else ((6 - reached) / 4).coerceIn(0f, 1f))
    }

    companion object {
        private const val W = 48
        private const val H = 90

        private fun linear(v: Int) = (v / 255.0).let { if (v <= 10) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
        fun luminance(c: Int) = (.2126 * linear(Color.red(c)) + .7152 * linear(Color.green(c)) + .0722 * linear(Color.blue(c))).toFloat()
        fun contrast(a: Float, b: Float) = (max(a, b) + .05f) / (min(a, b) + .05f)

        private fun hls(hue: Float, light: Float, colour: Float): Int {
            val c = (1 - abs(2 * light - 1)) * colour
            val x = c * (1 - abs(hue * 6 % 2 - 1))
            val m = light - c / 2
            val (r, g, b) = when ((hue * 6).toInt()) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
                3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
            return Color.rgb(((r + m) * 255).toInt(), ((g + m) * 255).toInt(), ((b + m) * 255).toInt())
        }
    }
}
