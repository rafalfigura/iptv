package pl.szybkatv.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import pl.szybkatv.core.Tags
import pl.szybkatv.data.Accounts
import pl.szybkatv.data.Draft
import pl.szybkatv.data.Source
import pl.szybkatv.data.Unsaved

/** Adding and editing an account. Data is saved only when the server accepts it. */
class SourcesActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var name: EditText
    private lateinit var tag: EditText
    private lateinit var url: EditText
    private lateinit var user: EditText
    private lateinit var pass: EditText
    private lateinit var agent: EditText
    private lateinit var save: View
    /** The edited account; null when adding. */
    private var old: Source? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // The fields show the password while typing.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val id = intent.getLongExtra(ID, 0)
        status = label("", 14f, ACCENT, lines = 3)
        name = field("Nazwa (dowolna)")
        tag = field("Z nazwy, np. AZJA albo KONT1").apply {
            filters = arrayOf(android.text.InputFilter { s, a, b, d, x, y -> if (Tags.length(d.substring(0, x) + s.substring(a, b) + d.substring(y)) > Tags.MAX) "" else null })
        }
        url = field("Adres serwera lub link do listy", InputType.TYPE_TEXT_VARIATION_URI)
        user = field("Login (jeśli dostawca go podał)")
        pass = field("Hasło (jeśli dostawca je podał)", InputType.TYPE_TEXT_VARIATION_PASSWORD, secret = true)
        agent = field("User-Agent (tylko gdy dostawca wymaga)")
        save = button("Zapisz i wczytaj") { submit() }
        setContentView(column().apply {
            setBackgroundColor(BG)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(36), dp(24), dp(36), dp(12))
            addView(ScrollView(context).apply {
                isFocusable = false; isVerticalScrollBarEnabled = false
                addView(column().apply {
                    addView(label(if (id == 0L) "Dodaj konto" else "Edytuj konto", 22f, bold = true), params(MATCH, WRAP, bottom = dp(12)))
                    for ((text, f) in listOf("Nazwa" to name, "Skrót (do ${Tags.MAX} znaków), widoczny na kafelkach przy kilku kontach" to this@SourcesActivity.tag, "Adres serwera" to url, "Login" to user, "Hasło" to pass, "User-Agent" to agent)) {
                        addView(label(text, 11f, DIM), params(MATCH, WRAP, bottom = dp(2)))
                        addView(f, params(MATCH, WRAP, bottom = dp(8)))
                    }
                    addView(row().apply {
                        addView(save, params(WRAP, WRAP, right = dp(8)))
                        addView(button("Wpisz z telefonu") { PhoneActivity.open(this@SourcesActivity, "/account?id=$id"); finish() }, params(WRAP, WRAP, right = dp(8)))
                        addView(button("Anuluj") { app.unsaved.remove(id); finish() }, params(WRAP, WRAP))
                    }, params(MATCH, WRAP, top = dp(4)))
                    addView(status, params(MATCH, WRAP, top = dp(8)))
                })
            }, params(dp(520), MATCH))
        })
        fun fill(u: Unsaved) = u.draft.let { d ->
            name.setText(d.name); tag.setText(d.tag); url.setText(d.url); user.setText(d.user); pass.setText(d.pass); agent.setText(d.agent)
            status.text = "Konto nie zostało zapisane. ${u.reason}"
        }
        if (id == 0L) { app.unsaved[0]?.let(::fill); if (app.unsaved[0] == null) url.requestFocus() else save.requestFocus() } else app.read {
            val s = app.db.source(id)
            app.ui {
                if (s == null) return@ui finish()
                old = s
                name.setText(s.name); tag.setText(app.settings.tag(s.id)); url.setText(s.url); user.setText(s.user); pass.setText(s.pass); agent.setText(s.userAgent)
                app.unsaved[id]?.let(::fill)
                name.requestFocus()
            }
        }
    }

    private fun field(hintText: String, variation: Int = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, secret: Boolean = false) = EditText(this).apply {
        val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        hint = hintText
        setHintTextColor(DIM); setTextColor(TEXT)
        textSize = 14f
        isSingleLine = true
        inputType = plain or variation
        // Password fields get a monospace font from the system.
        typeface = android.graphics.Typeface.DEFAULT
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = box(CARD)
        setOnFocusChangeListener { v, on ->
            v.background = box(CARD, stroke = if (on) 2 else 0)
            // The password is visible only while typing.
            if (secret) { inputType = plain or if (on) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else variation; typeface = android.graphics.Typeface.DEFAULT; setSelection(text.length) }
        }
    }

    private fun submit() {
        val d = Draft(name.text.toString(), url.text.toString(), user.text.toString(), pass.text.toString(), agent.text.toString(), tag.text.toString())
        d.missing().let { if (it.isNotEmpty()) { status.text = it; return } }
        status.text = "Zapisuję…"
        save.isEnabled = false
        Accounts.save(app, old, d) { error -> if (error.isEmpty()) finish() else { status.text = error; save.isEnabled = true } }
    }

    companion object {
        private const val ID = "id"
        fun edit(a: Activity, id: Long) = a.startActivity(Intent(a, SourcesActivity::class.java).putExtra(ID, id))
    }
}
