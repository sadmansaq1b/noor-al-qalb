package io.github.sadmansaq1b.noorwallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Draws the wallpaper: a photo and its text, laid out for a tall screen. The photo is never darkened for the text: see Tones. */
class Painter(private val ctx: Context, private val w: Int, private val h: Int) {

    /**
     * How a photo is softened for a mood, as FINISH in wallpaper_core.py.
     * tint is a colour the light leans towards, and tintBy how far (0-1). shade is 0-255, and only for the light of the night.
     */
    private class Finish(val glow: Float, val contrast: Float, val colour: Float, val tint: Int, val tintBy: Float, val shade: Int = 0)

    private val finishes = mapOf(
        "anxious" to Finish(.55f, .88f, 1.30f, Color.rgb(255, 226, 208), .10f),
        "sad" to Finish(.45f, .92f, 1.20f, Color.rgb(255, 220, 182), .13f),
        "lonely" to Finish(.35f, .94f, 1.20f, Color.rgb(255, 212, 168), .10f),
        "overwhelmed" to Finish(.55f, .86f, 1.20f, Color.rgb(248, 236, 226), .08f),
        "angry" to Finish(.30f, .90f, 1.10f, Color.rgb(200, 228, 230), .12f),
        "grateful" to Finish(.22f, .96f, 1.05f, Color.rgb(255, 226, 190), .06f),
        "hopeful" to Finish(.22f, .98f, 1.05f, Color.rgb(255, 220, 176), .06f),
    )
    private val plain = Finish(0f, 1f, 1f, 0, 0f)

    /** As LIGHT in wallpaper_core.py. By day a photo stays as it is. */
    private val lights = mapOf(
        "dawn" to Finish(0f, .97f, .95f, Color.rgb(186, 202, 238), .10f),
        "dusk" to Finish(0f, 1f, 1.08f, Color.rgb(255, 196, 142), .12f),
        "night" to Finish(0f, .95f, .85f, Color.rgb(146, 168, 222), .14f, 40),
    )

    private val column = min(w * .84f, h * .62f)  // the second one is for tablets and open foldables

    /** The colours for a widget on this photo, set by paint. Widgets are mostly in the upper half. */
    var home: Ink? = null
        private set

    /** Without text it is the photo alone, for behind the icons of the home screen. With icons the text stays above the lowest of them. */
    fun paint(sel: Selection, photo: String, text: Boolean = true, light: String = "day", place: String = "middle", icons: Boolean = false): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        drawPhoto(c, photo, finishes[sel.mood] ?: plain, lights[light])
        home = Tones(out).at(.08f, .45f).ink
        if (text) {
            val tones = Tones(out, (w - column) / 2 / w, (w + column) / 2 / w)
            val fit = fit(sel, place, icons)
            drawText(c, fit.layout, clearest(fit, tones), tones)
        }
        return out
    }

    // ── photo ──
    private fun drawPhoto(c: Canvas, photo: String, f: Finish, light: Finish?) {
        val src = Photos.open(ctx, photo).use { BitmapFactory.decodeStream(it) }
        val s = max(w / src.width.toFloat(), h / src.height.toFloat())
        val box = RectF((w - src.width * s) / 2, (h - src.height * s) / 2, (w + src.width * s) / 2, (h + src.height * s) / 2)

        // a small copy, for the glow and for measuring how bright the photo is
        val sw = max(1, w / 16)
        val sh = max(1, h / 16)
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val half = Bitmap.createScaledBitmap(src, max(1, src.width / 4), max(1, src.height / 4), true)
        Canvas(small).drawBitmap(half, null, RectF(box.left / 16, box.top / 16, box.right / 16, box.bottom / 16), SMOOTH)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)

        val mean = px.sumOf { luma(it).toDouble() }.toFloat() / px.size
        val look = look(f, mean).apply { if (light != null) postConcat(look(light, mean * (1 - f.shade / 255f))) }
        val paint = Paint(SMOOTH).apply { colorFilter = ColorMatrixColorFilter(look) }
        c.drawBitmap(src, null, box, paint)
        src.recycle()
        if (f.glow > 0) {
            blur(px, sw, sh, max(1, sh / 60))
            small.setPixels(px, 0, sw, 0, 0, sw, sh)
            paint.alpha = (f.glow * 255).toInt()
            c.drawBitmap(small, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
        }
    }

    private fun luma(p: Int) = .299f * Color.red(p) + .587f * Color.green(p) + .114f * Color.blue(p)

    private fun look(f: Finish, mean: Float): ColorMatrix {
        val m = ColorMatrix()
        fun scale(r: Float, g: Float, b: Float, addR: Float, addG: Float, addB: Float) = m.postConcat(ColorMatrix(floatArrayOf(
            r, 0f, 0f, 0f, addR, 0f, g, 0f, 0f, addG, 0f, 0f, b, 0f, addB, 0f, 0f, 0f, 1f, 0f)))
        val lift = mean * (1 - f.contrast)
        scale(f.contrast, f.contrast, f.contrast, lift, lift, lift)
        m.postConcat(ColorMatrix().apply { setSaturation(f.colour) })
        if (f.tintBy > 0) {
            val r = Color.red(f.tint).toFloat()
            val g = Color.green(f.tint).toFloat()
            val b = Color.blue(f.tint).toFloat()
            val a = min(1f, f.tintBy * 4)
            scale(1 - a + a * r / 255, 1 - a + a * g / 255, 1 - a + a * b / 255, 0f, 0f, 0f)
            val k = f.tintBy * .35f
            scale(1 - k, 1 - k, 1 - k, r * k, g * k, b * k)
        }
        val s = 1 - f.shade / 255f
        scale(s, s, s, 0f, 0f, 0f)
        return m
    }

    /** Three box blurs in each direction look like a Gaussian one. */
    private fun blur(px: IntArray, w: Int, h: Int, r: Int) {
        val line = IntArray(max(w, h))
        fun run(start: Int, step: Int, n: Int) {
            for (i in 0 until n) line[i] = px[start + i * step]
            for (i in 0 until n) {
                var red = 0; var green = 0; var blue = 0
                for (k in -r..r) {
                    val p = line[(i + k).coerceIn(0, n - 1)]
                    red += p shr 16 and 255; green += p shr 8 and 255; blue += p and 255
                }
                val d = 2 * r + 1
                px[start + i * step] = Color.rgb(red / d, green / d, blue / d)
            }
        }
        repeat(3) {
            for (y in 0 until h) run(y * w, 1, w)
            for (x in 0 until w) run(x, w, h)
        }
    }

    // ── text ──
    private fun font(name: String) = fonts.getOrPut(name) { Typeface.createFromAsset(ctx.assets, "fonts/$name") }

    private inner class Style(name: String, size: Float, val lineHeight: Float, tracking: Float = 0f) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = font(name)
            textSize = size
            letterSpacing = tracking
        }
        val height get() = paint.textSize * lineHeight
    }

    /** One line of text, or a gap before the next one. shade picks its colour from the ink of its block. */
    private inner class Line(val text: String, val style: Style?, val height: Float, val block: Int, val shade: (Ink) -> Int)

    /** Only the text, its translation and where it is from: nothing else goes on the wallpaper. */
    private inner class Layout(sel: Selection, scale: Float) {
        private val u = min(w / 1080f, h / 2000f) * scale
        private val gap = 30 * u
        private val alone = sel.what != "both"  // one text gets bigger letters
        private val bn = sel.words != null
        // Bangla letters are larger than Latin ones at the same size, need more room between lines, and are never spaced out
        private fun small(size: Float, line: Float) =
            if (bn) Style("TiroBangla-Regular.ttf", size * 1.2f, line) else Style("Inter-Regular.ttf", size, line, .02f)
        private fun read(size: Float) =
            if (bn) Style("TiroBangla-Regular.ttf", size * .8f, 1.6f) else Style("CormorantGaramond-Medium.ttf", size, 1.24f)
        // The translation is what most people read, so it is the largest. The Arabic stays above it, smaller.
        private val arabic = Style("AmiriQuran.ttf", (if (alone) 54 else 46) * u, 2.05f).apply { paint.textLocale = Locale.forLanguageTag("ar") }
        private val hadithArabic = Style("Amiri-Regular.ttf", 46 * u, 1.7f).apply { paint.textLocale = Locale.forLanguageTag("ar") }
        private val words = read((if (alone) 74 else 51) * u)
        private val ref = small(27 * u, 1.5f)
        val sign = Style("Amiri-Regular.ttf", words.paint.textSize, 1f)

        val lines = ArrayList<Line>()
        val total: Float

        init {
            var block = 0
            fun add(text: String, s: Style, shade: (Ink) -> Int) = wrap(text, s).forEach { lines += Line(it, s, s.height, block, shade) }
            fun space(size: Float) { lines += Line("", null, size, block, Ink::white) }
            if (sel.what != "hadith") {
                // U+065E in the source is an open dammatan, which Amiri Quran has at U+08F1. Display only.
                add(sel.ayah.text.replace('\u065E', '\u08F1'), arabic, Ink::white)
                space(gap * 1.1f)
                if (alone) block = 1
                add("“" + marks(sel.ayah.meaning) + "”", words, Ink::white)
                space(gap * .6f)
                add(marks(sel.ayah.ref), ref, Ink::muted)
            }
            if (sel.what == "both") { space(gap * 2.4f); block = 1 }
            if (sel.what != "ayah") {
                if (sel.what == "hadith" && sel.hadithArabic && sel.hadith.arabic.isNotEmpty()) {
                    add(sel.hadith.arabic, hadithArabic, Ink::white)
                    space(gap)
                    block = 1
                }
                add(marks(sel.hadith.text).let { if (alone && it.first() !in "'\"“‘") "“$it”" else it }, words, Ink::white)
                space(gap * .6f)
                add(marks(sel.hadith.ref), ref, Ink::muted)
                if (sel.hadithGrade && sel.hadith.grade.isNotEmpty()) add(sel.hadith.grade, ref, Ink::accent)
            }
            total = lines.sumOf { it.height.toDouble() }.toFloat()
        }

        /** As few lines as possible, and those about equally long, so that no word is left alone at the end. */
        private fun wrap(text: String, s: Style): List<String> {
            val lines = wrap(text, s, column)
            var narrow = lines
            for (part in 19 downTo 11) narrow = wrap(text, s, column * part / 20).takeIf { it.size == lines.size } ?: break
            return narrow
        }

        private fun wrap(text: String, s: Style, column: Float): List<String> {
            val lines = ArrayList<String>()
            var cur = ""
            for (word in text.split(' ', '\n').filter { it.isNotEmpty() }) {
                val next = if (cur.isEmpty()) word else "$cur $word"
                if (cur.isEmpty() || width(next, s) <= column) cur = next
                else { lines += cur; cur = word }
            }
            return lines + cur
        }

        /** ﷺ isn't in the Latin fonts: it is drawn with Amiri. */
        fun width(line: String, s: Style) = line.split(SALAH).let { parts ->
            parts.sumOf { s.paint.measureText(it).toDouble() }.toFloat() + (parts.size - 1) * sign.paint.measureText(SALAH)
        }

        fun draw(c: Canvas, line: String, s: Style, y: Float, colour: (Paint) -> Unit) {
            val base = y + s.height / 2 - (s.paint.ascent() + s.paint.descent()) / 2
            var x = (w - width(line, s)) / 2
            fun put(text: String, p: Paint) {
                colour(p)
                c.drawText(text, x, base, p)
                x += p.measureText(text)
            }
            line.split(SALAH).forEachIndexed { i, part ->
                if (i > 0) put(SALAH, sign.paint)
                put(part, s.paint)
            }
        }
    }

    /** The largest letters that fit, and the heights between which the text has to stay. */
    private inner class Fit(val layout: Layout, val from: Float, val to: Float)

    /**
     * place is "middle", between the lock screen's clock and its buttons; "upper", above the very large clock that some
     * phones have in the middle; or "lower", near the bottom. A text too long for the last two goes in the middle.
     */
    private fun fit(sel: Selection, place: String, icons: Boolean = false): Fit {
        val low = if (icons) ICONS else LOWER_END
        val (from, to) = when (place) { "upper" -> UPPER to UPPER_END; "lower" -> low - .28f to low; else -> TOP to if (icons) ICONS else BOTTOM }
        if (to < BOTTOM) for (scale in SCALES.takeWhile { it > .7f }) Layout(sel, scale).let { if (it.total <= h * (to - from)) return Fit(it, h * from, h * to) }
        for (scale in SCALES) Layout(sel, scale).let { if (it.total <= h * (BOTTOM - TOP)) return Fit(it, h * TOP, h * BOTTOM) }
        return Fit(Layout(sel, SCALES.last()), h * TOP, h * BOTTOM)
    }

    /** Height of the text as a share of the room it has. For SelfTest: above 1 is a bug. */
    fun fill(sel: Selection) = fit(sel, "middle").let { it.layout.total / (it.to - it.from) }

    /** Where the text begins: in the middle of its room, or as near to it as the text stands out well, so that no line runs from light into dark. */
    private fun clearest(fit: Fit, tones: Tones): Float {
        val spare = max(0f, fit.to - fit.from - fit.layout.total)
        val starts = (0..20).sortedBy { abs(it - 10) }.map { fit.from + spare * it / 20 }
        val found = starts.map { y -> blocks(fit.layout, y).minOf { (top, bottom) -> tones.clear(top, bottom) } }
        val best = found.indexOfFirst { it >= 6 }.takeIf { it >= 0 } ?: found.indices.maxByOrNull { found[it] }!!
        return starts[if (found[best] > 1.15f * found[0]) best else 0]
    }

    /** The top and bottom of each block of text, from 0 to 1. */
    private fun blocks(layout: Layout, from: Float): List<Pair<Float, Float>> {
        val tops = layout.lines.runningFold(from) { y, line -> y + line.height }
        return (0..layout.lines.last().block).map { b ->
            val at = layout.lines.indices.filter { layout.lines[it].block == b && layout.lines[it].style != null }
            tops[at.first()] / h to tops[at.last() + 1] / h
        }
    }

    private fun drawText(c: Canvas, layout: Layout, from: Float, tones: Tones) {
        val lines = layout.lines
        val tops = lines.runningFold(from) { y, line -> y + line.height }
        val bands = blocks(layout, from).map { (top, bottom) -> tones.at(top, bottom) }
        fun all(colour: (Line, Paint) -> Unit) = lines.forEachIndexed { i, line ->
            line.style?.let { s -> layout.draw(c, line.text, s, tops[i]) { colour(line, it) } }
        }
        // A faint, wide haze behind light letters that don't stand out enough by their colour alone: never a hard shadow,
        // and none where the colour is enough or the letters are dark.
        if (bands.any { it.need > 0 }) {
            val soft = BlurMaskFilter(h / 80f, BlurMaskFilter.Blur.NORMAL)
            all { line, p -> p.maskFilter = soft; p.color = Color.argb((HAZE * bands[line.block].need).toInt(), 10, 16, 28) }
        }
        all { line, p -> p.maskFilter = null; p.color = line.shade(bands[line.block].ink) }
    }

    companion object {
        const val TOP = .30f
        const val BOTTOM = .89f
        private const val UPPER = .115f
        private const val UPPER_END = .37f
        private const val ICONS = .75f
        private const val LOWER_END = .82f
        private const val HAZE = 150f
        private const val SALAH = "ﷺ"
        private val SCALES = floatArrayOf(1f, .92f, .85f, .78f, .72f, .66f, .6f, .54f)
        private val SMOOTH = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private val fonts = java.util.concurrent.ConcurrentHashMap<String, Typeface>()

        /** The Latin fonts have ā ī ū ḥ only as a letter and a separate mark. */
        private fun marks(s: String): String = if (s.any { it in '\u0980'..'\u09FF' }) s else Normalizer.normalize(s, Normalizer.Form.NFD)
    }
}
