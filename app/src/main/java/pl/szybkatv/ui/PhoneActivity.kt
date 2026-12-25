package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import pl.szybkatv.data.HomeNet
import pl.szybkatv.data.PhoneServer

/** Settings from the phone: a QR code, an address and six digits. The server lives only while this screen is on top. */
class PhoneActivity : Activity(), PhonePage.Tv {
    private val handler = Handler(Looper.getMainLooper())
    var server: PhoneServer? = null
        private set
    /** Replaced in tests. */
    var home: () -> HomeNet? = HomeNet::find
    private var question: AlertDialog? = null
    private var since = 0L
    private var drawn = ""
    private lateinit var qr: ImageView
    private lateinit var address: TextView
    private lateinit var code: TextView
    private lateinit var state: TextView
    private lateinit var last: TextView
    private lateinit var hint: TextView

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        qr = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = "Kod QR" }
        address = label("", 20f, bold = true); code = label("", 34f, ACCENT, bold = true)
        state = label("", 16f, bold = true, lines = 2); last = label("", 14f, DIM, lines = 2); hint = label("", 14f, WAIT, lines = 4)
        val again = button("Nowy kod") { begin() }
        setContentView(row().apply {
            setBackgroundColor(BG); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(48), dp(24), dp(48), dp(24))
            addView(qr, params(dp(300), dp(300), right = dp(40)))
            addView(column().apply {
                addView(label("Ustawienia z telefonu", 24f, bold = true), params(MATCH, WRAP, bottom = dp(10)))
                addView(label("Zeskanuj kod telefonem w tej samej sieci Wi-Fi. Możesz też wpisać adres w przeglądarce i podać cyfry:", 14f, DIM, lines = 3), params(MATCH, WRAP, bottom = dp(10)))
                addView(address, params(MATCH, WRAP)); addView(code, params(MATCH, WRAP, bottom = dp(10)))
                addView(state, params(MATCH, WRAP)); addView(last, params(MATCH, WRAP, top = dp(4))); addView(hint, params(MATCH, WRAP, top = dp(6)))
                addView(row().apply { addView(again, params(WRAP, WRAP, right = dp(8))); addView(button("Gotowe") { finish() }) }, params(MATCH, WRAP, top = dp(16)))
                addView(label("Działa tylko przy otwartym tym ekranie i tylko w sieci domowej. Hasła i klucza nie da się z telefonu odczytać, można je tylko nadpisać.", 12f, DIM, lines = 3), params(MATCH, WRAP, top = dp(12)))
            }, params(0, WRAP, 1f))
        })
        again.requestFocus()
    }

    override fun onResume() { super.onResume(); app.onUpdate = null; begin(); Install.resumed(this) }
    override fun onPause() { end(); super.onPause() }

    private fun begin() {
        end()
        connect()
        last.text = ""
        tick.run()
    }

    private var net: HomeNet? = null

    private fun connect() {
        net = home()
        server = try { net?.let { PhoneServer(it, PhonePage(app, this)) } } catch (e: java.io.IOException) { null }
        server?.target = intent.getStringExtra(TARGET)?.takeIf { it.startsWith("/") } ?: "/"
        since = System.currentTimeMillis()
    }

    private fun end() {
        handler.removeCallbacks(tick)
        question?.cancel(); question = null
        server?.stop(); server = null
    }

    private val tick = object : Runnable {
        override fun run() { if (server == null) connect(); server?.tick(); show(); if (server?.stopped != true) handler.postDelayed(this, 1000) }
    }

    private fun show() {
        val s = server
        val waiting = s != null && !s.stopped && !s.joined
        val link = if (waiting) s!!.link else ""
        if (link != drawn) { drawn = link; qr.setImageDrawable(if (link.isEmpty()) null else BitmapDrawable(resources, draw(link)).apply { paint.isFilterBitmap = false }) }
        address.text = if (waiting) s!!.address else ""
        code.text = if (waiting) s!!.code.chunked(3).joinToString(" ") else ""
        state.text = when { s == null && !app.vpn.connected && app.vpn.state != pl.szybkatv.data.Vpn.State.NOT_INSTALLED -> "Strona czeka na sieć. Połącz Surfsharka, a kod wróci sam."
            s == null -> "Telewizor nie jest w sieci domowej"; s.stopped -> "Czas minął albo było za dużo prób. Wybierz „Nowy kod”."; waiting -> "Czekam na telefon"; else -> "Telefon połączony" }
        hint.text = if (waiting && !s!!.seen && net?.let(app.vpn::hides) == true) BLOCKED else if (waiting && !s!!.seen && System.currentTimeMillis() - since > 60_000)
            "Telefon się nie łączy? Sprawdź, czy jest w tym samym Wi-Fi co telewizor. Jeśli to nie pomaga, wpisz dane pilotem; krótki klucz API TMDB ma tylko 32 znaki." else ""
    }

    // ---------- Phone ----------

    override fun ask(q: Ask, yes: () -> Unit, no: () -> Unit): Boolean {
        if (question?.isShowing == true || isFinishing || server == null) return false
        var answered = false
        question = AlertDialog.Builder(this).setTitle(q.title).setMessage(q.text)
            .setPositiveButton(q.yes) { _, _ -> answered = true; yes() }.setNegativeButton("Anuluj") { d, _ -> d.cancel() }
            .setOnDismissListener { if (!answered) no() }.show()
        return true
    }

    override fun changed(text: String) { last.text = "Z telefonu: $text" }
    override fun install() = Install.start(this)

    companion object {
        private const val TARGET = "target"
        const val BLOCKED = "Surfshark odcina teraz telewizor od sieci domowej, więc telefon nie otworzy strony. W Surfsharku wejdź w Ustawienia > Ustawienia VPN, włącz „Odkryj w sieci LAN” (Discover on LAN) i połącz ponownie."

        fun open(a: Activity, target: String = "/") = a.startActivity(Intent(a, PhoneActivity::class.java).putExtra(TARGET, target))

        fun draw(text: String): Bitmap {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
            val k = 8
            val w = m.width * k
            return Bitmap.createBitmap(IntArray(w * w) { if (m.get(it % w / k, it / w / k)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, w, w, Bitmap.Config.RGB_565)
        }
    }
}
