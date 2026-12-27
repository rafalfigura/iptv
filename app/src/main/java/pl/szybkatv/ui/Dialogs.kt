package pl.szybkatv.ui

import android.view.KeyEvent
import android.app.Activity
import android.app.AlertDialog
import pl.szybkatv.core.Quality
import pl.szybkatv.core.Regions

/** A menu opened by holding OK: releasing and repeats of the same press select nothing in it. */
fun android.app.Dialog.ignoreHeldOk() {
    var fresh = false
    setOnKeyListener { _, code, e ->
        if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER && code != KeyEvent.KEYCODE_BUTTON_A) return@setOnKeyListener false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) fresh = true
        !fresh
    }
}

/** Questions shared by the home screen and settings. */
object Dialogs {
    val QUALITY = arrayOf("każda", "od SD", "od HD", "od FHD", "tylko ${Quality.label(4)}")
    val SORT = arrayOf("Jak na liście", "Alfabetycznie", "Najnowsze", "Ocena")

    fun languages(set: Set<String>) = when (set.size) {
        0 -> "wszystkie"
        1, 2, 3 -> set.joinToString(", ") { it.ifEmpty { "?" } }
        else -> "${set.size} wybrane"
    }

    /** Code and name with the number of items; selected ones at the top, so that they need not be searched for. */
    fun languageList(found: List<Pair<String, Int>>, chosen: Set<String>) = found.filter { it.first.isNotEmpty() && it.first != "MULTI" }
        .sortedByDescending { it.first in chosen }.map { it.first to "${Regions.label(it.first)}  (${it.second})" }

    private var open: AlertDialog? = null

    fun chooseLanguages(a: Activity, done: () -> Unit) {
        val app = a.app
        app.read {
            val found = app.db.regions()
            app.ui {
                if (found.isEmpty() || a.isFinishing || open?.isShowing == true) return@ui
                val chosen = app.settings.regions
                val list = languageList(found, chosen)
                val on = BooleanArray(list.size) { list[it].first in chosen }
                fun save(set: Set<String>) { app.settings.regions = set; app.changed(); done() }
                open = AlertDialog.Builder(a).setTitle("Które języki pokazywać?")
                    .setMultiChoiceItems(list.map { it.second }.toTypedArray(), on) { _, i, v -> on[i] = v }
                    .setPositiveButton("Pokaż wybrane") { _, _ -> save(list.filterIndexed { i, _ -> on[i] }.map { it.first }.toSet()) }
                    .setNeutralButton("Wszystkie") { _, _ -> save(emptySet()) }
                    .show()
            }
        }
    }

    /** A text of any length: up and down scroll it, and nothing is cut. The title goes into the text, because the system cuts long titles. */
    fun long(a: Activity, title: String, text: String): AlertDialog {
        val scroll = android.widget.ScrollView(a).apply {
            isFocusable = true
            isScrollbarFadingEnabled = false
            addView(a.column().apply {
                setPadding(a.dp(24), a.dp(18), a.dp(24), a.dp(12))
                addView(a.label(title, 18f, bold = true, lines = 0), params(MATCH, WRAP, bottom = a.dp(10)))
                addView(a.label(text, 14f, lines = 0), params(MATCH, WRAP))
            })
        }
        return AlertDialog.Builder(a).setView(scroll).setPositiveButton("Zamknij", null).show().also {
            it.window?.setLayout(a.resources.displayMetrics.widthPixels * 85 / 100, WRAP)
            scroll.requestFocus()
        }
    }

    fun pick(a: Activity, title: String, options: Array<String>, current: Int, done: (Int) -> Unit) {
        AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(options, current) { d, i -> d.dismiss(); done(i) }.show()
    }
}
