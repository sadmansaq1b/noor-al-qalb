package io.github.sadmansaq1b.noorwallpaper

import android.app.PendingIntent
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** What the widget shows and how it looks. */
class Look(ctx: Context) {
    private val p = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE)
    private fun put(key: String, v: Any) = p.edit().apply { if (v is Boolean) putBoolean(key, v) else putString(key, v.toString()) }.apply()

    var time get() = p.getBoolean("time", true); set(v) = put("time", v)
    var date get() = p.getBoolean("date", true); set(v) = put("date", v)
    var hijri get() = p.getBoolean("hijri", true); set(v) = put("hijri", v)
    var weather get() = p.getBoolean("weather", false); set(v) = put("weather", v)
    var fahrenheit get() = p.getBoolean("fahrenheit", false); set(v) = put("fahrenheit", v)
    /** The next prayer, or with five all of today's. */
    var prayer get() = p.getBoolean("prayer", false); set(v) = put("prayer", v)
    var five get() = p.getBoolean("five", false); set(v) = put("five", v)
    var ramadan get() = p.getBoolean("ramadan", false); set(v) = put("ramadan", v)
    /** Sehri and iftar: off, ramadan or always */
    var fasting: String get() = p.getString("fasting", null) ?: "off"; set(v) = put("fasting", v)
    /** When Asr begins, and how Fajr and Isha are worked out: see Prayer.METHODS. */
    var hanafi get() = p.getBoolean("hanafi", true); set(v) = put("hanafi", v)
    var method: String get() = p.getString("method", null) ?: "karachi"; set(v) = put("method", v)
    /** Counts to 33, 33 and 34 as it is tapped. */
    var dhikr get() = p.getBoolean("dhikr", false); set(v) = put("dhikr", v)
    /** The user's own line */
    var note: String get() = p.getString("note", null).orEmpty(); set(v) = put("note", v)
    /** Nothing behind the text, or "glass" */
    var back: String get() = if (p.getString("back", null) == "glass") "glass" else "clear"; set(v) = put("back", v)
    /** auto (from the wallpaper), cream, gold or dark */
    var colour: String get() = p.getString("colour", null) ?: "auto"; set(v) = put("colour", v)
    /** left, centre or right */
    var align: String get() = p.getString("align", null) ?: "centre"; set(v) = put("align", v)
    /** What goes with the wallpaper that Noor put on the home screen. */
    var tone: Ink?
        get() = p.getString("tone", null)?.split(' ')?.map { it.toInt() }?.let { Ink(Tones.luminance(it[0]) < .2f, it[0], it[1], it[1], it[2]) }
        set(v) = p.edit().apply { if (v == null) remove("tone") else putString("tone", "${v.white} ${v.soft} ${v.accent}") }.apply()
    /** s, m or l */
    var size: String get() = p.getString("size", null) ?: "m"; set(v) = put("size", v)

    var city: Weather.City?
        get() = p.getString("city", null)?.split('\n')?.let { Weather.City(it[0], it[1], it[2].toDouble(), it[3].toDouble()) }
        set(v) = p.edit().apply { if (v == null) remove("city") else putString("city", "${v.name}\n${v.place}\n${v.lat}\n${v.lon}") }.remove("now").apply()
    var now: Weather.Now?
        get() = p.getString("now", null)?.split(' ')?.let { Weather.Now(it[0].toDouble(), it[1].toInt(), it[2] == "1", it[3].toLong()) }
        set(v) = p.edit().apply { if (v == null) remove("now") else putString("now", "${v.celsius} ${v.code} ${if (v.day) 1 else 0} ${v.at}") }.apply()

    val showsWeather get() = weather && city != null
    val showsPrayer get() = prayer && city != null
    fun nextPrayer(now: Instant = Instant.now()) = city?.takeIf { prayer }?.let { Prayer.next(now, it.lat, it.lon, method, hanafi) }
    val showsFasting get() = fasting != "off" && city != null
    fun prayers(day: LocalDate = LocalDate.now()) = city?.takeIf { prayer && five }?.let { Prayer.times(day, it.lat, it.lon, method, hanafi) }?.filterKeys { it != "Sunrise" }
    fun nextFast(hijriOffset: Int, now: Instant = Instant.now()) = city?.takeIf { showsFasting }
        ?.let { Prayer.fasting(now, it.lat, it.lon, method, if (fasting == "ramadan") hijriOffset else null) }
    override fun toString() = p.all.toSortedMap().toString()
}

/** Subhanallah and Al-hamdulillah 33 times and Allahu Akbar 34 (Sahih Muslim 596). It starts afresh each day. As in widget.py. */
object Dhikr {
    val WORDS = listOf("Subhanallah" to 33, "Al-hamdulillah" to 33, "Allahu Akbar" to 34)

    class Count(val step: Int = 0, val count: Int = 0, val rounds: Int = 0) {
        val next get() = if (count + 1 < WORDS[step].second) Count(step, count + 1, rounds) else Count((step + 1) % 3, 0, rounds + step / 2)
        override fun toString() = "${WORDS[step].first}  $count / ${WORDS[step].second}" + if (rounds > 0) "  ·  $rounds done" else ""
    }

    private fun saved(ctx: Context) = ctx.getSharedPreferences("dhikr", Context.MODE_PRIVATE)
    fun now(ctx: Context) = saved(ctx).getString("count", null)?.split(' ')?.takeIf { it[0] == LocalDate.now().toString() }
        ?.let { Count(it[1].toInt(), it[2].toInt(), it[3].toInt()) } ?: Count()
    fun tap(ctx: Context) = now(ctx).next.let { saved(ctx).edit().putString("count", "${LocalDate.now()} ${it.step} ${it.count} ${it.rounds}").apply() }
}

object Widget {
    private const val TIME = 60f
    private const val SMALL = 14f
    private const val TEMP = 17f
    private const val FAST = 15f
    private val LIGHT = Color.rgb(255, 253, 247)
    private val DARK = Color.rgb(22, 26, 34).let { Ink(true, it, it, it, it) }
    private val DATE = DateTimeFormatter.ofPattern("EEE d MMM")

    private fun ids(ctx: Context) = AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, ClockWidget::class.java)) ?: IntArray(0)
    fun active(ctx: Context) = ids(ctx).isNotEmpty()

    fun update(ctx: Context) {
        val all = AppWidgetManager.getInstance(ctx)
        val upright = ctx.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        for (id in ids(ctx)) {
            val o = all.getAppWidgetOptions(id)
            val w = o.getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
            val h = o.getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            all.updateAppWidget(id, views(ctx, if (w > 0) w else 250, if (h > 0) h else 110).apply {
                setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(ctx, 0,
                    Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                setOnClickPendingIntent(R.id.dhikr, PendingIntent.getBroadcast(ctx, 1,
                    Intent(ctx, ClockWidget::class.java).setAction(ClockWidget.COUNT), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            })
        }
    }

    /** The colours for the wallpaper on the home screen: null for light letters. */
    private fun behind(ctx: Context): Ink? {
        if (Engine.load(ctx).run { where != "lock_only" && lastRendered != null }) return Look(ctx).tone
        // somebody else's wallpaper: the phone tells its main colour
        val main = if (Build.VERSION.SDK_INT >= 27) WallpaperManager.getInstance(ctx).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb() else null
        return if (main != null && Tones.luminance(main) > .3f) DARK else null
    }

    /** The widget, made smaller if it wouldn't fit in this many dp, and with fewer lines if that isn't enough.
     *  tone is what goes with the wallpaper behind it. */
    fun views(ctx: Context, w: Int, h: Int, tone: Ink? = behind(ctx)): RemoteViews {
        val look = Look(ctx)
        val today = LocalDate.now()
        val hijri = toHijri(today, Engine.load(ctx).hijriOffset).let { "${it.day} ${HIJRI_MONTHS[it.month - 1]} ${it.year}" }
        val hijriText = if (look.date) "  ·  $hijri" else hijri
        val now = look.now?.takeIf { it.fresh }
        val sky = now?.let { Weather.sky(it.code, it.day) }
        val temp = now?.let { "${(if (look.fahrenheit) it.celsius * 9 / 5 + 32 else it.celsius).roundToInt()}°" }.orEmpty()
        val skyText = if (sky != null) "${sky.first}  ·  ${look.city?.name}" else if (look.now == null) "Getting the weather…" else "No recent weather"

        val clock = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(ctx)) "H:mm" else "h:mm a").withZone(ZoneId.systemDefault())
        val short = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(ctx)) "H:mm" else "h:mm").withZone(ZoneId.systemDefault())
        val five = look.prayers(today)?.map { (name, at) -> "$name ${short.format(at)}" }
        val next = five?.take(3)?.joinToString("   ") ?: look.nextPrayer()?.let { (name, at) -> "$name  ${clock.format(at)}" }
        val later = five?.drop(3)?.joinToString("   ")
        val line = if (five != null) SMALL else TEMP
        val dhikr = if (look.dhikr) Dhikr.now(ctx).toString() else null
        val fast = look.nextFast(Engine.load(ctx).hijriOffset)?.let { (sehri, iftar) -> "Sehri ${clock.format(sehri)}  ·  Iftar ${clock.format(iftar)}" }
        val ramadan = if (look.ramadan) Prayer.ramadan(today, Engine.load(ctx).hijriOffset) else null
        val pen = Paint()
        fun wide(s: String, size: Float) = pen.apply { textSize = size }.measureText(s)
        // width and height of each line, the most important first
        val lines = linkedMapOf<Int, Pair<Float, Float>>()
        if (look.time) lines[R.id.time] = wide("00:00", TIME) to TIME * 1.18f
        if (look.date || look.hijri) lines[R.id.dates] = (if (look.date) wide(DATE.format(today), SMALL) else 0f) +
            (if (look.hijri) wide(hijriText, SMALL) else 0f) to SMALL * 1.4f + 2
        if (next != null) lines[R.id.prayer] = wide(next, line) + 2 to line * 1.4f + 2
        if (later != null) lines[R.id.prayer2] = wide(later, line) + 2 to line * 1.4f
        if (fast != null) lines[R.id.fasting] = wide(fast, FAST) + 2 to FAST * 1.4f + 2
        if (look.showsWeather) lines[R.id.weather] = 36 + wide(temp, TEMP) + wide(skyText, SMALL) to 28f
        if (ramadan != null) lines[R.id.ramadan] = wide(ramadan, SMALL) + 2 to SMALL * 1.4f + 2
        if (dhikr != null) lines[R.id.dhikr] = wide(dhikr, FAST) + 2 to FAST * 1.4f + 14
        if (look.note.isNotEmpty()) lines[R.id.note] = wide(look.note, SMALL) + 2 to SMALL * 1.4f + 2
        if (lines.isEmpty()) lines[R.id.time] = wide("00:00", TIME) to TIME * 1.18f  // only sehri and iftar, outside Ramadan
        fun room() = minOf((w - 30) / lines.values.maxOf { it.first }, (h - 24) / lines.values.map { it.second }.sum())
        while (lines.size > 1 && room() < .62f) lines.remove(lines.keys.last())
        val k = minOf(when (look.size) { "s" -> .8f; "l" -> 1.3f; else -> 1f }, room()).coerceAtLeast(.3f)

        val ink = when (look.colour) {
            "gold" -> Color.parseColor("#E3C27C") to Color.parseColor("#E3C27C")
            "dark" -> DARK.white to DARK.soft
            "cream" -> LIGHT to LIGHT
            else -> if (tone == null || look.back == "glass") LIGHT to LIGHT else tone.white to tone.soft
        }
        val (strong, quiet) = ink
        return RemoteViews(ctx.packageName, R.layout.widget).apply {
            fun show(id: Int, on: Boolean) = setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
            fun style(id: Int, size: Float, colour: Int) {
                setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_DIP, size * k)
                setTextColor(id, colour)
            }
            setInt(android.R.id.background, "setBackgroundResource",
                if (look.back == "glass") R.drawable.widget_glass else R.drawable.widget_clear)
            setInt(android.R.id.background, "setGravity", Gravity.CENTER_VERTICAL or
                when (look.align) { "left" -> Gravity.LEFT; "right" -> Gravity.RIGHT; else -> Gravity.CENTER_HORIZONTAL })
            for (id in listOf(R.id.time, R.id.dates, R.id.prayer, R.id.prayer2, R.id.fasting, R.id.ramadan, R.id.weather, R.id.dhikr, R.id.note)) show(id, id in lines)
            show(R.id.date, look.date)
            show(R.id.hijri, look.hijri)
            show(R.id.icon, sky != null)
            show(R.id.temp, sky != null)
            style(R.id.time, TIME, strong)
            style(R.id.date, SMALL, quiet)
            style(R.id.hijri, SMALL, quiet)
            style(R.id.prayer, line, strong)
            style(R.id.prayer2, line, strong)
            style(R.id.dhikr, FAST, strong)
            style(R.id.note, SMALL, quiet)
            setTextViewText(R.id.prayer2, later.orEmpty())
            setTextViewText(R.id.dhikr, dhikr.orEmpty())
            setTextViewText(R.id.note, look.note)
            style(R.id.fasting, FAST, strong)
            style(R.id.ramadan, SMALL, quiet)
            style(R.id.temp, TEMP, strong)
            setTextViewText(R.id.prayer, next.orEmpty())
            setTextViewText(R.id.fasting, fast.orEmpty())
            setTextViewText(R.id.ramadan, ramadan.orEmpty())
            style(R.id.sky, SMALL, quiet)
            setTextViewText(R.id.hijri, hijriText)
            setTextViewText(R.id.temp, temp)
            setTextViewText(R.id.sky, skyText)
            if (sky != null) setImageViewResource(R.id.icon, sky.second)
            setInt(R.id.icon, "setColorFilter", strong)
        }
    }
}

class ClockWidget : AppWidgetProvider() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != COUNT) return super.onReceive(ctx, intent)
        Dhikr.tap(ctx)
        Widget.update(ctx)
    }

    override fun onUpdate(ctx: Context, all: AppWidgetManager, ids: IntArray) {
        Widget.update(ctx)
        Daily.schedule(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, all: AppWidgetManager, id: Int, options: Bundle) = Widget.update(ctx)

    override fun onDisabled(ctx: Context) = Daily.schedule(ctx)

    companion object { const val COUNT = "io.github.sadmansaq1b.noorwallpaper.COUNT" }
}
