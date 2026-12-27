package pl.szybkatv.ui

import pl.szybkatv.App
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Tags
import pl.szybkatv.data.Accounts
import pl.szybkatv.data.Category
import pl.szybkatv.data.Config
import pl.szybkatv.data.Draft
import pl.szybkatv.data.Errors
import pl.szybkatv.data.PhoneServer
import pl.szybkatv.data.Query
import pl.szybkatv.data.RowEdit
import pl.szybkatv.data.Source
import pl.szybkatv.data.Unsaved
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr
import pl.szybkatv.trn
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * The page on the phone: the same sections and items as on the TV. Never sends back stored passwords, logins or addresses.
 * Data that could not be saved comes back to the form, except for the password and links that may contain one.
 */
class PhonePage(private val app: App, private val tv: Tv) : PhoneServer.Site {
    /** The TV screen; called on the main thread. */
    interface Tv {
        /** Asks on the TV; false when another question is already waiting there. */
        fun ask(q: Ask, yes: () -> Unit, no: () -> Unit): Boolean
        fun changed(text: String)
        fun install()
    }

    private val options = Options(app)
    private var read = 0L
    private var version = -1
    @Volatile private var notice = ""
    @Volatile private var noticed = 0L
    /** Waits for an answer on the TV. */
    @Volatile private var waits = ""

    private fun say(text: String) { notice = text; noticed = System.currentTimeMillis() }

    /** Settings and screens live on the main thread. */
    private fun <T> main(block: () -> T): T { val f = FutureTask(block); app.ui { f.run() }; return f.get(8, TimeUnit.SECONDS) }

    /** Waits for the database write, so that the refreshed page already shows the new state. */
    private fun write(block: () -> Unit) {
        val f = FutureTask({ block() }, true)
        app.write { f.run() }
        try { f.get(4, TimeUnit.SECONDS); main { app.changed() } } catch (e: java.util.concurrent.TimeoutException) { say(tr(R.string.saves_after_refresh)); app.write { app.ui { app.changed() } } }
    }

    @Synchronized private fun load(force: Boolean = false) {
        if (!force && version == app.dataVersion && System.currentTimeMillis() - read < 10_000) return
        version = app.dataVersion; read = System.currentTimeMillis()
        options.facts = options.read()
    }

    // ---------- Actions ----------

    override fun post(path: String, form: Map<String, List<String>>): String? {
        val f = form.mapValues { it.value.first() }
        when (path) {
            "/set" -> set(f["id"].orEmpty(), form)
            "/rows" -> rows(f)
            "/category" -> category(f)
            "/config" -> config(f)
            "/errors" -> if (f["do"] == "clear") { app.errors.clear(); say(tr(R.string.history_cleared)); main { tv.changed(tr(R.string.errors_cleared)) } }
            "/account" -> if (!account(f)) return "/account?id=${number(f["id"])}"
            else -> return null
        }
        load(force = true)
        return f["b"]?.takeIf { BACK.matches(it) } ?: "/"
    }

    private fun set(id: String, form: Map<String, List<String>>) {
        load()
        val o = main { options.find(id) }?.takeIf { it.id.isNotEmpty() && !it.tvOnly && it.type in SETTABLE } ?: return say(tr(R.string.no_such_setting))
        val v = form["v"].orEmpty()
        val value = when (o.type) {
            Option.Type.SWITCH -> if ("1" in v) "1" else "0"
            Option.Type.MULTI -> main { o.choices() }.map { it.first }.filter { it in v }.joinToString(",")
            Option.Type.TEXT, Option.Type.SECRET -> if ("clear" in form) "" else v.firstOrNull().orEmpty().ifBlank { return say(tr(R.string.nothing_typed)) }
            else -> v.firstOrNull().orEmpty()
        }
        val q = o.ask?.invoke() ?: return main { apply(o, value) }
        confirm(q) { if (o.id == Options.INSTALL) tv.install() else apply(o, value) }
    }

    private fun apply(o: Option, value: String) {
        val text = o.set(value)
        say(text.ifEmpty { if (o.type == Option.Type.BUTTON || o.type == Option.Type.ACTION) tr(R.string.done_it) else tr(R.string.saved_cap) })
        // On the TV only the name and the choice, never the typed text.
        tv.changed(o.name + if (o.type == Option.Type.SWITCH || o.type == Option.Type.CHOICE || o.type == Option.Type.MULTI) ": ${o.value()}" else "")
    }

    private fun confirm(q: Ask, no: () -> Unit = {}, yes: () -> Unit) = main {
        if (tv.ask(q, { waits = ""; yes() }, { waits = ""; no(); say(tr(R.string.cancelled_on_tv)) })) { waits = tr(R.string.confirm_on_tv, q.title); notice = "" }
        else say(tr(R.string.answer_first))
    }

    /** false: something is missing, so the form stays on screen. */
    private fun account(f: Map<String, String>): Boolean {
        val id = number(f["id"])
        val was = if (id == 0L) null else app.db.source(id) ?: run { say(tr(R.string.account_gone)); return true }
        if (f["do"] == "clear") { app.unsaved.remove(id); say(tr(R.string.cleared)); return false }
        val u = app.unsaved[id]?.draft
        fun kept(name: String, old: String?) = f[name].orEmpty().trim().ifEmpty { old.orEmpty() }
        val user = kept("user", was?.user)
        // The form does not show these two, so an empty field means the remembered value; a password makes no sense without a login.
        val url = kept("url", u?.url?.takeIf(::secret) ?: was?.url)
        val pass = kept("pass", if (user.isEmpty()) "" else u?.pass?.ifEmpty { null } ?: was?.pass)
        val d = Draft(kept("name", was?.name), url, user, pass, kept("agent", was?.userAgent), kept("tag", was?.let { app.settings.tag(it.id) }))
        fun hold(reason: String) { app.unsaved[id] = Unsaved(d, reason) }
        d.missing().let { if (it.isNotEmpty()) { hold(it); say(it); return false } }
        hold(tr(R.string.waits_confirm))
        confirm(Ask(if (was == null) tr(R.string.phone_add_ask) else tr(R.string.phone_edit_ask), tr(R.string.phone_save_note), tr(R.string.save)), no = { hold(tr(R.string.save_cancelled)) }) {
            Accounts.save(app, was, d) { error -> waits = ""; val text = error.ifEmpty { if (app.vpn.connected) tr(R.string.saved_loading) else tr(R.string.saved_waiting) }; say(text); tv.changed(text) }
        }
        return true
    }

    // ---------- Configuration file ----------

    /** A file that waits for choosing the accounts its hidden categories go to. */
    @Volatile private var pending: Config? = null

    override fun download(path: String) = if (path == "/${Config.NAME}") Config.NAME to Config.text(app) else if (path == "/${Errors.FILE}") Errors.FILE to Errors.text(app.errors.list()) else null

    override fun full(path: String): String { say(FULL); return path }

    private fun config(f: Map<String, String>) {
        if (f["do"] == "cancel") { pending = null; return }
        if (f["do"] == "undo") return if (!Config.canUndo(app)) say(tr(R.string.undo_nothing)) else
            confirm(Ask(tr(R.string.undo_ask), tr(R.string.undo_note), tr(R.string.undo))) { store(tr(R.string.undone)) { Config.undo(app) } }
        val old = pending
        val c = if (f["do"] == "pick") old ?: return else try { Config.parse(f["v"].orEmpty().ifBlank { return say(tr(R.string.choose_file)) }) } catch (e: Config.Bad) { return say(tr(R.string.nothing_changed, e.message).replace("..", ".")) } catch (e: OutOfMemoryError) { return say(FULL) }
        var targets = c.match(app)
        if (f["do"] == "pick") {
            val here = app.db.sources().map { it.id }
            targets = targets.mapIndexed { n, t -> t ?: number(f["p$n"]).takeIf { it in here } }
            if (targets.filterNotNull().let { it.size != it.distinct().size }) return say(tr(R.string.account_once))
        } else if (unsure(c, targets).isNotEmpty()) { pending = c; return say(tr(R.string.choose_accounts)) }
        pending = null
        val text = c.summary(app, targets).ifEmpty { return say(tr(R.string.config_same)) }
        confirm(Ask(tr(R.string.config_ask), text, tr(R.string.load))) { store(tr(R.string.config_loaded)) { c.apply(app, targets) } }
    }

    /** Groups for which no account is certain and which have something to say. */
    private fun unsure(c: Config, targets: List<Long?>) = c.groups.indices.filter { targets[it] == null && (c.groups[it].hidden.isNotEmpty() || c.groups[it].strict) }

    private fun store(done: String, act: () -> Unit) {
        waits = tr(R.string.config_saving)
        app.write {
            val text = try { act(); done } catch (e: OutOfMemoryError) { FULL } catch (e: Exception) { tr(R.string.config_failed) }
            app.ui { waits = ""; app.changed(); say(text); tv.changed(text) }
        }
    }

    private fun configPage(f: Form): String {
        // Without the form the page may refresh by itself and show the result; with it never, because that would take away a file being chosen.
        if (waits.isNotEmpty()) return "<p class=note>${esc(tr(R.string.config_wait))}</p>"
        return "<div data-still></div>" + configForm(f)
    }

    private fun configForm(f: Form): String {
        val c = pending
        if (c != null) {
            val targets = c.match(app); val all = app.db.sources()
            return "<p class=note>${esc(tr(R.string.config_unsure))}</p>${if (all.isEmpty()) "<p class=note>${esc(tr(R.string.config_no_account))}</p>" else ""}${f.open("/config", "class=card", "do" to "pick")}" + unsure(c, targets).joinToString("") { n ->
                val g = c.groups[n]
                "<label>${esc(trn(R.plurals.hidden_categories_n, g.hidden.size, g.hidden.size, g.hidden.take(3).joinToString(", ") { it.substringAfter(':') }))}<select name=p$n><option value=0>${esc(tr(R.string.config_skip))}</option>${all.filter { it.id !in targets }.joinToString("") { "<option value=${it.id}>${esc(it.name)}</option>" }}</select></label>"
            } + "<button>${esc(tr(R.string.next))}</button></form>${f.open("/config", "", "do" to "cancel")}<button class=row>${esc(tr(R.string.cancel))}</button></form>"
        }
        return "$SAVE<p class=note>${esc(tr(R.string.config_about))}</p>" +
            "<h2>${esc(tr(R.string.load))}</h2>${f.open("/config", "class=card")}<label>${esc(tr(R.string.file))}<input type=file id=file accept=\".json,application/json,text/json,text/plain,application/octet-stream\"></label><label>${esc(tr(R.string.config_paste))}<textarea name=v rows=5 autocomplete=off autocapitalize=none spellcheck=false></textarea></label><button>${esc(tr(R.string.config_load))}</button></form>" +
            "<p class=note>${esc(tr(R.string.config_confirm))}</p>" +
            if (Config.canUndo(app)) "${f.open("/config", "", "do" to "undo")}<button class=row>${esc(tr(R.string.config_undo))}</button></form>" else ""
    }

    private fun errorList(area: Errors.Area?, f: Form): String {
        val all = app.errors.list(area)
        return "<div data-still></div>" + tabs(listOf(Triple("/errors?a=-1", tr(R.string.all_low), area == null)) + Errors.Area.entries.map { Triple("/errors?a=${it.ordinal}", it.label, it == area) }) +
            "<p class=note>${esc(tr(R.string.errors_about, Errors.DAYS, Errors.MAX))}</p>" + (if (all.isEmpty()) "<p class=note>${esc(tr(R.string.errors_none_here))}</p>" else
            "<div class=buttons><button type=button data-copy>${esc(tr(R.string.copy))}</button></div><textarea id=all class=away readonly tabindex=-1 aria-hidden=true>\n${esc(Errors.text(all))}</textarea><a class=row href=/${Errors.FILE} download><span>${esc(tr(R.string.errors_download))}</span></a>" +
            all.joinToString("") { e -> "<details class=card id=e${e.id}><summary><small>${esc(listOf(e.whenText(), e.area.label, e.about()).filter { it.isNotEmpty() }.joinToString("  ·  "))}</small>${esc(e.text)}</summary><pre>${esc(e.more())}</pre></details>" } +
            "${f.open("/errors", "data-ask=\"${esc(tr(R.string.errors_clear_all_ask))}\"", "do" to "clear")}<button class=row>${esc(tr(R.string.history_clear))}</button></form>")
    }

    private fun category(f: Map<String, String>) {
        val kind = kind(f["kind"])
        val all = app.db.allCategories(kind).map { it.first }
        val some = if (f["all"] != null) all else all.filter { "${it.id}" == f["id"] && it.name == f["name"] }
        if (some.isEmpty()) return say(tr(R.string.list_changed))
        val hide = if (f["all"] != null) f["all"] == "hide" else f["v"] != "1"
        write { app.db.setHidden(some.map(Category::id), hide) }
        say(if (hide) tr(R.string.hidden_done) else tr(R.string.shown_done))
        main { tv.changed(tr(R.string.hidden_categories)) }
    }

    private fun rows(f: Map<String, String>) {
        val type = type(f["type"])
        val s = app.settings
        if (f["mode"] != null) { val m = f["mode"]!!.toIntOrNull()?.takeIf { it in OrderActivity.MODES.indices } ?: return; return main { s.setRowMode(type, m); app.changed(); done() } }
        if (f["do"] == "reset") return main { s.resetRows(type); app.changed(); done() }
        val list = RowEdit.list(app, type)
        val at = list.indexOfFirst { it.key == f["key"] }
        if (at < 0) return say(tr(R.string.list_changed))
        val r = list[at]
        val to = when (f["do"]) { "up" -> at - 1; "down" -> at + 1; "top" -> 0; "to" -> (f["v"]?.toIntOrNull() ?: return) - 1; else -> -9 }.let { if (it == -9) -9 else it.coerceIn(0, list.size - 1) }
        when {
            f["do"] == "pin" -> main { RowEdit.pin(app, type, r.key); done() }
            f["do"] == "hide" -> { if (r.category == null) main { RowEdit.hide(app, type, r, !r.hidden) } else write { app.db.setHidden(app.db.categoryIds(r.category.kind, r.category.raw), !r.hidden) }; main { done() } }
            to >= 0 && to != at -> main { RowEdit.save(app, type, list.map { it.key }.toMutableList().apply { add(to, removeAt(at)) }, r.key == pl.szybkatv.core.RowOrder.WATCH); done() }
        }
    }

    private fun done() { say(tr(R.string.saved_cap)); tv.changed(tr(R.string.home_rows)) }

    // ---------- Pages ----------

    override fun get(path: String, query: Map<String, String>, token: String): String? {
        load()
        val s = (query["s"]?.toIntOrNull() ?: 0).coerceIn(0, Options.SECTIONS.size - 1)
        return when (path) {
            "/" -> { val back = "/?s=$s"; main { options.resolve { }; page(Options.SECTIONS[s], s, options.section(s).filter { !it.tvOnly }.joinToString("") { draw(it, Form(token, back)) }) } }
            "/account" -> { val id = number(query["id"]); val was = if (id == 0L) null else app.db.source(id); page(if (was == null) tr(R.string.add_account) else tr(R.string.edit_account), 0, accountForm(id, was, Form(token, "/?s=0"))) }
            "/rows" -> type(query["type"]).let { t -> val list = RowEdit.list(app, t); main { page(tr(R.string.arrange_rows), Options.HOME, rowList(t, list, Form(token, "/rows?type=$t"))) } }
            "/categories" -> kind(query["kind"]).let { k -> page(tr(R.string.hidden_categories), Options.HOME, categoryList(k, app.db.allCategories(k), Form(token, "/categories?kind=$k"))) }
            "/errors" -> { val n = query["a"]?.toIntOrNull() ?: -1; page(tr(R.string.error_history), Options.ABOUT, errorList(Errors.Area.entries.getOrNull(n), Form(token, "/errors?a=$n"))) }
            "/config" -> page(tr(R.string.configuration), Options.ABOUT, configPage(Form(token, "/config")))
            else -> null
        }
    }

    /** Start of a form: a token against forgery and the return to the same page. */
    private class Form(val token: String, val back: String) {
        fun open(action: String, attr: String = "", vararg hidden: Pair<String, String>) = "<form method=post action=$action $attr>" +
            (listOf("t" to token, "b" to back) + hidden).joinToString("") { (n, v) -> "<input type=hidden name=$n value=\"${esc(v)}\">" }
    }

    private fun draw(o: Option, f: Form): String {
        fun open(attr: String = "") = f.open("/set", attr, "id" to o.id)
        val name = "<span>${esc(o.name)}</span>"
        val value = o.phone().let { if (it.isEmpty()) "" else "<em>${esc(it)}</em>" }
        return when (o.type) {
            Option.Type.HEAD -> "<h2>${esc(o.name)}</h2>"
            Option.Type.NOTE -> "<p class=note>${esc(o.name)}</p>"
            Option.Type.INFO, Option.Type.PASSWORD -> "<div class=info>$name$value</div>"
            Option.Type.SWITCH -> "${open("data-auto")}<label class=row>$name$value<input class=switch type=checkbox name=v value=1${if ("1" in o.chosen()) " checked" else ""}></label></form>"
            Option.Type.CHOICE -> "${open("data-auto")}<label class=row>$name<select name=v>${o.choices().joinToString("") { (c, t) -> "<option value=\"${esc(c)}\"${if (c in o.chosen()) " selected" else ""}>${esc(t)}</option>" }}</select></label></form>"
            Option.Type.MULTI -> "<details id=\"${esc(o.id)}\"><summary class=row>$name$value</summary>${open()}" + o.choices().joinToString("") { (c, t) -> "<label class=row><span>${esc(t)}</span><input class=switch type=checkbox name=v value=\"${esc(c)}\"${if (c in o.chosen()) " checked" else ""}></label>" } +
                "<p class=note>${esc(tr(R.string.languages_note))}</p><button>${esc(tr(R.string.save))}</button></form></details>"
            Option.Type.TEXT, Option.Type.SECRET -> "${open("id=\"${esc(o.id)}\" class=card")}<label><div class=info>$name$value</div>${input("v", tr(R.string.paste_here))}</label><div class=buttons><button>${esc(tr(R.string.save))}</button><button name=clear value=1 data-ask=\"${esc(tr(R.string.remove_ask))}\">${esc(tr(R.string.remove))}</button></div></form>"
            Option.Type.ACTION, Option.Type.BUTTON -> "${open()}<button class=row>$name$value</button></form>"
            Option.Type.LINK -> if (o.id == "config") "<p class=note>${esc(o.name)}</p>$SAVE<a class=row href=/config><span>${esc(tr(R.string.config_load))}</span></a>" else "<a class=row href=\"${when (o.id) { "errors" -> "/errors?a=-1"; "rows" -> "/rows?type=${app.settings.type}"; "categories" -> "/categories?kind=0"; else -> "/account?id=${number(o.id.substringAfter(':'))}" }}\">$name$value</a>"
        }
    }

    private fun input(name: String, hint: String, value: String = "") = "<input name=$name type=text value=\"${esc(value)}\" placeholder=\"${esc(hint)}\" autocomplete=off autocapitalize=none autocorrect=off spellcheck=false maxlength=4000>"

    private fun accountForm(id: Long, was: Source?, f: Form): String {
        val saved = if (was != null) tr(R.string.stored_blank) else ""
        val u = app.unsaved[id]; val d = u?.draft
        val shown = if (d == null) emptyMap() else mapOf("name" to d.name, "tag" to d.tag, "url" to d.url.takeUnless { secret(it) || it == was?.url }.orEmpty(), "user" to d.user.takeUnless { it == was?.user }.orEmpty(), "agent" to d.agent.takeUnless { it == was?.userAgent }.orEmpty())
        fun hint(n: String) = if (d != null && (n == "pass" && d.pass.isNotEmpty() || n == "url" && secret(d.url))) tr(R.string.kept_blank) else saved
        return (if (u == null) "" else "<p class=note>${esc(tr(R.string.account_not_saved_kept, u.reason))}</p>") + f.open("/account", "class=card", "id" to "$id") + listOf("name" to tr(R.string.name_any), "tag" to tr(R.string.tag_phone, Tags.MAX), "url" to tr(R.string.server_or_list), "user" to tr(R.string.login_if), "pass" to tr(R.string.password_if), "agent" to tr(R.string.agent_if))
            .joinToString("") { (n, t) -> "<label>${esc(t)}${input(n, hint(n), shown[n].orEmpty())}</label>" } + "<button>${esc(tr(R.string.save))}</button></form>${if (u == null) "" else "${f.open("/account", "", "id" to "$id", "do" to "clear")}<button class=row>${esc(tr(R.string.clear_typed))}</button></form>"}<p class=note>${esc(tr(R.string.save_confirm))}</p>"
    }

    /** A link with a question mark usually carries the login and password; one with @ may too. */
    private fun secret(url: String) = '?' in url || '@' in url

    private fun rowList(type: Int, list: List<pl.szybkatv.data.Home.Entry>, f: Form): String {
        val pins = app.settings.rowPins(type); val mode = app.settings.rowMode(type)
        fun one(key: String, act: String, text: String, title: String) = "${f.open("/rows", "", "type" to "$type", "key" to key, "do" to act)}<button aria-label=\"${esc(title)}\">$text</button></form>"
        return tabs(OrderActivity.TYPES.map { (k, n) -> Triple("/rows?type=$k", n, k == type) }) +
            "${f.open("/rows", "data-auto", "type" to "$type")}<label class=row><span>${esc(tr(R.string.rows_order))}</span><select name=mode>${OrderActivity.MODES.withIndex().joinToString("") { (n, t) -> "<option value=$n${if (n == mode) " selected" else ""}>${esc(t)}</option>" }}</select></label></form>" +
            list.withIndex().joinToString("") { (n, r) ->
                "<div class=\"card line${if (r.hidden) " off" else ""}\" data-n=\"${esc(r.name.lowercase())}\"><div class=info><span>${esc(if (r.count > 0) "${r.name} (${r.count})" else r.name)}${if (r.key in pins) PIN else ""}</span><em>${if (r.hidden) tr(R.string.hidden_row) else ""}</em></div><div class=buttons>" +
                    "${f.open("/rows", "data-auto", "type" to "$type", "key" to r.key, "do" to "to")}<input type=number inputmode=numeric aria-label=\"${esc(tr(R.string.position))}\" name=v min=1 max=${list.size} value=${n + 1}></form>" +
                    one(r.key, "up", "↑", tr(R.string.higher)) + one(r.key, "down", "↓", tr(R.string.lower)) + one(r.key, "top", "⤒", tr(R.string.to_top)) + one(r.key, "pin", if (r.key in pins) tr(R.string.unpin) else tr(R.string.pin), tr(R.string.pin)) + one(r.key, "hide", if (r.hidden) tr(R.string.show) else tr(R.string.hide), tr(R.string.hide_or_show)) + "</div></div>"
            } + "${f.open("/rows", "data-ask=\"${esc(tr(R.string.order_reset_phone))}\"", "type" to "$type", "do" to "reset")}<button class=row>${esc(tr(R.string.order_reset))}</button></form>"
    }

    private fun categoryList(kind: Int, all: List<Pair<Category, Boolean>>, f: Form): String {
        fun every(act: String, text: String) = "${f.open("/category", "data-ask=\"$text?\"", "kind" to "$kind", "all" to act)}<button>$text</button></form>"
        return tabs(KINDS.map { (k, n) -> Triple("/categories?kind=$k", n, k == kind) }) + "<div class=buttons>${every("hide", tr(R.string.hide_all))}${every("show", tr(R.string.show_all))}</div><p class=note>${esc(tr(R.string.category_on_note))}</p>" +
            all.joinToString("") { (c, hidden) -> "<div data-n=\"${esc(c.name.lowercase())}\">${f.open("/category", "data-auto", "kind" to "$kind", "id" to "${c.id}", "name" to c.name)}<label class=row><span>${esc(c.name)} (${c.count})</span><em>${if (hidden) tr(R.string.hidden_category) else ""}</em><input class=switch type=checkbox name=v value=1${if (hidden) "" else " checked"}></label></form></div>" }
    }

    private fun tabs(all: List<Triple<String, String, Boolean>>) = "<div class=tabs>${all.joinToString("") { (to, name, on) -> "<a href=\"$to\"${if (on) " class=on" else ""}>${esc(name)}</a>" }}</div>"

    private fun page(title: String, section: Int, body: String): String {
        val text = waits.ifEmpty { if (System.currentTimeMillis() - noticed < 8_000) notice else "" }
        return html(title, "<nav>${Options.SECTIONS.withIndex().joinToString("") { (n, t) -> "<a href=\"/?s=$n\"${if (n == section) " class=on" else ""}>${esc(t)}</a>" }}</nav>" +
            (if ("data-n=" in body) "<input id=q type=search placeholder=\"${esc(tr(R.string.search))}\" autocomplete=off>" else "") +
            "<main><h1>${esc(title)}</h1><p id=n role=status${if (waits.isNotEmpty()) " class=wait" else ""}>${esc(text)}</p>$body</main>")
    }

    override fun door(secret: String, message: String) = html(tr(R.string.connect_tv), "<main><h1>Szybka TV</h1><p id=n role=status>${esc(message)}</p>" +
        if (secret.isNotEmpty()) "<form method=post action=/join data-plain id=join><input type=hidden name=k value=\"${esc(secret)}\"><button>${esc(tr(R.string.connect_tv))}</button></form></main>"
        else "<form method=post action=/join data-plain class=card><label>${esc(tr(R.string.code_from_tv))}<input name=code inputmode=numeric maxlength=7 autocomplete=off></label><button>${esc(tr(R.string.connect))}</button></form></main>")

    private fun html(title: String, body: String) = "<!doctype html><html lang=${Texts.locale.language}><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\"><title>${esc(title)}</title><link rel=stylesheet href=/a.css><script src=/a.js defer></script></head><body>$body</body></html>"

    override fun file(path: String) = when (path) { "/a.css" -> "text/css" to CSS; "/a.js" -> "text/javascript" to script(); else -> null }

    private fun number(v: String?) = v?.toLongOrNull() ?: 0L
    private fun kind(v: String?) = v?.toIntOrNull()?.takeIf { k -> KINDS.any { it.first == k } } ?: Kind.LIVE
    private fun type(v: String?) = v?.toIntOrNull()?.takeIf { k -> OrderActivity.TYPES.any { it.first == k } } ?: Query.ANY

    companion object {
        private val FULL get() = tr(R.string.file_too_big_memory)
        private val SAVE get() = "<a class=row href=/${Config.NAME} download><span>${esc(tr(R.string.config_download))}</span></a>"
        private val KINDS get() = listOf(Kind.LIVE to "TV", Kind.MOVIE to tr(R.string.movies), Kind.SERIES to tr(R.string.series_many))
        private val BACK = Regex("/[a-z]*(\\?[a-z]+=-?\\d+)?")
        private val SETTABLE = setOf(Option.Type.SWITCH, Option.Type.CHOICE, Option.Type.MULTI, Option.Type.TEXT, Option.Type.SECRET, Option.Type.ACTION, Option.Type.BUTTON)

        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /** The same pin as on the TV. */
        private val PIN get() = "<svg class=pin viewBox=\"0 0 24 24\" role=img aria-label=\"${esc(tr(R.string.pinned_row))}\"><path fill=currentColor d=\"M7 2h10v2.5h-1.5v6l3.5 4v2H5v-2l3.5-4v-6H7zM11 16h2v6h-2z\"/></svg>"

        private const val CSS = """*{box-sizing:border-box}html{scroll-padding-top:70px}body{margin:0;background:#0e1116;color:#f2f5fa;font:16px system-ui,sans-serif}
nav,.tabs{display:flex;gap:6px;overflow-x:auto;padding:10px 12px}nav{position:sticky;top:0;background:#0e1116;z-index:1}
nav a,.tabs a{white-space:nowrap;padding:10px 14px;border-radius:8px;background:#222936;color:#f2f5fa;text-decoration:none}a.on{background:#35507c}.tabs{padding:0 0 10px}
main{max-width:640px;margin:auto;padding:4px 12px 60px}h1{font-size:21px}h2{font-size:12px;text-transform:uppercase;color:#9aa6b8;margin:22px 4px 6px}
.pin{width:15px;height:15px;margin-left:8px;vertical-align:-2px;color:#b4becd}
form{margin:0}.row,.info{display:flex;align-items:center;gap:12px;width:100%;min-height:52px;padding:8px 14px}.info{min-height:36px;padding:4px 14px}
.row{background:#222936;border:0;border-radius:8px;margin:0 0 6px;color:inherit;font:inherit;text-align:left;text-decoration:none;cursor:pointer}
[hidden]{display:none!important}.row>span,.info>span{flex:1 1 45%;min-width:0;overflow-wrap:break-word}.row>em,.info>em{flex:0 1 auto;max-width:55%;overflow-wrap:break-word}em{font-style:normal;color:#b4becd;text-align:right}
.row>select{flex:0 1 auto;min-width:0;max-width:55%;text-overflow:ellipsis}summary::after{content:"\25BE";color:#b4becd}[open]>summary::after{content:"\25B4"}a.row::after{content:"\203A";color:#b4becd}summary{list-style:none}summary::-webkit-details-marker{display:none}.note{color:#9aa6b8;font-size:14px;padding:0 14px}
.card{background:#171c24;border-radius:8px;padding:10px;margin:0 0 8px;display:block}.card label{display:block;color:#b4becd;margin-bottom:10px}.off span{color:#7d8798}
input:not([type=checkbox]),select,textarea{background:#0e1116;color:#f2f5fa;border:1px solid #4a5568;border-radius:8px;padding:12px;font:inherit;max-width:100%}.card label input,.card label textarea,.card label select{width:100%;margin-top:4px}#q{display:block;width:calc(100% - 24px);max-width:616px;margin:4px auto 8px}
input[type=number]{width:74px;padding:9px}button:not(.row){background:#35507c;color:#fff;border:0;border-radius:8px;padding:12px 16px;font:inherit;min-width:46px}
.buttons{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:8px}.line .buttons{margin:6px 0 0}.switch{appearance:none;width:50px;height:28px;border-radius:14px;background:#4a5568;position:relative;margin:0;flex:none}
.switch:checked{background:#6aa6ff}.switch::after{content:"";position:absolute;width:22px;height:22px;border-radius:11px;background:#fff;top:3px;left:3px}.switch:checked::after{left:25px}
.away{position:absolute;left:-9999px;width:1px;height:1px}small{display:block;color:#b4becd;font-size:13px;margin-bottom:3px}pre{white-space:pre-wrap;overflow-wrap:anywhere;font-size:13px;color:#d3dae5}.card>summary{cursor:pointer;overflow-wrap:anywhere}.card>summary::after{margin-left:8px}
#n{min-height:20px;color:#6aa6ff;margin:6px 4px}#n.wait{background:#3a2f14;color:#ffd479;padding:12px;border-radius:8px}:focus-visible{outline:2px solid #f2f5fa;outline-offset:2px}
@media(min-width:900px){nav{flex-wrap:wrap;justify-content:center;overflow:visible}}"""

        /** Texts of the script in the language of the app, before the script itself. */
        private fun script() = "'use strict';\nconst T=" + org.json.JSONObject(mapOf("js_tv_silent" to R.string.js_tv_silent, "js_sending" to R.string.js_sending, "js_unread" to R.string.js_unread, "js_empty" to R.string.js_empty,
            "js_chosen" to R.string.js_chosen, "js_copied" to R.string.js_copied, "js_not_copied" to R.string.js_not_copied).mapValues { tr(it.value) }) + ";\n" + JS

        private const val JS = """let busy=0,asked=0;
const put=(t,...a)=>t.replace(/\{(\d)\}/g,(m,n)=>a[n-1]);
const here=()=>location.pathname+location.search;
const main=()=>document.querySelector('main');
function filter(){const q=document.getElementById('q');if(q)document.querySelectorAll('[data-n]').forEach(e=>e.hidden=!e.dataset.n.includes(q.value.trim().toLowerCase()))}
// Somebody is typing, choosing or reading, so the page must not change under their finger.
const taken=()=>{const a=document.activeElement;return document.querySelector('[data-still]')||document.hidden||document.querySelector('details[open]')||(a&&/INPUT|SELECT|TEXTAREA/.test(a.tagName)&&a.type!=='checkbox'&&a.id!=='q')||[...document.querySelectorAll('main input[type=text],main textarea,main input[type=file]')].some(i=>i.value!==i.defaultValue)};
// Older phones have no File.text().
const read=x=>x.text?x.text():new Promise((ok,no)=>{const r=new FileReader();r.onload=()=>ok(r.result);r.onerror=()=>no(r.error);r.readAsText(x)});
const tell=t=>{const n=document.getElementById('n');if(n)n.textContent=t};
async function load(url,opt,poll){
  busy++;const mine=++asked;
  try{
    const r=await fetch(url,opt),to=new URL(r.url);
    if(!r.ok){location.reload();return}
    if(to.pathname+to.search!==here()){location.href=to.href;return}
    const m=new DOMParser().parseFromString(await r.text(),'text/html').querySelector('main');
    if(poll&&(mine!==asked||busy>1||taken()))return;
    const open=[...document.querySelectorAll('details[open]')].map(d=>d.id);
    main().replaceWith(m);
    open.forEach(id=>{const d=document.getElementById(id);if(d)d.open=true});
    filter();
  }catch(e){if(!poll||!taken())tell(T.js_tv_silent)}
  finally{busy--}
}
async function send(f,b){
  const q=(b&&b.dataset.ask)||f.dataset.ask;
  if(q&&!confirm(q))return;
  const d=new URLSearchParams(new FormData(f));
  if(b&&b.name)d.append(b.name,b.value);
  const i=f.querySelector('input[type=file]'),x=i&&i.files[0];
  if(x){busy++;tell(T.js_sending);try{d.set('v',await read(x))}catch(e){tell(put(T.js_unread,x.name,e.name));return}finally{busy--}
    if(!d.get('v').trim()){tell(put(T.js_empty,x.name));return}}
  load(f.action,{method:'POST',body:d});
}
document.addEventListener('submit',e=>{if('plain' in e.target.dataset)return;e.preventDefault();send(e.target,e.submitter)});
document.addEventListener('change',e=>{if(e.target.id==='file'){const x=e.target.files[0];tell(x?put(T.js_chosen,x.name,Math.max(1,Math.round(x.size/1024))):'');return}
  const f=e.target.closest('form[data-auto]');if(f)send(f)});
document.addEventListener('click',e=>{if(!e.target.closest('[data-copy]'))return;const a=document.getElementById('all');a.focus({preventScroll:true});a.select();a.setSelectionRange(0,a.value.length);
  document.getElementById('n').textContent=document.execCommand('copy')?T.js_copied:T.js_not_copied;e.target.closest('[data-copy]').focus()});
document.addEventListener('input',e=>{if(e.target.id==='q')filter()});
setInterval(()=>{if(!document.querySelector('nav')||busy||taken())return;load(here(),{headers:{'X-Poll':'1'}},true)},4000);
const on=document.querySelector('nav .on');if(on)on.parentNode.scrollLeft=on.offsetLeft-60;
const j=document.getElementById('join');if(j)j.submit();
const o=location.hash&&document.getElementById(location.hash.slice(1));if(o)o.scrollIntoView();
"""
    }
}
