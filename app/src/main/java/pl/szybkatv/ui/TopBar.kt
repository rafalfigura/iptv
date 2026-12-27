package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import pl.szybkatv.core.Kind
import pl.szybkatv.data.Query
import pl.szybkatv.R
import pl.szybkatv.tr

private const val HEIGHT = 40

private fun Activity.chip() = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_activated), focusBox(TEXT, 7))
    addState(intArrayOf(android.R.attr.state_focused), focusBox(CARD, 7))
    addState(intArrayOf(android.R.attr.state_activated), android.graphics.drawable.InsetDrawable(box(TEXT, 7), dp(4)))
    addState(intArrayOf(), box(0))
}
private val ON_CHIP = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_activated), intArrayOf()), intArrayOf(BG, TEXT))

/**
 * Type selection: "Everything" and three icons. [hint] shows the name of the icon that has focus,
 * and on an already selected type also what OK does there ([again]).
 */
@SuppressLint("ViewConstructor")
class TypeSwitch(activity: Activity, private val hint: TextView, private val again: String = tr(R.string.ok_categories), private val choose: (Int) -> Unit) : LinearLayout(activity) {
    private val views = ArrayList<Pair<Int, View>>()

    init {
        orientation = HORIZONTAL
        background = activity.box(PANEL)
        add(activity.label(tr(R.string.everything), 13f, bold = true).apply { gravity = Gravity.CENTER; setTextColor(ON_CHIP) }, Query.ANY, "", activity.dp(84))
        for ((k, icon, name) in listOf(Triple(Kind.LIVE, R.drawable.ic_tv, "TV"), Triple(Kind.MOVIE, R.drawable.ic_film, tr(R.string.movies)), Triple(Kind.SERIES, R.drawable.ic_series, tr(R.string.series_many))))
            add(ImageView(activity).apply { setImageResource(icon); imageTintList = ON_CHIP; scaleType = ImageView.ScaleType.CENTER }, k, name, activity.dp(46))
    }

    val selected: View get() = views.first { it.second.isActivated || it.second.isSelected }.second

    private fun add(v: View, kind: Int, name: String, width: Int) {
        v.isFocusable = true
        v.background = (context as Activity).chip()
        v.contentDescription = name.ifEmpty { tr(R.string.everything) }
        v.tag = name
        v.setOnClickListener { choose(kind) }
        v.setOnFocusChangeListener { _, on -> showHint(v, on) }
        views += kind to v
        addView(v, params(width, MATCH))
    }

    private fun showHint(v: View, on: Boolean) {
        val name = if (!on) "" else listOf(v.tag as String, if (v.isActivated) again else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
        hint.text = name
        hint.visible(name.isNotEmpty())
        if (name.isEmpty()) return
        val at = IntArray(2); v.getLocationInWindow(at)
        hint.measure(0, 0)
        hint.translationX = at[0] + (v.width - hint.measuredWidth) / 2f
        hint.translationY = (at[1] + v.height).toFloat()
    }

    fun select(kind: Int) {
        views.forEach { (k, v) -> v.isActivated = k == kind }
        views.firstOrNull { it.second.isFocused }?.let { showHint(it.second, true) }
    }
}

/** A bar across the screen: down and up lead where the screen says and not to the geometrically nearest view. */
open class Strip(context: Context) : LinearLayout(context) {
    var below: () -> View? = { null }
    var above: () -> View? = { null }
    override fun focusSearch(focused: View, direction: Int): View? = when (direction) {
        View.FOCUS_DOWN -> below() ?: focused
        View.FOCUS_UP -> above() ?: focused
        else -> super.focusSearch(focused, direction)
    }
}

/** A status dot; the description appears only when there is a problem. */
@SuppressLint("ViewConstructor")
class Dot(activity: Activity, private val title: String, onClick: () -> Unit) : LinearLayout(activity) {
    private val dot = View(activity)
    private val text = activity.label(title, 12f)

    init {
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        background = activity.chip()
        setPadding(activity.dp(10), 0, activity.dp(10), 0)
        addView(dot, params(activity.dp(9), activity.dp(9), right = activity.dp(6)))
        addView(text)
        setOnClickListener { onClick() }
    }

    /** [name] replaces the title when everything works. */
    fun show(color: Int, problem: String, name: String = title) {
        dot.background = context.box(color, radius = 5)
        text.text = if (problem.isEmpty()) name else "$title: $problem"
        contentDescription = "$title: ${problem.ifEmpty { if (name == title) tr(R.string.works) else name }}"
    }
}

@SuppressLint("ViewConstructor")
class TopBar(activity: Activity, hint: TextView, menuClick: () -> Unit, choose: (Int) -> Unit, vpnClick: () -> Unit, iptvClick: () -> Unit, updateClick: () -> Unit, settings: () -> Unit) : Strip(activity) {
    val search = EditText(activity).apply {
        setHint(tr(R.string.search_hint))
        setHintTextColor(DIM); setTextColor(TEXT)
        textSize = 14f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        // Background before padding, because its frame has its own and would overwrite it.
        background = activity.tileBox(CARD)
        setPadding(activity.dp(16), 0, activity.dp(16), 0)
    }
    val types = TypeSwitch(activity, hint, choose = choose)
    val vpn = Dot(activity, "Surfshark", vpnClick)
    /** Visible only when an account has a problem. */
    val iptv = Dot(activity, "IPTV", iptvClick).apply { visible(false) }
    /** Visible only when the new version has already been downloaded. */
    val update = Dot(activity, tr(R.string.new_version), updateClick).apply { show(ACCENT, ""); contentDescription = tr(R.string.install_new); visible(false) }
    /** Opens the side menu with the names of the rows. */
    val menu = icon(activity, R.drawable.ic_menu, tr(R.string.menu), menuClick)
    private val gear = icon(activity, R.drawable.ic_gear, tr(R.string.settings), settings)

    private fun icon(activity: Activity, picture: Int, name: String, onClick: () -> Unit) = ImageView(activity).apply {
        setImageResource(picture); imageTintList = ON_CHIP; scaleType = ImageView.ScaleType.CENTER
        isFocusable = true; background = activity.chip(); contentDescription = name
        setOnClickListener { onClick() }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        val h = activity.dp(HEIGHT)
        addView(menu, params(h, h, right = activity.dp(4)))
        addView(search, params(0, h, 1f, right = activity.dp(8)))
        addView(types, params(WRAP, h, right = activity.dp(6)))
        addView(vpn, params(WRAP, h)); addView(iptv, params(WRAP, h)); addView(update, params(WRAP, h))
        addView(TextClock(activity).apply { format24Hour = "HH:mm"; format12Hour = "HH:mm"; textSize = 15f; setTextColor(TEXT) }, params(WRAP, WRAP, left = activity.dp(8), right = activity.dp(4)))
        addView(gear, params(h, h))
    }

    /** The bar wraps around: left from the menu is the gear, right from the gear is the menu. */
    override fun focusSearch(focused: View, direction: Int): View? = when {
        direction == View.FOCUS_LEFT && focused === search -> menu
        direction == View.FOCUS_LEFT && focused === menu -> gear
        direction == View.FOCUS_RIGHT && focused === gear -> menu
        else -> super.focusSearch(focused, direction)
    }
}
