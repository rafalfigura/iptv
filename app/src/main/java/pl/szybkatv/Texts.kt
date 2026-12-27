package pl.szybkatv

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale

/**
 * Texts of the app in one language, also outside screens: in errors, on the phone page and in the launcher rows.
 * English is in values, Polish in values-pl.
 */
object Texts {
    val LANGUAGES = listOf("pl", "en")

    @Volatile private var words: Resources? = null
    /** Also for dates, numbers and names of countries. */
    @Volatile var locale: Locale = Locale("pl")
        private set
    /** Grows with every change of the language, so that screens know they need to be built again. */
    @Volatile var version = 0
        private set

    /** [chosen] is a code from [LANGUAGES] or empty: the first of the system's languages that the app knows, otherwise English. True when the language has changed. */
    fun start(context: Context, chosen: String): Boolean {
        val now = context.resources.configuration
        val code = chosen.takeIf { it in LANGUAGES } ?: system(now).firstOrNull { it in LANGUAGES } ?: "en"
        val changed = words != null && locale.language != code
        val to = Locale(code)
        words = context.createConfigurationContext(Configuration(now).apply { setLocale(to) }).resources
        locale = to
        if (changed) version++
        return changed
    }

    @Suppress("DEPRECATION")
    private fun system(c: Configuration): List<String> =
        if (android.os.Build.VERSION.SDK_INT >= 24) c.locales.let { l -> List(l.size()) { l[it].language } } else listOf(c.locale.language)

    fun text(id: Int, args: Array<out Any?>): String = words?.run { if (args.isEmpty()) getString(id) else String.format(locale, getString(id), *args) }.orEmpty()
    fun text(id: Int, n: Int, args: Array<out Any?>): String = words?.run { String.format(locale, getQuantityString(id, n), *args) }.orEmpty()
}

fun tr(@StringRes id: Int, vararg args: Any?): String = Texts.text(id, args)
/** [n] chooses the form; it has to be repeated in [args] to be shown. */
fun trn(@PluralsRes id: Int, n: Int, vararg args: Any?): String = Texts.text(id, n, args)
