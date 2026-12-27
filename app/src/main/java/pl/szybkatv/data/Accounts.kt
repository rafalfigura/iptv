package pl.szybkatv.data

import pl.szybkatv.App
import pl.szybkatv.R
import pl.szybkatv.core.Tags
import pl.szybkatv.core.XtreamLogin
import pl.szybkatv.tr

/** Account data typed on the TV or on the phone; both places check it the same way. */
class Draft(name: String, url: String, user: String, pass: String, agent: String, tag: String = "") {
    val name = name.trim(); val url = url.filterNot(Char::isWhitespace); val user = user.trim(); val pass = pass.trim(); val agent = agent.trim(); val tag = Tags.clean(tag)

    /** What is missing; empty when it can be checked on the server. */
    fun missing() = when {
        url.isEmpty() -> tr(R.string.account_need_url)
        user.isEmpty() != pass.isEmpty() -> tr(R.string.account_need_both)
        else -> ""
    }
}

/** An account typed but not saved, with the reason. Only in memory: it survives closing the screen, but not the app. */
class Unsaved(val draft: Draft, val reason: String)

object Accounts {
    /**
     * Saves at once, also without Surfshark or when the server is silent; the check and the download come after that, only through the VPN.
     * A list already loaded, history and hidden categories stay until a new list arrives. [told] on the main thread receives the reason for refusal or an empty text.
     */
    fun save(app: App, was: Source?, d: Draft, told: (String) -> Unit) {
        val key = was?.id ?: 0L
        fun refuse(why: String) { app.unsaved[key] = Unsaved(d, why); told(tr(R.string.account_not_saved, why)) }
        d.missing().let { if (it.isNotEmpty()) return refuse(it) }
        // Changing only the name needs no question to the server and no reloading.
        val same = was != null && was.url == d.url && was.user == d.user && was.pass == d.pass && was.userAgent == d.agent
        // A playlist link often leads to an account, where the data is fuller and lighter.
        val x = if (d.user.isNotEmpty()) XtreamLogin(XtreamLogin.baseOf(d.url), d.user, d.pass) else XtreamLogin.fromM3uUrl(d.url)
        val link = if (d.url.contains("://")) d.url else "http://${d.url}"
        val url = if (same) was!!.url else x?.base ?: link
        val user = if (same) was!!.user else x?.user.orEmpty()
        val pass = if (same) was!!.pass else x?.pass.orEmpty()
        val xtream = if (same) was!!.xtream else x != null
        app.errors.hide(d.url, d.user, d.pass, user, pass)
        app.write {
            app.db.sources().firstOrNull { it.id != was?.id && it.url == url && it.user == user }?.let { twin -> return@write app.ui { refuse(tr(R.string.account_exists, twin.name)) } }
            val id = if (was == null) app.db.addSource(d.name.ifEmpty { app.db.freeName() }, xtream, url, user, pass, d.agent)
            else { app.db.updateSource(was.id, d.name.ifEmpty { was.name }, xtream, url, user, pass, d.agent); was.id }
            app.settings.setTag(id, d.tag)
            val s = app.db.source(id)
            app.ui {
                app.unsaved.remove(key)
                if (!same) app.accounts.remove(id)
                app.changed()
                told("")
                if (!same && s != null) if (d.user.isEmpty() && x != null) app.net { val k = kind(app, s, link); app.ui { app.refresh(k) } } else app.refresh(s)
                if (!same) app.checkHealth()
            }
        }
    }

    /** Some servers give only the playlist behind the link and know nothing about accounts. */
    private fun kind(app: App, s: Source, link: String): Source {
        try { Importer.checkLogin(s.login, s.userAgent); return s } catch (e: Vpn.Blocked) { return s } catch (e: Exception) { }
        try { Net.open(link, s.userAgent).close() } catch (e: Exception) { return s }
        val now = app.db.source(s.id)
        if (now == null || now.url != s.url || now.user != s.user || now.pass != s.pass) return now ?: s
        app.db.updateSource(s.id, now.name, false, link, "", "", now.userAgent)
        return app.db.source(s.id) ?: s
    }
}
