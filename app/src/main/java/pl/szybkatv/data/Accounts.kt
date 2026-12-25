package pl.szybkatv.data

import pl.szybkatv.App
import pl.szybkatv.core.Tags
import pl.szybkatv.core.XtreamLogin

/** Account data typed on the TV or on the phone; both places check it the same way. */
class Draft(name: String, url: String, user: String, pass: String, agent: String, tag: String = "") {
    val name = name.trim(); val url = url.trim(); val user = user.trim(); val pass = pass.trim(); val agent = agent.trim(); val tag = Tags.clean(tag)

    /** What is missing; empty when it can be checked on the server. */
    fun missing() = when {
        url.isEmpty() -> "Podaj adres listy lub serwera."
        user.isEmpty() != pass.isEmpty() -> "Podaj i login, i hasło."
        else -> ""
    }
}

object Accounts {
    /** Saves only when the server accepts the data. [done] on the main thread receives the reason for refusal or an empty text. */
    fun save(app: App, was: Source?, d: Draft, done: (String) -> Unit) {
        d.missing().let { if (it.isNotEmpty()) return done(it) }
        if (was != null && was.url == d.url && was.user == d.user && was.pass == d.pass && was.userAgent == d.agent) {
            // Changing only the name needs no question to the server and no reloading.
            return app.write { app.db.updateSource(was.id, d.name.ifEmpty { was.name }, was.xtream, was.url, was.user, was.pass, was.userAgent); app.settings.setTag(was.id, d.tag); app.ui { app.changed(); done("") } }
        }
        // Not saved yet, so the error history would not know what to hide.
        app.errors.hide(d.url, d.user, d.pass)
        fun note(e: Exception) = app.errors.add(Errors.Area.ACCOUNT, "Serwer nie przyjął wpisanego konta", e, d.name.ifEmpty { was?.name.orEmpty() })
        app.net {
            var error = ""
            var x: XtreamLogin? = null
            if (d.user.isNotEmpty()) {
                val candidate = XtreamLogin(XtreamLogin.baseOf(d.url), d.user, d.pass)
                try { Importer.checkLogin(candidate, d.agent); x = candidate }
                catch (e: Exception) { note(e); error = "Nie działa: ${e.message ?: "brak połączenia"}" }
            } else {
                // A playlist link often leads to an account, where the data is fuller and lighter.
                x = XtreamLogin.fromM3uUrl(d.url)?.takeIf {
                    try { Importer.checkLogin(it, d.agent); true } catch (e: Exception) { false }
                }
            }
            val link = if (d.url.contains("://")) d.url else "http://${d.url}"
            if (error.isEmpty() && x == null) try { Net.open(link, d.agent).close() }
            catch (e: Exception) { note(e); error = "Nie działa: ${e.message ?: "brak połączenia"}" }
            if (error.isNotEmpty()) return@net app.ui { done(error) }

            app.write {
                val base = x?.base ?: link
                val id = if (was == null) app.db.addSource(d.name.ifEmpty { app.db.freeName() }, x != null, base, x?.user ?: "", x?.pass ?: "", d.agent)
                else { app.db.updateSource(was.id, d.name.ifEmpty { was.name }, x != null, base, x?.user ?: "", x?.pass ?: "", d.agent); was.id }
                app.settings.setTag(id, d.tag)
                val s = app.db.source(id)
                app.ui {
                    app.accounts.remove(id)
                    if (s != null) app.refresh(s)
                    app.changed()
                    done("")
                }
            }
        }
    }
}
