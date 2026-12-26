package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import pl.szybkatv.App
import pl.szybkatv.R
import pl.szybkatv.core.Airings
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Reminder
import pl.szybkatv.core.Reminding
import pl.szybkatv.data.Home

/**
 * A small card with "Włącz" and "Zamknij", over whatever is on the screen. It never changes the channel by itself and goes away after a minute.
 * Over our own screens it needs no permission. Everything here runs on the main thread.
 */
class ReminderCard(private val app: App) {
    private val handler = Handler(Looper.getMainLooper())
    /** Our screen in front, if any. */
    private var top: Activity? = null
    private var player: PlayerActivity? = null

    /** What the card is about; it outlives [view], because the card moves from screen to screen. */
    var shown: Reminder? = null
        private set
    var view: View? = null
        private set
    private var host: Activity? = null
    private var windows: WindowManager? = null
    private var deciding = false
    private val expire = Runnable { val r = shown; val seen = top != null; close(); if (r != null) { if (seen) app.reminders.remove(r.id) else app.reminders.miss(r.id) }; check() }

    fun created(a: Activity) { if (a is PlayerActivity) player = a }
    fun destroyed(a: Activity) { if (player === a) player = null }
    fun resumed(a: Activity) { top = a; handler.post(::check) }
    fun paused(a: Activity) {
        if (top === a) top = null
        if (host === a) { detach(); handler.postDelayed(::check, MOVE) }
    }

    /** Shows what is due, if anything. */
    fun check() {
        if (deciding) return
        if (shown != null) { if (view == null) attach(); return }
        val r = Reminding.due(app.reminders.all, System.currentTimeMillis(), missed = top != null) ?: return app.reminders.schedule()
        // Nobody would see it: it waits until the app is opened, as long as the broadcast lasts.
        if (top == null && (!Overlay.allowed(app) || !(app.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)) { app.reminders.miss(r.id); return check() }
        deciding = true
        app.read {
            val on = if (app.playing && PlayQueue.isLive) PlayQueue.channels?.getOrNull(PlayQueue.index) else null
            val same = on != null && app.db.keyed(r.key)?.let { it.id == on || on in app.db.versions(it.id) } == true
            app.ui {
                deciding = false
                if (app.reminders.all.none { it.id == r.id }) return@ui check()
                if (same) {
                    Toast.makeText(app, "${Reminding.words(r, System.currentTimeMillis())}: ${r.title}", Toast.LENGTH_LONG).show()
                    app.reminders.remove(r.id)
                    return@ui check()
                }
                shown = r
                handler.postDelayed(expire, STAYS)
                attach()
            }
        }
    }

    /** False when the system does not let the card in; it then waits for one of our screens. */
    private fun attach(): Boolean {
        val r = shown ?: return false
        val a = top
        if (a == null && !Overlay.allowed(app)) return false
        val c: Context = a ?: ContextThemeWrapper(app, R.style.Tv)
        val v = Card(c, r)
        @Suppress("DEPRECATION")
        val type = if (a != null) WindowManager.LayoutParams.TYPE_APPLICATION else if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        val w = (if (a != null) a.windowManager else app.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        val p = WindowManager.LayoutParams(c.dp(380), WRAP, type, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.TOP or Gravity.END
        p.x = c.dp(26); p.y = c.dp(26)
        p.title = "Przypomnienie"
        try { w.addView(v, p) } catch (e: RuntimeException) { Log.w("SzybkaTV", "Przypomnienie: ${e.javaClass.simpleName}"); return false }
        view = v; host = a; windows = w
        return true
    }

    private fun detach() {
        val v = view ?: return
        try { windows?.removeViewImmediate(v) } catch (e: IllegalArgumentException) { }
        view = null; host = null; windows = null
    }

    private fun close() { handler.removeCallbacks(expire); shown = null; detach() }

    private fun dismiss(r: Reminder) { close(); app.reminders.remove(r.id); check() }

    /** The window stays until the player has started: without it the system may not let an app from behind open a screen. */
    private fun play(r: Reminder) {
        handler.removeCallbacks(expire)
        app.reminders.remove(r.id)
        app.soon {
            val item = app.db.keyed(r.key)
            val all = if (item == null) LongArray(0) else app.db.ids(Home.query(app.settings).with(Kind.LIVE))
            val id = item?.let { i -> if (i.id in all) i.id else app.db.versions(i.id).firstOrNull { it in all } }
            app.ui {
                if (item == null) Toast.makeText(app, "Nie ma już tego kanału na liście", Toast.LENGTH_LONG).show()
                else {
                    // Two players would share one queue.
                    player?.leave()
                    if (id != null) PlayQueue.live(all, all.indexOf(id)) else PlayQueue.live(longArrayOf(item.id), 0)
                    app.startActivity(Intent(app, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                close(); check()
            }
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class Card(c: Context, private val r: Reminder) : FrameLayout(c) {
        private val since = SystemClock.uptimeMillis()
        /** Keys pressed on this card; anything else belongs to what was under it. */
        private val pressed = HashSet<Int>()
        private val start = c.button("Włącz") { play(r) }

        init {
            background = c.box(PANEL, 9, 1, CARD)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            addView(c.column().apply {
                addView(c.label(Reminding.words(r, System.currentTimeMillis()), 13f, ACCENT, bold = true))
                addView(c.label(r.title, 18f, lines = 2, bold = true), params(MATCH, WRAP, top = dp(2)))
                addView(c.label("${Airings.hour(r.start)}–${Airings.hour(r.stop)}  ·  ${r.channel}", 13f, DIM), params(MATCH, WRAP, top = dp(2), bottom = dp(12)))
                addView(c.row().apply { addView(start, params(WRAP, WRAP, right = dp(8))); addView(c.button("Zamknij") { dismiss(r) }) })
            })
            post { start.requestFocus() }
        }

        private fun dp(v: Int) = context.dp(v)

        /** The card comes unannounced, so a press meant for something else must not choose anything. */
        override fun dispatchKeyEvent(e: KeyEvent): Boolean {
            if (e.action == KeyEvent.ACTION_DOWN) {
                if (e.repeatCount == 0) { if (SystemClock.uptimeMillis() - since < CALM) return true; pressed += e.keyCode }
                if (e.keyCode !in pressed) return true
            } else if (!pressed.remove(e.keyCode)) return true
            if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) dismiss(r); return true }
            return super.dispatchKeyEvent(e)
        }
    }

    companion object {
        const val STAYS = 60_000L
        const val CALM = 1_000L
        /** Between two of our screens there is a moment without any. */
        private const val MOVE = 700L
    }
}

/** The system permission to draw over other apps. */
object Overlay {
    fun allowed(c: Context) = Settings.canDrawOverlays(c)

    /** After the first reminder, once. */
    fun explain(a: Activity) {
        if (allowed(a) || a.app.reminders.explained || a.isFinishing) return
        a.app.reminders.explained = true
        AlertDialog.Builder(a).setTitle("Przypominać także w innych aplikacjach?")
            .setMessage("Android wymaga na to zgody. Bez niej przypomnienie zobaczysz tylko w Szybkiej TV. Zgodę można też dać później, w Ustawieniach pod „Przypomnienia”.")
            .setPositiveButton("Otwórz ustawienia") { _, _ -> open(a) }.setNegativeButton("Nie teraz", null).show()
    }

    /** Some boxes have no such screen, and then only a computer can give the permission. */
    fun open(a: Activity) {
        val uri = Uri.parse("package:${a.packageName}")
        for (i in listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri), Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)))
            try { return a.startActivity(i) } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
        AlertDialog.Builder(a).setTitle("Ten telewizor nie ma takiego ustawienia")
            .setMessage("Zgodę można dać z komputera, przez adb:\n\nadb shell appops set ${a.packageName} SYSTEM_ALERT_WINDOW allow").setPositiveButton("Zamknij", null).show()
    }
}
