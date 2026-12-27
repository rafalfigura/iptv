package pl.szybkatv.ui

import pl.szybkatv.App
import pl.szybkatv.data.Health
import pl.szybkatv.data.Source
import pl.szybkatv.data.Tmdb
import pl.szybkatv.data.Updater
import pl.szybkatv.data.Vpn
import java.util.Locale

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
        if (facts.sources.isEmpty()) add(note(if (loaded == null) "Wczytuję konta…" else "Nie ma jeszcze żadnego konta."))
        for (s in facts.sources) {
            add(head(if (s.xtream) "Konto" else "Lista"))
            if (many) add(info("Nazwa") { s.name })
            add(info("Stan") { state(s) })
            if (s.xtream) {
                add(info("Adres serwera", phone = { "zapisany" }) { SettingsActivity.address(s.url) })
                add(info("IP serwera", tvOnly = true) { addresses[s.id] ?: if (app.vpn.connected) "sprawdzam…" else "czeka na Surfsharka" })
                add(info("Login", phone = { "zapisany" }) { s.user })
                add(Option("password:${s.id}", "Hasło", Option.Type.PASSWORD, { s.pass }, phone = { "zapisane" }))
                add(info("Ważne do") { SettingsActivity.until(app.accounts[s.id]?.until) })
                add(info("Połączenia") { app.accounts[s.id]?.let { "zajęte ${it.active} z ${it.max}" } ?: "nieznane" })
            } else add(info("Adres", phone = { "zapisany" }) { s.url })
            add(info("Na liście") {
                val c = facts.counts[s.id]
                if (c == null) "…" else "${number(c[0])} TV · ${number(c[1])} filmów · ${number(c[2])} seriali · ${number(facts.categories[s.id] ?: 0)} kategorii"
            })
            add(switch("strict:${s.id}", "Pokazuj tylko pozycje oznaczone wybranym językiem", "tak", if (app.settings.regions.isEmpty()) "nie, najpierw wybierz język treści" else "nie", { app.settings.strict(s.id) }) { app.settings.setStrict(s.id, it); app.changed() })
            add(Option("account:${s.id}", "Edytuj", Option.Type.LINK))
            add(Option("check:${s.id}", if (s.updated == 0L) "Spróbuj ponownie" else "Sprawdź połączenie", Option.Type.BUTTON, set = { app.checkHealth(); if (s.updated == 0L && !app.isImporting && !app.settings.paused(s.id)) app.refresh(s); "" }))
            add(Option("pause:${s.id}", if (app.settings.paused(s.id)) "Włącz" else "Wyłącz", Option.Type.BUTTON, set = { pause(s); "" }))
            add(Option("remove:${s.id}", "Usuń", Option.Type.BUTTON, ask = { removal(s, many) }, set = { delete(s); "" }))
        }
        app.unsaved[0]?.let { add(note("Wpisane konto nie zostało zapisane. ${it.reason} Dane czekają w „Dodaj konto”.")) }
        add(Option("account:0", "Dodaj konto", Option.Type.LINK))
    }

    private fun refreshing(): List<Option> = buildList {
        val s = app.settings
        add(Option("refresh", "Odśwież teraz", Option.Type.ACTION, { if (app.isImporting) "${app.status.ifEmpty { "trwa…" }}  ·  OK przerywa" else "" }, set = {
            if (app.isImporting) { app.stopRefresh(); "Przerywam, zostaje poprzednia lista" } else if (!app.vpn.connected) "Najpierw połącz Surfsharka" else { app.refreshAll(); "Odświeżam listę i program TV" }
        }))
        add(head("Lista kanałów, filmów i seriali"))
        add(choice("listEvery", "Jak często", EVERY, { s.listEvery }, title = "Jak często odświeżać listę?", other = { "co $it h" }) { s.listEvery = it })
        add(info("Ostatnio") { active().minOfOrNull { it.updated }.let { if (it == null) "—" else if (it == 0L) "jeszcze nie" else SettingsActivity.moment(it) } + if (active().any { s.attempts(it.id).fails > 0 }) " · ostatnia próba nieudana" else "" })
        add(info("Następne") { if (s.listEvery == 0) "tylko ręcznie" else active().minOfOrNull { it.updated }?.let { SettingsActivity.next(it, s.listEvery) } ?: "—" })
        add(head("Program TV"))
        // The address may contain a login, so neither the list nor the phone shows it.
        add(Option("guide", "Dodatkowe źródło", Option.Type.TEXT, { if (s.guideUrl.isBlank()) "brak" else "zapisane" }, chosen = { setOf(s.guideUrl) }, title = "Adres programu TV (XMLTV)",
            set = { v ->
                val url = v.trim()
                if (url.isNotEmpty() && !Regex("https?://\\S+").matches(url)) "Adres musi zaczynać się od http:// lub https://"
                else { s.guideUrl = url; app.refreshGuide(); "" }
            }))
        add(info("Jak często") { "co 12 h i po każdym odświeżeniu listy" })
        add(info("Ostatnio") { if (s.guideAt == 0L) "jeszcze nie" else SettingsActivity.moment(s.guideAt) })
        add(info("Następne") { SettingsActivity.next(s.guideAt, 12) })
        add(info("Kanały z programem") { "${number(facts.stations)} z ${number(active().sumOf { facts.counts[it.id]?.get(0) ?: 0 })}" })
        add(info("Program sięga do") { if (facts.until == 0L) "—" else SettingsActivity.moment(facts.until) })
        add(note("Najpierw liczy się program od dostawcy, a dodatkowe źródło uzupełnia brakujące kanały."))
    }

    private fun surfshark(): List<Option> {
        val v = app.vpn
        fun known(get: (Vpn.Place) -> String) = v.place?.let(get)?.ifEmpty { null } ?: if (v.state == Vpn.State.CHECKING) "sprawdzam…" else "nieznane"
        return listOf(
            info("Stan") { Status.vpn(app).ifEmpty { "połączony i sprawdzony" } },
            info("Publiczny adres IP") { known { it.ip } },
            info("Kraj") { known { it.country } },
            info("Miasto") { known { it.city } },
            info("Połączony od") { if (v.since == 0L) "—" else if (v.sinceExact) SettingsActivity.moment(v.since) else "${SettingsActivity.moment(v.since)} lub wcześniej" },
            info("Blokada bez VPN") { "zawsze włączona" },
            Option("vpn", "Otwórz Surfshark", Option.Type.ACTION, tvOnly = true),
            note("Aplikacja łączy się z internetem tylko przez Surfsharka. Bez niego nic nie pobiera i nic nie odtwarza. Tej blokady nie da się wyłączyć."),
        )
    }

    private fun playing(): List<Option> {
        val s = app.settings
        return listOf(
            head("Odtwarzanie"),
            switch("autoNext", "Następny odcinek", "włącza się sam", "nie włącza się", { s.autoNext }) { s.autoNext = it },
            switch("askResume", "Pytanie o wznowienie", "zawsze", "nigdy", { s.askResume }) { s.askResume = it },
            Option("analysis", "Analiza odtwarzania", Option.Type.LINK, { "serwer czy internet" }, tvOnly = true),
            head("Dźwięk i napisy"),
            info("Język") { "polski, a gdy go nie ma, angielski" },
            choice("subtitleSize", "Rozmiar napisów", SIZES, { s.subtitleSize }) { s.subtitleSize = it },
            switch("subtitleBox", "Tło pod napisami", "ciemne", "brak", { s.subtitleBox }) { s.subtitleBox = it },
            note("Inny język wybrany w odtwarzaczu jest pamiętany osobno dla każdego tytułu."),
        )
    }

    private fun home(): List<Option> {
        val s = app.settings
        return listOf(
            head("Rzędy"),
            Option("rows", "Ułóż rzędy", Option.Type.LINK),
            choice("rowMode", "Kolejność rzędów", modes, { s.rowMode(s.type) }, title = "Kolejność rzędów: ${OrderActivity.name(s.type)}") { s.setRowMode(s.type, it); app.changed() },
            choice("rowLimit", "Liczba rzędów kategorii", LIMITS, { s.rowLimit }, title = "Ile rzędów kategorii pokazywać?") { s.rowLimit = it; app.changed() },
            head("Co pokazywać"),
            Option("categories", "Ukryte kategorie", Option.Type.LINK, { "${facts.hidden}" }),
            Option("regions", "Język treści", Option.Type.MULTI, { Dialogs.languages(s.regions) }, title = "Które języki pokazywać?",
                choices = { Dialogs.languageList(facts.regions, s.regions) }, chosen = { s.regions }, set = { v -> s.regions = v.split(',').filter { it.isNotEmpty() }.toSet(); app.changed(); "" }),
            choice("quality", "Jakość", Dialogs.QUALITY.mapIndexed { n, t -> t to n }, { s.minQuality }, title = "Najniższa jakość") { s.minQuality = it; app.changed() },
            switch("join", "Łącz wersje tego samego tytułu", "włączone", "wyłączone", { s.join }) { s.join = it; app.write { app.db.rejoin(); app.ui { app.changed() } } },
            switch("adult", "Treści dla dorosłych", "widoczne", "ukryte", { s.adult }) { s.adult = it; app.changed() },
        )
    }

    private fun pictures(): List<Option> = listOf(
        Option("tmdb", "Klucz TMDB", Option.Type.SECRET, ::keyState, chosen = { setOf(app.settings.tmdbToken) }, set = ::saveKey),
        note("Darmowy klucz: themoviedb.org, ustawienia konta, dział API. Pasuje długi token odczytu i krótki klucz API. Bez klucza widać zdjęcia i opisy od dostawcy."),
        head("Pamięć"),
        info("Zajęte") { if (facts.used < 0) "…" else String.format(Locale("pl"), "%.0f MB z 1 GB", facts.used / 1e6) },
        Option("clear", "Wyczyść", Option.Type.ACTION, ask = { Ask("Wyczyścić pamięć obrazków?", "Okładki i opisy pobiorą się ponownie, gdy będą potrzebne.", "Wyczyść") }, set = { app.read { app.tmdb.clear(); app.ui { app.onLink?.invoke() } }; "" }),
        note("Okładki, logotypy i opisy zostają na urządzeniu, więc po ponownym uruchomieniu nie pobierają się drugi raz. Gdy zabraknie miejsca, znikają najdawniej oglądane."),
    )

    private fun reminders(): List<Option> = buildList {
        val all = app.reminders.all
        val now = System.currentTimeMillis()
        add(head("Zaplanowane"))
        for (r in all) add(Option("$REMIND${r.id}", r.title, Option.Type.ACTION, { "${pl.szybkatv.core.Airings.day(r.start, now)} ${hour(r.start)}  ·  ${r.channel}" },
            ask = { Ask("Usunąć przypomnienie?", "${r.title}, ${pl.szybkatv.core.Airings.day(r.start, now)} ${hour(r.start)}, ${r.channel}", "Usuń") }, set = { app.reminders.remove(r.id); "" }))
        if (all.isEmpty()) add(note("Nie ma żadnych przypomnień. Dodasz je w programie TV: OK na przyszłej audycji."))
        add(head("Gdzie się pokazują"))
        add(info("W Szybkiej TV") { "zawsze" })
        add(Option(OVERLAY, "Nad innymi aplikacjami", Option.Type.ACTION, { if (Overlay.allowed(app)) "tak" else "brak zgody, OK otwiera ustawienia" }, tvOnly = true))
        add(note("Karta pokazuje się 2 minuty przed początkiem i znika po minucie. Kanał sam się nie przełącza. Uśpione urządzenie nie budzi się, a trwającą audycję przypomni po otwarciu aplikacji."))
    }

    private fun about(): List<Option> = buildList {
        val u = app.updater
        val ready = u.step == Updater.Step.READY
        add(info("Wersja") { app.packageManager.getPackageInfo(app.packageName, 0).let { @Suppress("DEPRECATION") it.versionName.orEmpty() } })
        add(head("Aktualizacja"))
        if (ready) add(Option(INSTALL, "Zainstaluj wersję ${u.version}", Option.Type.ACTION, { u.text }, ask = { Ask("Zainstalować wersję ${u.version}?", "Aplikacja na chwilę się zamknie. Konto, ulubione i historia zostają.", "Zainstaluj") }))
        add(Option("update", "Sprawdź aktualizacje", Option.Type.ACTION, { if (ready) "" else u.text }, set = { u.now(); "" }))
        add(switch("autoUpdate", "Sprawdzaj automatycznie", "tak, raz na dobę", "nie", { app.settings.autoUpdate }) { app.settings.autoUpdate = it })
        add(Option(BACK, "Wróć do poprzedniej wersji", Option.Type.ACTION, { u.backText }, tvOnly = true))
        add(head("Przenoszenie ustawień"))
        add(Option("config", "Konfiguracja na inny telewizor", Option.Type.LINK))
        add(head("Dla dociekliwych"))
        add(Option("errors", "Historia błędów", Option.Type.LINK))
        add(head("Skąd są dane"))
        add(info("Okładki i opisy") { if (app.tmdb.enabled) "dostawca i TMDB" else "tylko dostawca, brak klucza TMDB" })
        add(info("Program TV") { "dostawca i dodatkowe źródło" })
        add(switch("wikidata", "Szukaj aktorów także w Wikidata", "tak", "nie", { app.settings.wikidata }) { app.settings.wikidata = it })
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
            { v -> val n = all.firstOrNull { "${it.second}" == v }; if (n == null) "Nie ma takiej możliwości" else { put(n.second); "" } }, title = title)

    private fun number(n: Int) = SettingsActivity.number(n)

    // ---------- TMDB key ----------

    /** Result of the last save; empty when the state alone is enough. */
    private var keyNote = ""

    private fun keyState() = keyNote.ifEmpty { if (app.settings.tmdbToken.isEmpty()) "brak" else if (app.settings.tmdbBad > 0) "nie działa" else "zapisany" }

    private fun saveKey(text: String): String {
        if (text.isBlank()) { app.tmdb.use(""); keyNote = ""; app.changed(); return "Klucz usunięty" }
        val key = Tmdb.clean(text) ?: return "To nie wygląda na klucz TMDB"
        keyNote = "sprawdzam…"
        app.net {
            val r = app.tmdb.check(key)
            app.ui {
                keyNote = when (r) { Tmdb.Check.WORKS -> "zapisany, działa"; Tmdb.Check.REJECTED -> "odrzucony przez TMDB, nie zapisano"; Tmdb.Check.UNKNOWN -> "zapisany, nie udało się sprawdzić" }
                if (r != Tmdb.Check.REJECTED) { app.tmdb.use(key); app.images.forgetFailures(); app.changed() }
                app.onLink?.invoke()
            }
        }
        return "Sprawdzam klucz"
    }

    // ---------- Accounts ----------

    private fun active() = facts.sources.filter { !app.settings.paused(it.id) }

    /** An account whose list has never loaded is still saved, and the viewer should know that. */
    private fun state(s: Source) = condition(s).let { if (s.updated == 0L && !app.settings.paused(s.id) && it != "działa") "zapisane, $it" else it }

    private fun condition(s: Source): String {
        val h = app.health
        val blocked = app.accounts[s.id]?.let { Health.blockedAccount(it.status) }
        return when {
            app.settings.paused(s.id) -> "wyłączone, jego filmy i kanały są ukryte"
            !app.vpn.connected -> "czeka na Surfsharka"
            h == null -> "sprawdzam…"
            blocked != null -> blocked.lowercase()
            h.ok && !h.partial -> "działa"
            // With several accounts the description starts with the name of the one that does not work.
            facts.sources.size > 1 && !h.text.startsWith(s.name + ":") -> if (app.accounts[s.id] != null) "działa" else "nieznany"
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
        return Ask(if (named) "Usunąć „${s.name}”?" else "Usunąć konto?", "Zniknie razem z kanałami i filmami, które z niego pochodzą, oraz ich historią." +
            if (lost.isEmpty()) "" else "\n\nUlubione, których nie ma na innych listach: ${lost.joinToString(", ")}.", "Usuń")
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
        val SECTIONS = listOf("Konto IPTV", "Odświeżanie", "Surfshark", "Odtwarzanie i napisy", "Ekran główny", "Zdjęcia i opisy", "Przypomnienia", "O aplikacji")
        val PICTURES = SECTIONS.indexOf("Zdjęcia i opisy")
        val modes = OrderActivity.MODES.mapIndexed { n, t -> t.lowercase() to n }
        private val SIZES = listOf("małe" to 0, "średnie" to 1, "duże" to 2)
        private val LIMITS = listOf("wszystkie" to 0, "10" to 10, "25" to 25, "50" to 50)
        private val EVERY = listOf("co 6 h" to 6, "co 12 h" to 12, "co 24 h" to 24, "tylko ręcznie" to 0)
    }
}
