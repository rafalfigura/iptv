package pl.szybkatv.ui

import pl.szybkatv.App
import pl.szybkatv.data.Health
import pl.szybkatv.data.Source
import pl.szybkatv.data.Tmdb
import pl.szybkatv.data.Updater
import pl.szybkatv.data.Vpn
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr
import pl.szybkatv.trn

/** A question that is answered on the TV. */
class Ask(val title: String, val text: String, val yes: String)

/** One Settings item. The TV screen and the page on the phone draw the same things from the same list. */
class Option(
    val id: String, val name: String, val type: Type,
    val value: () -> String = { "" },
    /** Code and name of every possibility. */ val choices: () -> List<Pair<String, String>> = { emptyList() },
    val chosen: () -> Set<String> = { emptySet() },
    /** Saves on the main thread; returns what is worth telling the viewer, or an empty text. */ val set: (String) -> String = { "" },
    /** First OK on the TV; call off the main thread. */ val ask: (() -> Ask)? = null,
    /** Title of the selection dialog. */ val title: String = name,
    /** What may be seen on the phone. */ val phone: () -> String = value,
    /** Makes sense only on the TV screen. */ val tvOnly: Boolean = false,
) {
    enum class Type { HEAD, NOTE, INFO, /** Hidden, OK reveals it on the TV. */ PASSWORD, SWITCH, CHOICE, MULTI, TEXT, SECRET, ACTION, /** Several next to each other. */ BUTTON, /** A separate screen. */ LINK }
}

/** All Settings, section by section. */
class Options(private val app: App) {
    class Facts(
        val sources: List<Source> = emptyList(), val counts: Map<Long, IntArray> = emptyMap(), val categories: Map<Long, Int> = emptyMap(),
        val stations: Int = 0, val until: Long = 0, val used: Long = -1, val hidden: Int = 0, val regions: List<Pair<String, Int>> = emptyList(),
    )

    /** Null until the first reading: "not known yet" is something else than "there are no accounts". */
    @Volatile var loaded: Facts? = null
    var facts: Facts
        get() = loaded ?: Facts()
        set(v) { loaded = v }
    /** IP addresses of the servers, checked once per opening of the screen and always through the tunnel. */
    private val addresses = java.util.concurrent.ConcurrentHashMap<Long, String>()

    /** The accounts alone, which takes a moment; the rest stays as it was. Reads the database, so off the main thread. */
    fun quick(): Facts = facts.run { Facts(app.db.sources(), counts, categories, stations, until, used, hidden, regions) }

    /** Everything, with counting items and pictures on the disk, which may take many seconds. Off the main thread. */
    fun read(): Facts {
        val all = app.db.sources()
        return Facts(all, all.associate { it.id to app.db.counts(it.id) }, all.associate { it.id to app.db.categoryCount(it.id) },
            app.guide.matched(), app.guide.until(), app.tmdb.used(), app.db.hiddenCount(), app.db.regions())
    }

    /** The server name is turned into an IP by the same tunnel DNS as for downloads; without Surfshark it asks nobody. */
    fun resolve(done: () -> Unit) {
        if (!app.vpn.connected) return
        val missing = facts.sources.filter { it.xtream && !addresses.containsKey(it.id) && !app.settings.paused(it.id) }
        if (missing.isEmpty()) return
        app.net {
            for (s in missing) try { app.vpn.require(); addresses[s.id] = app.vpn.client.dns.lookup(android.net.Uri.parse(s.url).host!!).first().hostAddress!! } catch (e: Exception) { }
            app.ui(done)
        }
    }

    fun section(n: Int): List<Option> = when (n) { 0 -> account(); 1 -> refreshing(); 2 -> surfshark(); 3 -> playing(); 4 -> home(); 5 -> pictures(); 6 -> reminders(); else -> about() }

    /** The item with this number in any section. */
    fun find(id: String): Option? = SECTIONS.indices.firstNotNullOfOrNull { n -> section(n).firstOrNull { it.id == id } }

    // ---------- Sections ----------

    private fun account(): List<Option> = buildList {
        val many = facts.sources.size > 1
        if (facts.sources.isEmpty()) add(note(if (loaded == null) tr(R.string.accounts_loading) else tr(R.string.accounts_none)))
        for (s in facts.sources) {
            add(head(if (s.xtream) tr(R.string.account) else tr(R.string.list)))
            if (many) add(info(tr(R.string.name)) { s.name })
            add(info(tr(R.string.state)) { state(s) })
            if (s.xtream) {
                add(info(tr(R.string.server_address), phone = { tr(R.string.saved_m) }) { SettingsActivity.address(s.url) })
                add(info(tr(R.string.server_ip), tvOnly = true) { addresses[s.id] ?: if (app.vpn.connected) tr(R.string.checking_low) else tr(R.string.waiting_for_vpn_low) })
                add(info(tr(R.string.login), phone = { tr(R.string.saved_m) }) { s.user })
                add(Option("password:${s.id}", tr(R.string.password), Option.Type.PASSWORD, { s.pass }, phone = { tr(R.string.saved_n) }))
                add(info(tr(R.string.valid_until)) { SettingsActivity.until(app.accounts[s.id]?.until) })
                add(info(tr(R.string.connections)) { app.accounts[s.id]?.let { tr(R.string.connections_used, it.active, it.max) } ?: tr(R.string.unknown_n) })
            } else add(info(tr(R.string.address), phone = { tr(R.string.saved_m) }) { s.url })
            add(info(tr(R.string.on_the_list)) {
                val c = facts.counts[s.id]
                if (c == null) "…" else listOf("${number(c[0])} TV", many(R.plurals.movies_n, c[1]), many(R.plurals.series_n, c[2]), many(R.plurals.categories_n, facts.categories[s.id] ?: 0)).joinToString(" · ")
            })
            add(switch("strict:${s.id}", tr(R.string.strict), tr(R.string.yes), if (app.settings.regions.isEmpty()) tr(R.string.strict_no_language) else tr(R.string.no), { app.settings.strict(s.id) }) { app.settings.setStrict(s.id, it); app.changed() })
            add(Option("account:${s.id}", tr(R.string.edit), Option.Type.LINK))
            add(Option("check:${s.id}", if (s.updated == 0L) tr(R.string.try_again) else tr(R.string.check_connection), Option.Type.BUTTON, set = { app.checkHealth(); if (s.updated == 0L && !app.isImporting && !app.settings.paused(s.id)) app.refresh(s); "" }))
            add(Option("pause:${s.id}", if (app.settings.paused(s.id)) tr(R.string.turn_on) else tr(R.string.turn_off), Option.Type.BUTTON, set = { pause(s); "" }))
            add(Option("remove:${s.id}", tr(R.string.remove), Option.Type.BUTTON, ask = { removal(s, many) }, set = { delete(s); "" }))
        }
        app.unsaved[0]?.let { add(note(tr(R.string.typed_not_saved, it.reason))) }
        add(Option("account:0", tr(R.string.add_account), Option.Type.LINK))
    }

    private fun refreshing(): List<Option> = buildList {
        val s = app.settings
        add(Option("refresh", tr(R.string.refresh_now), Option.Type.ACTION, { if (app.isImporting) tr(R.string.refresh_running, app.status.ifEmpty { tr(R.string.in_progress) }) else "" }, set = {
            if (app.isImporting) { app.stopRefresh(); tr(R.string.refresh_stopping) } else if (!app.vpn.connected) tr(R.string.connect_vpn_first) else { app.refreshAll(); tr(R.string.refresh_started) }
        }))
        add(head(tr(R.string.refresh_lists)))
        add(choice("listEvery", tr(R.string.how_often), EVERY, { s.listEvery }, title = tr(R.string.how_often_ask), other = { tr(R.string.every_n, it) }) { s.listEvery = it })
        add(info(tr(R.string.last_time)) { active().minOfOrNull { it.updated }.let { if (it == null) "—" else if (it == 0L) tr(R.string.not_yet) else SettingsActivity.moment(it) } + if (active().any { s.attempts(it.id).fails > 0 }) tr(R.string.last_failed) else "" })
        add(info(tr(R.string.next_time)) { if (s.listEvery == 0) tr(R.string.only_manually) else active().minOfOrNull { it.updated }?.let { SettingsActivity.next(it, s.listEvery) } ?: "—" })
        add(head(tr(R.string.tv_guide)))
        // The address may contain a login, so neither the list nor the phone shows it.
        add(Option("guide", tr(R.string.guide_extra), Option.Type.TEXT, { if (s.guideUrl.isBlank()) tr(R.string.none) else tr(R.string.saved_n) }, chosen = { setOf(s.guideUrl) }, title = tr(R.string.guide_address),
            set = { v ->
                val url = v.trim()
                if (url.isNotEmpty() && !Regex("https?://\\S+").matches(url)) tr(R.string.guide_bad_address)
                else { s.guideUrl = url; app.refreshGuide(); "" }
            }))
        add(info(tr(R.string.how_often)) { tr(R.string.guide_every) })
        add(info(tr(R.string.last_time)) { if (s.guideAt == 0L) tr(R.string.not_yet) else SettingsActivity.moment(s.guideAt) })
        add(info(tr(R.string.next_time)) { SettingsActivity.next(s.guideAt, 12) })
        add(info(tr(R.string.guide_channels)) { tr(R.string.n_of_m, number(facts.stations), number(active().sumOf { facts.counts[it.id]?.get(0) ?: 0 })) })
        add(info(tr(R.string.guide_until)) { if (facts.until == 0L) "—" else SettingsActivity.moment(facts.until) })
        add(note(tr(R.string.guide_note)))
    }

    private fun surfshark(): List<Option> {
        val v = app.vpn
        fun known(get: (Vpn.Place) -> String) = v.place?.let(get)?.ifEmpty { null } ?: if (v.state == Vpn.State.CHECKING) tr(R.string.checking_low) else tr(R.string.unknown_n)
        return listOf(
            info(tr(R.string.state)) { Status.vpn(app).ifEmpty { tr(R.string.vpn_checked) } },
            info(tr(R.string.public_ip)) { known { it.ip } },
            info(tr(R.string.country)) { known { it.country } },
            info(tr(R.string.city)) { known { it.city } },
            info(tr(R.string.connected_since)) { if (v.since == 0L) "—" else if (v.sinceExact) SettingsActivity.moment(v.since) else tr(R.string.or_earlier, SettingsActivity.moment(v.since)) },
            info(tr(R.string.kill_switch)) { tr(R.string.always_on) },
            Option("vpn", tr(R.string.open_surfshark), Option.Type.ACTION, tvOnly = true),
            note(tr(R.string.vpn_note)),
        )
    }

    private fun playing(): List<Option> {
        val s = app.settings
        return listOf(
            head(tr(R.string.playback)),
            switch("autoNext", tr(R.string.next_episode), tr(R.string.starts_itself), tr(R.string.starts_not), { s.autoNext }) { s.autoNext = it },
            switch("askResume", tr(R.string.ask_resume), tr(R.string.always), tr(R.string.never), { s.askResume }) { s.askResume = it },
            Option("analysis", tr(R.string.analysis), Option.Type.LINK, { tr(R.string.server_or_internet) }, tvOnly = true),
            head(tr(R.string.sound_subtitles)),
            info(tr(R.string.language)) { tr(R.string.track_languages) },
            choice("subtitleSize", tr(R.string.subtitle_size), SIZES, { s.subtitleSize }) { s.subtitleSize = it },
            switch("subtitleBox", tr(R.string.subtitle_box), tr(R.string.dark), tr(R.string.none), { s.subtitleBox }) { s.subtitleBox = it },
            note(tr(R.string.tracks_note)),
        )
    }

    private fun home(): List<Option> {
        val s = app.settings
        return listOf(
            head(tr(R.string.rows)),
            Option("rows", tr(R.string.arrange_rows), Option.Type.LINK),
            choice("rowMode", tr(R.string.rows_order), modes, { s.rowMode(s.type) }, title = tr(R.string.rows_order_type, OrderActivity.name(s.type))) { s.setRowMode(s.type, it); app.changed() },
            choice("rowLimit", tr(R.string.rows_limit), LIMITS, { s.rowLimit }, title = tr(R.string.rows_limit_ask)) { s.rowLimit = it; app.changed() },
            head(tr(R.string.what_to_show)),
            Option("categories", tr(R.string.hidden_categories), Option.Type.LINK, { "${facts.hidden}" }),
            Option("regions", tr(R.string.content_language), Option.Type.MULTI, { Dialogs.languages(s.regions) }, title = tr(R.string.languages_ask),
                choices = { Dialogs.languageList(facts.regions, s.regions) }, chosen = { s.regions }, set = { v -> s.regions = v.split(',').filter { it.isNotEmpty() }.toSet(); app.changed(); "" }),
            choice("quality", tr(R.string.quality), Dialogs.QUALITY.mapIndexed { n, t -> t to n }, { s.minQuality }, title = tr(R.string.quality_lowest)) { s.minQuality = it; app.changed() },
            switch("join", tr(R.string.join_versions), tr(R.string.on_low), tr(R.string.off_low), { s.join }) { s.join = it; app.write { app.db.rejoin(); app.ui { app.changed() } } },
            switch("adult", tr(R.string.adult), tr(R.string.visible), tr(R.string.hidden_n), { s.adult }) { s.adult = it; app.changed() },
        )
    }

    private fun pictures(): List<Option> = listOf(
        Option("tmdb", tr(R.string.tmdb_key), Option.Type.SECRET, ::keyState, chosen = { setOf(app.settings.tmdbToken) }, set = ::saveKey),
        note(tr(R.string.tmdb_note)),
        head(tr(R.string.storage)),
        info(tr(R.string.storage_used)) { if (facts.used < 0) "…" else tr(R.string.storage_of, String.format(Texts.locale, "%.0f", facts.used / 1e6)) },
        Option("clear", tr(R.string.clear), Option.Type.ACTION, ask = { Ask(tr(R.string.storage_clear_ask), tr(R.string.storage_clear_note), tr(R.string.clear)) }, set = { app.read { app.tmdb.clear(); app.ui { app.onLink?.invoke() } }; "" }),
        note(tr(R.string.storage_note)),
    )

    private fun reminders(): List<Option> = buildList {
        val all = app.reminders.all
        val now = System.currentTimeMillis()
        add(head(tr(R.string.planned)))
        for (r in all) add(Option("$REMIND${r.id}", r.title, Option.Type.ACTION, { "${pl.szybkatv.core.Airings.day(r.start, now)} ${hour(r.start)}  ·  ${r.channel}" },
            ask = { Ask(tr(R.string.reminder_remove_ask), "${r.title}, ${pl.szybkatv.core.Airings.day(r.start, now)} ${hour(r.start)}, ${r.channel}", tr(R.string.remove)) }, set = { app.reminders.remove(r.id); "" }))
        if (all.isEmpty()) add(note(tr(R.string.reminders_none)))
        add(head(tr(R.string.where_shown)))
        add(info(tr(R.string.in_szybka)) { tr(R.string.always) })
        add(Option(OVERLAY, tr(R.string.over_apps), Option.Type.ACTION, { if (Overlay.allowed(app)) tr(R.string.yes) else tr(R.string.overlay_missing) }, tvOnly = true))
        add(note(tr(R.string.reminders_note)))
    }

    private fun about(): List<Option> = buildList {
        val u = app.updater
        val ready = u.step == Updater.Step.READY
        // On the TV only: a new language builds the screen again, and the phone session ends with its screen.
        add(Option("language", tr(R.string.language_app), Option.Type.CHOICE, { languages.first { it.first == app.settings.language }.second }, { languages }, { setOf(app.settings.language) },
            { app.settings.language = it; app.speak(); app.front?.recreate(); "" }, tvOnly = true))
        add(info(tr(R.string.version)) { app.packageManager.getPackageInfo(app.packageName, 0).let { @Suppress("DEPRECATION") it.versionName.orEmpty() } })
        add(head(tr(R.string.update)))
        if (ready) add(Option(INSTALL, tr(R.string.install_version, u.version), Option.Type.ACTION, { u.text }, ask = { Ask(tr(R.string.install_ask, u.version), tr(R.string.install_note), tr(R.string.install)) }))
        add(Option("update", tr(R.string.check_updates), Option.Type.ACTION, { if (ready) "" else u.text }, set = { u.now(); "" }))
        add(switch("autoUpdate", tr(R.string.check_auto), tr(R.string.yes_daily), tr(R.string.no), { app.settings.autoUpdate }) { app.settings.autoUpdate = it })
        add(Option(BACK, tr(R.string.go_back_version), Option.Type.ACTION, { u.backText }, tvOnly = true))
        add(head(tr(R.string.moving_settings)))
        add(Option("config", tr(R.string.config_other_tv), Option.Type.LINK))
        add(head(tr(R.string.diagnostics)))
        add(Option("errors", tr(R.string.error_history), Option.Type.LINK))
        add(head(tr(R.string.data_sources)))
        add(info(tr(R.string.covers_descriptions)) { if (app.tmdb.enabled) tr(R.string.provider_tmdb) else tr(R.string.provider_only) })
        add(info(tr(R.string.tv_guide)) { tr(R.string.provider_extra) })
        add(switch("wikidata", tr(R.string.wikidata_actors), tr(R.string.yes), tr(R.string.no), { app.settings.wikidata }) { app.settings.wikidata = it })
        add(note(Tmdb.NOTICE))
    }

    // ---------- Building blocks ----------

    private fun head(text: String) = Option("", text, Option.Type.HEAD)
    private fun note(text: String) = Option("", text, Option.Type.NOTE)
    private fun info(name: String, phone: (() -> String)? = null, tvOnly: Boolean = false, value: () -> String) = Option("", name, Option.Type.INFO, value, phone = phone ?: value, tvOnly = tvOnly)

    private fun switch(id: String, name: String, on: String, off: String, get: () -> Boolean, put: (Boolean) -> Unit) =
        Option(id, name, Option.Type.SWITCH, { if (get()) on else off }, chosen = { setOf(if (get()) "1" else "0") }, set = { put(it == "1"); "" })

    private fun choice(id: String, name: String, all: List<Pair<String, Int>>, get: () -> Int, title: String = name, other: (Int) -> String = { "$it" }, put: (Int) -> Unit) =
        Option(id, name, Option.Type.CHOICE, { all.firstOrNull { it.second == get() }?.first ?: other(get()) }, { all.map { "${it.second}" to it.first } }, { setOf("${get()}") },
            { v -> val n = all.firstOrNull { "${it.second}" == v }; if (n == null) tr(R.string.no_such_option) else { put(n.second); "" } }, title = title)

    private fun number(n: Int) = SettingsActivity.number(n)
    private fun many(id: Int, n: Int) = trn(id, n, number(n))

    // ---------- TMDB key ----------

    /** Result of the last save; empty when the state alone is enough. */
    private var keyNote = ""

    private fun keyState() = keyNote.ifEmpty { if (app.settings.tmdbToken.isEmpty()) tr(R.string.none) else if (app.settings.tmdbBad > 0) tr(R.string.works_not) else tr(R.string.saved_m) }

    private fun saveKey(text: String): String {
        if (text.isBlank()) { app.tmdb.use(""); keyNote = ""; app.changed(); return tr(R.string.key_removed) }
        val key = Tmdb.clean(text) ?: return tr(R.string.key_odd)
        keyNote = tr(R.string.checking_low)
        app.net {
            val r = app.tmdb.check(key)
            app.ui {
                keyNote = when (r) { Tmdb.Check.WORKS -> tr(R.string.key_works); Tmdb.Check.REJECTED -> tr(R.string.key_rejected); Tmdb.Check.UNKNOWN -> tr(R.string.key_unchecked) }
                if (r != Tmdb.Check.REJECTED) { app.tmdb.use(key); app.images.forgetFailures(); app.changed() }
                app.onLink?.invoke()
            }
        }
        return tr(R.string.key_checking)
    }

    // ---------- Accounts ----------

    private fun active() = facts.sources.filter { !app.settings.paused(it.id) }

    /** An account whose list has never loaded is still saved, and the viewer should know that. */
    private fun state(s: Source) = condition(s).let { if (s.updated == 0L && !app.settings.paused(s.id) && it != tr(R.string.works)) tr(R.string.saved_but, it) else it }

    private fun condition(s: Source): String {
        val h = app.health
        val blocked = app.accounts[s.id]?.let { Health.blockedAccount(it.status) }
        return when {
            app.settings.paused(s.id) -> tr(R.string.account_off)
            !app.vpn.connected -> tr(R.string.waiting_for_vpn_low)
            h == null -> tr(R.string.checking_low)
            blocked != null -> blocked.lowercase()
            h.ok && !h.partial -> tr(R.string.works)
            // With several accounts the description starts with the name of the one that does not work.
            facts.sources.size > 1 && !h.text.startsWith(s.name + ":") -> if (app.accounts[s.id] != null) tr(R.string.works) else tr(R.string.unknown_low)
            else -> h.text.substringAfter(": ").lowercase()
        }
    }

    private fun pause(s: Source) {
        app.settings.setPaused(s.id, !app.settings.paused(s.id))
        app.changed()
        app.checkHealth()
        if (app.vpn.connected) app.refreshStale()
    }

    private fun removal(s: Source, named: Boolean): Ask {
        val lost = app.db.favouritesOf(s.id).filter { it.second == null }.map { it.first }
        return Ask(if (named) tr(R.string.remove_named_ask, s.name) else tr(R.string.remove_account_ask), tr(R.string.remove_note) +
            if (lost.isEmpty()) "" else tr(R.string.remove_favourites, lost.joinToString(", ")), tr(R.string.remove))
    }

    private fun delete(s: Source) = app.write {
        app.db.deleteSource(s.id); app.settings.forgetSource(s.id); s.localFile(app)?.delete(); pl.szybkatv.data.Importer.notes(app, s.id).delete()
        app.ui { app.accounts.remove(s.id); app.changed(); app.checkHealth(); app.onStatus?.invoke("", true) }
    }

    companion object {
        const val INSTALL = "install"
        const val BACK = "back"
        const val REMIND = "remind:"
        const val OVERLAY = "overlay"
        val SECTIONS get() = listOf(tr(R.string.sec_account), tr(R.string.sec_refresh), "Surfshark", tr(R.string.sec_playback), tr(R.string.sec_home), tr(R.string.sec_pictures), tr(R.string.sec_reminders), tr(R.string.sec_about))
        /** Places in [SECTIONS]. */ const val HOME = 4
        const val PICTURES = 5
        const val ABOUT = 7
        val modes get() = OrderActivity.MODES.mapIndexed { n, t -> t.lowercase() to n }
        /** Every language under its own name, for somebody who does not understand the current one. */
        private val languages get() = listOf("" to tr(R.string.language_system), "pl" to tr(R.string.language_pl), "en" to tr(R.string.language_en))
        private val SIZES get() = listOf(tr(R.string.size_small) to 0, tr(R.string.size_medium) to 1, tr(R.string.size_large) to 2)
        private val LIMITS get() = listOf(tr(R.string.all_low) to 0, "10" to 10, "25" to 25, "50" to 50)
        private val EVERY get() = listOf(tr(R.string.every_6) to 6, tr(R.string.every_12) to 12, tr(R.string.every_24) to 24, tr(R.string.only_manually) to 0)
    }
}
