package pl.szybkatv.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import pl.szybkatv.App
import pl.szybkatv.core.Reminder
import pl.szybkatv.core.Reminding
import pl.szybkatv.core.Timeline

/** Chosen broadcasts, in a file of their own, so that the database stays as earlier versions know it. One alarm is set, for the nearest. */
class Reminders(private val app: App) {
    private val p = app.getSharedPreferences("reminders", Context.MODE_PRIVATE)

    /** From the nearest one. The guide asks while drawing, so they are kept in memory. */
    @Volatile var all: List<Reminder> = read()
        private set

    /** Whether the viewer has already been told about showing over other apps. */
    var explained: Boolean
        get() = p.getBoolean("explained", false)
        set(v) = p.edit().putBoolean("explained", v).apply()

    fun has(key: String, start: Long) = all.any { it.start == start && it.key == key }

    fun add(key: String, channel: String, title: String, start: Long, stop: Long, now: Long = System.currentTimeMillis()) =
        change { l -> l.filterNot { it.start == start && it.key == key } + Reminder(key, channel, title, start, stop, Reminding.at(start, now)) }

    fun remove(id: String) = change { l -> l.filterNot { it.id == id } }
    fun miss(id: String) = change { l -> l.map { if (it.id == id) it.copy(missed = true) else it } }

    /** The guide has changed, and some broadcasts may have moved. Reads the database. */
    fun refresh(now: Long = System.currentTimeMillis()) {
        val new = all.associate { r -> r.id to Reminding.moved(r, app.guide.range(listOf(r.key), r.start - 4 * Timeline.HOUR, r.start + 4 * Timeline.HOUR)[r.key].orEmpty().map { Triple(it.title, it.start, it.end) }, now) }
        change { l -> l.map { new[it.id] ?: it }.distinctBy { it.id } }
    }

    @Synchronized private fun change(block: (List<Reminder>) -> List<Reminder>) {
        val now = System.currentTimeMillis()
        all = block(all).filter { it.stop > now }.sortedBy { it.start }
        p.edit().putString("all", JSONArray(all.map { JSONObject().put("key", it.key).put("channel", it.channel).put("title", it.title).put("start", it.start).put("stop", it.stop).put("at", it.at).put("missed", it.missed) }).toString()).apply()
        schedule()
    }

    private fun read(): List<Reminder> = try {
        JSONArray(p.getString("all", "[]")).let { a -> List(a.length()) { a.getJSONObject(it) } }
            .map { Reminder(it.getString("key"), it.getString("channel"), it.getString("title"), it.getLong("start"), it.getLong("stop"), it.getLong("at"), it.optBoolean("missed")) }
            .filter { it.stop > System.currentTimeMillis() }.sortedBy { it.start }
    } catch (e: JSONException) { emptyList() }

    /** The system forgets alarms after a restart, an update and a forced stop, so this is also called when the app starts. A sleeping box is not woken up. */
    fun schedule() {
        val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(app, 0, Intent(app, ReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val at = Reminding.next(all) ?: return alarms.cancel(intent)
        try {
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExact(AlarmManager.RTC, at, intent) else alarms.setWindow(AlarmManager.RTC, at, Timeline.MINUTE, intent)
        } catch (e: SecurityException) { Log.w("SzybkaTV", "Przypomnienie bez dokładnej godziny"); alarms.set(AlarmManager.RTC, at, intent) }
    }
}

/** The time has come, or the system has just started: starting the app has already set the alarm again. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = (context.applicationContext as App).card.check()
}
