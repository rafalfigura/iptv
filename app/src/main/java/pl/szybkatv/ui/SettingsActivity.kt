package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.data.Source
import pl.szybkatv.data.Updater
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import pl.szybkatv.tr
import pl.szybkatv.trn

/** Settings: sections on the left, only the selected section on the right. Right enters, left and Back return to the sections. */
class SettingsActivity : Activity() {
    /** Values computed again on every change, without building views. */
    private val values = ArrayList<Pair<TextView, () -> String>>()
    private val items = ArrayList<TextView>()
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var back: View
    private lateinit var phone: View
    private var section = -1
    private val options by lazy { Options(app) }
    /** The password or key of this item is currently revealed. */
    private var shown = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        content = column()
        scroll = ScrollView(this).apply { isFocusable = false; isVerticalScrollBarEnabled = false; addView(content) }
        back = button(tr(R.string.back)) { finish() }.apply { textSize = 13f; setPadding(dp(16), 0, dp(16), 0) }
        phone = button(tr(R.string.settings_phone)) { PhoneActivity.open(this, "/?s=$section") }.apply { textSize = 13f; setPadding(dp(16), 0, dp(16), 0) }
        val list = column()
        for ((n, name) in SECTIONS.withIndex()) list.addView(item(n, name), params(MATCH, dp(46)))
        setContentView(column().apply {
            setBackgroundColor(BG)
            setPadding(dp(30), dp(21), dp(30), 0)
            addView(row().apply {
                addView(back, params(WRAP, MATCH, right = dp(14)))
                addView(label(tr(R.string.settings), 18f, bold = true), params(0, WRAP, 1f))
                addView(phone, params(WRAP, MATCH, right = dp(14)))
                addView(TextClock(context).apply { format24Hour = "HH:mm"; format12Hour = "HH:mm"; textSize = 15f; setTextColor(TEXT) })
            }, params(MATCH, dp(36), bottom = dp(12)))
            addView(row().apply {
                gravity = Gravity.TOP
                addView(list, params(dp(236), WRAP, right = dp(16)))
                addView(column().apply { background = box(PANEL, 9); setPadding(dp(12), dp(8), dp(12), 0); addView(scroll, params(MATCH, MATCH)) }, params(0, MATCH, 1f))
            }, params(MATCH, 0, 1f, bottom = dp(18)))
        })
        show(app.settings.section.coerceIn(0, SECTIONS.size - 1))
        items[section].requestFocus()
    }

    private fun item(n: Int, name: String) = label(name, 14f).apply {
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focusBox(CARD))
            addState(intArrayOf(android.R.attr.state_activated), android.graphics.drawable.InsetDrawable(box(ACTIVE), dp(4)))
            addState(intArrayOf(), android.graphics.drawable.ColorDrawable(0))
        }
        setPadding(dp(18), 0, dp(12), 0) // after the background, because the focus frame has its own padding
        setOnFocusChangeListener { _, on -> if (on) show(n) }
        setOnClickListener { show(n); enter() }
        items += this
    }

    private fun show(n: Int) {
        if (n == section) return
        cover()
        section = n
        app.settings.section = n
        items.forEachIndexed { i, v -> v.isActivated = i == n }
        build()
        scroll.scrollTo(0, 0)
    }

    // ---------- Remote ----------

    private fun inside(v: View?): Boolean = generateSequence(v) { it.parent as? View }.any { it === content }
    private fun enter() { content.getFocusables(View.FOCUS_DOWN).firstOrNull()?.requestFocus() }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> return super.dispatchKeyEvent(e)
        }
        val at = window.currentFocus ?: return super.dispatchKeyEvent(e)
        if (e.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e)
        if (inside(at)) {
            val next = at.focusSearch(dir)?.takeIf { it !== at && inside(it) }
            // Sideways movement is only between buttons next to each other; left from the first one returns to the sections.
            val go = next?.takeIf { dir == View.FOCUS_UP || dir == View.FOCUS_DOWN || it.parent === at.parent && at.parent !== content }
            when {
                go != null -> go.requestFocus()
                dir == View.FOCUS_LEFT -> items[section].requestFocus()
                dir == View.FOCUS_UP -> scroll.smoothScrollTo(0, 0)
                dir == View.FOCUS_DOWN -> scroll.smoothScrollTo(0, content.height)
            }
            return true
        }
        val n = items.indexOf(at)
        when {
            (at === back || at === phone) && dir == View.FOCUS_DOWN -> items[section].requestFocus()
            at === back && dir == View.FOCUS_RIGHT -> phone.requestFocus()
            at === phone && dir == View.FOCUS_LEFT -> back.requestFocus()
            at === back || at === phone -> Unit
            n < 0 -> return super.dispatchKeyEvent(e)
            dir == View.FOCUS_RIGHT -> enter()
            dir == View.FOCUS_UP -> (items.getOrNull(n - 1) ?: phone).requestFocus()
            dir == View.FOCUS_DOWN -> items.getOrNull(n + 1)?.requestFocus()
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (inside(window.currentFocus)) items[section].requestFocus() else finish() }

    // ---------- Sections ----------

    /** Builds the selected section; focus stays on the same item. */
    private fun build() {
        val at = if (inside(window.currentFocus)) content.getFocusables(View.FOCUS_DOWN).indexOf(window.currentFocus) else -1
        values.clear()
        content.removeAllViews()
        val all = options.section(section)
        offered = all.any { it.id == Options.INSTALL }
        var n = 0
        while (n < all.size) {
            // "Edytuj" and the account buttons stand in one row.
            val group = all.drop(n).takeWhile { it.type == Option.Type.BUTTON || it.id.startsWith("account:") && it.id != "account:0" }
            if (group.isEmpty()) draw(all[n++]) else { buttons(group.map { o -> o.name to { press(o) } }); n += group.size }
        }
        content.addView(View(this), params(MATCH, dp(10)))
        update()
        if (at >= 0) content.getFocusables(View.FOCUS_DOWN).let { it.getOrNull(at.coerceAtMost(it.size - 1)) ?: items[section] }.requestFocus()
    }

    /** One item of the shared list as a row for the remote. */
    private fun draw(o: Option) = when (o.type) {
        Option.Type.HEAD -> head(o.name)
        Option.Type.NOTE -> note(o.name)
        Option.Type.INFO -> info(o.name, o.value)
        Option.Type.PASSWORD -> act(o.name, { if (shown == o.id) o.value() else tr(R.string.password_dots) }) { if (shown == o.id) cover() else uncover(o.id) }
        Option.Type.SWITCH -> act(o.name, o.value) { run(o, if ("1" in o.chosen()) "0" else "1") }
        Option.Type.CHOICE -> act(o.name, o.value) {
            val all = o.choices()
            Dialogs.pick(this, o.title, all.map { it.second }.toTypedArray(), all.indexOfFirst { it.first in o.chosen() }) { run(o, all[it].first) }
        }
        Option.Type.MULTI -> act(o.name, o.value) { Dialogs.chooseLanguages(this) { update() } }
        Option.Type.TEXT -> act(o.name, o.value) { typeIn(o, o.chosen().first()) }
        Option.Type.SECRET -> act(o.name, { if (shown == o.id) o.chosen().first() else o.value() }) { keyMenu(o) }
        Option.Type.ACTION, Option.Type.BUTTON, Option.Type.LINK -> act(o.name, o.value) { press(o) }
    }

    private fun press(o: Option) {
        val id = o.id.substringAfter(':', "").toLongOrNull() ?: 0
        when {
            o.id == "vpn" -> Status.openVpn(this)
            o.id == Options.OVERLAY -> Overlay.open(this)
            o.id == "config" -> PhoneActivity.open(this, "/config")
            o.id == "errors" -> startActivity(Intent(this, ErrorsActivity::class.java))
            o.id == "analysis" -> startActivity(Intent(this, AnalysisActivity::class.java))
            o.id == "rows" -> OrderActivity.open(this, app.settings.type)
            o.id == "categories" -> startActivity(Intent(this, CategoriesActivity::class.java))
            o.id == "account:0" -> startActivity(Intent(this, SourcesActivity::class.java))
            o.id.startsWith("account:") -> SourcesActivity.edit(this, id)
            o.id == Options.INSTALL -> Install.start(this)
            o.id == Options.BACK -> Install.back(this)
            o.ask != null -> app.read {
                val q = o.ask.invoke()
                app.ui { if (!isFinishing) AlertDialog.Builder(this).setTitle(q.title).setMessage(q.text).setPositiveButton(q.yes) { _, _ -> run(o, "") }.setNegativeButton(tr(R.string.cancel), null).show() }
            }
            else -> run(o, "")
        }
    }

    private fun run(o: Option, value: String) {
        val text = o.set(value)
        if (text.isNotEmpty()) say(text)
        if (o.type == Option.Type.BUTTON || o.id.startsWith(Options.REMIND)) build() else update()
    }

    private fun typeIn(o: Option, now: String) {
        val field = EditText(this).apply { setText(now); inputType = InputType.TYPE_CLASS_TEXT or if (o.type == Option.Type.SECRET) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true }
        val d = AlertDialog.Builder(this).setTitle(o.title).setView(field)
            .setPositiveButton(tr(R.string.save)) { _, _ -> if (o.type == Option.Type.TEXT || field.text.isNotBlank()) run(o, field.text.toString()); load() }
            .setNegativeButton(tr(R.string.cancel), null).create()
        if (o.type == Option.Type.SECRET) d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.show()
    }

    private fun keyMenu(o: Option) {
        if (shown == o.id) return cover()
        val saved = o.chosen().first()
        val typed = listOf((if (saved.isEmpty()) tr(R.string.type_remote) else tr(R.string.type_other_remote)) to { typeIn(o, "") }, tr(R.string.type_phone) to { PhoneActivity.open(this, "/?s=${Options.PICTURES}") })
        val all = if (saved.isEmpty()) typed else typed + listOf(tr(R.string.show) to { uncover(o.id) }, tr(R.string.check) to { run(o, saved) }, tr(R.string.remove) to { run(o, "") })
        AlertDialog.Builder(this).setTitle(o.title).setItems(all.map { it.first }.toTypedArray()) { _, n -> all[n].second() }.show()
    }

    // ---------- Building blocks ----------

    private fun head(text: String) = content.addView(label(text.uppercase(), 10f, HEAD, bold = true), params(MATCH, WRAP, left = dp(18), top = dp(if (content.childCount == 0) 4 else 12), bottom = dp(2)))

    private fun note(text: String) = content.addView(label(text, 12f, HEAD, lines = 5), params(MATCH, WRAP, left = dp(18), right = dp(18), top = dp(8)))

    /** Plain information: the remote skips it. A long value wraps instead of being cut. */
    private fun info(name: String, value: () -> String) = content.addView(line(name, value, DIM).apply { minimumHeight = dp(32); setPadding(dp(18), dp(3), dp(18), dp(3)) }, params(MATCH, WRAP))

    // The row has 36 dp of padding and 4 dp for the focus frame on each side.
    private fun act(name: String, value: () -> String, run: () -> Unit) = content.addView(line(name, value, TEXT).apply {
        isFocusable = true
        background = tileBox(CARD)
        setPadding(dp(18), dp(6), dp(18), dp(6))
        minimumHeight = dp(42)
        setOnClickListener { run() }
    }, params(MATCH, WRAP))

    private fun line(name: String, value: () -> String, color: Int): LinearLayout = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(label(name, 13f, color), params(WRAP, WRAP))
        addView(label("", 13f, if (color == DIM) TEXT else DIM, lines = 0).apply { gravity = Gravity.END; values += this to value }, params(0, WRAP, 1f, left = dp(16)))
    }

    private fun buttons(list: List<Pair<String, () -> Unit>>) = content.addView(row().apply {
        for ((name, run) in list) addView(label(name, 13f).apply {
            isFocusable = true
            gravity = Gravity.CENTER
            background = tileBox(CARD)
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { run() }
        }, params(0, dp(42), if (name.length > 10) 1.7f else 1f))
    }, params(MATCH, WRAP, top = dp(4)))

    private fun update() = values.forEach { (v, text) -> v.text = text() }

    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // ---------- Data ----------

    override fun onResume() {
        super.onResume()
        app.onLink = { update(); resolve() }
        app.onStatus = { text, finished -> if (finished) { if (text.isNotEmpty()) say(text); load() } else update() }
        app.onUpdate = { if (section == SECTIONS.size - 1 && offered != (app.updater.step == Updater.Step.READY)) build() else update() }
        Install.resumed(this)
        update(); load(); resolve()
    }

    /** Whether the installation row is visible. */
    private var offered = false

    override fun onPause() { cover(); app.onLink = null; app.onUpdate = null; app.onStatus = null; super.onPause() }

    /** The number of the last reading; the answer of an earlier one must not replace a newer one. */
    @Volatile private var reading = 0

    /** The accounts show up at once; counting items and pictures comes later and does not wait together with the rows of the home screen. */
    private fun load() {
        val n = ++reading
        app.soon { val f = options.quick(); app.ui { if (n == reading) take(f) } }
        app.read { if (n == reading) { val f = options.read(); app.ui { if (n == reading) take(f) } } }
    }

    private fun take(f: Options.Facts) {
        if (isFinishing) return
        // New views only when accounts have changed; otherwise new values are enough.
        val same = options.loaded != null && options.facts.sources.map(::sign) == f.sources.map(::sign)
        options.facts = f
        if (section == 0 && !same) build() else update()
        resolve()
    }

    private fun sign(s: Source) = listOf(s.id, s.name, s.url, s.user, s.pass, s.updated)

    private fun resolve() = options.resolve { if (!isFinishing) update() }

    // ---------- Password and key ----------

    /** A revealed password does not go to screenshots or to the preview of recent apps. */
    private fun uncover(id: String) { shown = id; window.addFlags(WindowManager.LayoutParams.FLAG_SECURE); update() }

    private fun cover() {
        if (shown.isEmpty()) return
        shown = ""
        update()
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    companion object {
        private const val HEAD = 0xFF9AA6B8.toInt()
        val SECTIONS get() = Options.SECTIONS

        fun number(n: Int): String = String.format(Texts.locale, "%,d", n).replace('\u00a0', ' ').replace('\u202f', ' ')

        /** The server with its port, also when the address does not give one. */
        fun address(url: String): String {
            val u = android.net.Uri.parse(url)
            val host = u.host ?: return url
            return "$host:" + if (u.port > 0) u.port else if (u.scheme == "https") 443 else 80
        }

        /** Days counted by the calendar: an account valid until tomorrow has one more day. */
        fun until(at: Long?, now: Long = System.currentTimeMillis()): String {
            if (at == null) return tr(R.string.unknown_n)
            if (at == 0L) return tr(R.string.no_end)
            val left = days(now, at)
            val day = SimpleDateFormat(tr(R.string.date_long), Texts.locale).format(Date(at))
            return day + when { at < now -> tr(R.string.overdue); left == 0 -> tr(R.string.ends_today); else -> trn(R.plurals.days_left, left, left) }
        }

        private fun days(from: Long, to: Long): Int {
            fun start(t: Long) = Calendar.getInstance().apply { timeInMillis = t; set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            return Math.round((start(to) - start(from)) / TimeUnit.DAYS.toMillis(1).toDouble()).toInt()
        }

        fun moment(at: Long, now: Long = System.currentTimeMillis()): String {
            val hour = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(at))
            return when (days(now, at)) { 0 -> tr(R.string.today_at, hour); 1 -> tr(R.string.tomorrow_at, hour); -1 -> tr(R.string.yesterday_at, hour); else -> SimpleDateFormat(tr(R.string.date_short), Texts.locale).format(Date(at)) + " $hour" }
        }

        fun next(last: Long, hours: Int, now: Long = System.currentTimeMillis()): String {
            val at = last + TimeUnit.HOURS.toMillis(hours.toLong())
            return if (last == 0L || last > now || at <= now) tr(R.string.at_next_chance) else moment(at, now)
        }
    }
}
