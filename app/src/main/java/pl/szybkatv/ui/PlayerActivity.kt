package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks as PlayerTracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import pl.szybkatv.R
import pl.szybkatv.core.Blame
import pl.szybkatv.core.Quality
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Seek
import pl.szybkatv.core.Stall
import pl.szybkatv.core.Tracks
import pl.szybkatv.data.Account
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Errors
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme
import pl.szybkatv.data.Source
import pl.szybkatv.data.Vpn
import java.io.IOException
import pl.szybkatv.tr

/**
 * When the controls are hidden: OK shows them (a film stops then), in a film left/right seek,
 * and on TV up/down change the channel, right opens the list of channels, a held left returns to the previous one, digits jump to a number.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var view: PlayerView
    private lateinit var ui: PlayerUi

    private val feed by lazy { Feed(app.line, java.io.File(cacheDir, Feed.DIR), app.vpn::require) }
    /** The account the current item plays from; null when the playlist has no account. */
    private var account: Source? = null
    /** Whether after an error the account has been asked about busy connections, and whether we have waited for the server to notice the end of the previous one. */
    private var checked = false
    private var waited = false
    private var lastGo = 0L
    private var pause = 0L
    private var player: ExoPlayer? = null
    /** The viewer paused the film. The player state cannot replace this, because it is lost on reconnecting and after returning to the screen. */
    private var paused = false
    /** Another app took the sound: this is not the viewer's pause, but nothing starts by itself either. */
    private var muted = false
    /** Where the film was when leaving the screen; -1 when nothing was playing. */
    private var away = -1L
    private var current: Playable? = null
    private var request = 0
    private var retries = 0
    private var digits = ""
    private var okPending = false
    /** Where to start from when the item has not managed to load (e.g. there was no VPN). */
    private var startAt = 0L
    private var loaded = false
    private var marked = false
    private val seeker by lazy {
        Seeker(ui, { player }, ::draw) { at ->
            startAt = at
            ui.seekingDone()
            handler.postDelayed({ save() }, 1000)
            // The bar may have hidden in the meantime, but it must not come back after leaving.
            if (player != null) peek()
        }
    }
    /** How long the current item has really been watched. */
    private var watched = 0L
    private var playingFrom = 0L
    private var counted = false
    /** Since when the picture has been awaited; for measuring the switching time. */
    private var since = 0L
    private var started = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (PlayQueue.size == 0) return finish()
        // The system closed the screen in the background and creates it again: this is a return, not a start from a tile.
        paused = state != null && !PlayQueue.isLive
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = PlayerView(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            useController = false
            isFocusable = false
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        }
        subtitles()
        ui = PlayerUi(this, PlayQueue.isLive)
        setContentView(FrameLayout(this).apply {
            addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(ui, FrameLayout.LayoutParams(MATCH, MATCH))
        })
    }

    private fun subtitles() = view.subtitleView?.run {
        setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, SUBTITLE_SP[app.settings.subtitleSize])
        setStyle(CaptionStyleCompat(0xFFFFFFFF.toInt(), if (app.settings.subtitleBox) 0xB3000000.toInt() else 0, 0, CaptionStyleCompat.EDGE_TYPE_OUTLINE, 0xFF000000.toInt(), null))
    }

    override fun onStart() { super.onStart(); boot() }
    override fun onResume() { super.onResume(); leaving = false; if (player == null && !isFinishing) boot() }

    /** Leaving and Home close the stream at once; onStop alone may come only after a while. */
    private var leaving = false
    override fun onUserLeaveHint() { leaving = true; super.onUserLeaveHint() }
    override fun onPause() { if (isFinishing || leaving) shut(); super.onPause() }
    override fun onStop() { shut(); super.onStop() }

    private fun boot() {
        if (PlayQueue.size == 0 || player != null) return
        app.setPlaying(this, true)
        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            // A short start buffer, so that channels switch quickly.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(if (PlayQueue.isLive) 15_000 else 50_000, 50_000, 1_000, 2_500)
                // A film also keeps what has just been played, so that a step back does not ask the server.
                .setBackBuffer(if (PlayQueue.isLive) 0 else Seek.BEHIND.toInt(), true).build())
            // After seeking, the nearest full frame shows much sooner than the exact place; too far a frame would undo a short step.
            .setSeekParameters(SeekParameters(5_000_000, 5_000_000))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true
            )
            .build()
        p.addListener(listener)
        player = p
        view.player = p
        app.onLink = ::linkChanged
        ui.link(app.vpn.connected, Status.vpn(app), Status.place(app))
        go(PlayQueue.index, away)
        away = -1
        handler.postDelayed(saver, 15_000)
        tick.run()
        val events = IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG).apply { addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(output, events, RECEIVER_NOT_EXPORTED) else registerReceiver(output, events)
    }

    /** A TV that is turned off disappears from HDMI while the box keeps playing. A display mode change also disconnects it for a moment, hence the delay. */
    private val output = object : BroadcastReceiver() {
        override fun onReceive(context: Context, i: Intent) {
            if (isInitialStickyBroadcast) return
            handler.removeCallbacks(unplugged)
            if (i.action != AudioManager.ACTION_HDMI_AUDIO_PLUG || i.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 1) == 0) handler.postDelayed(unplugged, 3_000)
        }
    }
    private val unplugged = Runnable { if (!PlayQueue.isLive && !paused && !ui.asking) { Log.i("SzybkaTV", "Pauza: wyjście dźwięku zniknęło"); togglePause(false) } }

    /** Another player is about to take over the queue. */
    fun leave() { shut(); finish() }

    private fun shut() {
        if (player == null) return
        // After returning, the film waits for the viewer at the same place. An unanswered question about resuming is asked again.
        if (!PlayQueue.isLive) { away = if (current == null || PlayQueue.ask) -1 else if (seeker.active) seeker.from else position(); paused = true }
        unregisterReceiver(output)
        save()
        dropWatched()
        app.onLink = null
        handler.removeCallbacksAndMessages(null)
        view.player = null
        app.monitor.end()
        feed.close(player)
        feed.forget()
        player?.release()
        player = null
        request++
        ui.closeAsk(); ui.closeCard(); ui.channels.close()
        net?.close(); net = null
        seeker.reset(); ui.seekingDone()
        app.setPlaying(this, false)
    }

    // --- playback ---

    /** [at] is the place to start from without asking; [backup] when this is another source of the same channel. */
    private fun go(index: Int, at: Long = -1, backup: Boolean = false) {
        val n = PlayQueue.size
        if (n == 0) return finish()
        val i = ((index % n) + n) % n
        save()
        seeker.restart(); ui.seekingDone()
        app.monitor.end()
        current = null
        feed.close(player)
        account = null
        checked = false; waited = false
        // When channels are skipped quickly, only the one stopped at connects.
        val now = SystemClock.elapsedRealtime()
        pause = if (PlayQueue.isLive && now - lastGo < 600) 300 else 0
        lastGo = now
        ui.closeAsk()
        since = 0
        started = false
        muted = false
        cardOff = false
        ui.closeCard()
        PlayQueue.index = i
        retries = 0
        stall.reset()
        versions = emptyList()
        if (!backup) { tried.clear(); notice = "" }
        handler.removeCallbacksAndMessages(RETRY)
        handler.removeCallbacks(minute)
        handler.removeCallbacks(slow)
        if (PlayQueue.isLive) handler.postDelayed(slow, 8_000)
        val r = ++request
        app.read {
            val item = PlayQueue.load(app, i)
            val (pos, dur) = if (item == null || PlayQueue.isLive) 0L to 0L else app.db.state(item.key).let { s -> item.part?.takeIf { it.played == pl.szybkatv.data.Episode.ELSEWHERE && s.second == 0L }?.let { it.pos to it.dur } ?: (s.first to s.second) }
            val played = if (item == null || PlayQueue.isLive) 0L else app.db.played(item.key)
            val own = item?.show ?: item?.item
            val from = own?.let { app.db.source(it.source) }?.takeIf { it.xtream }
            val all = if (own == null) emptyList() else app.db.versions(own.id).let { if (it.size < 2) emptyList() else app.db.itemsInOrder(it.asList()) }
            // For an episode it is its series; fresh from the database, because the queue remembers the moment of the choice.
            val liked = own != null && (app.db.item(own.id) ?: own).fav
            app.ui {
                if (r != request || player == null) return@ui
                versions = all
                if (own != null) tried += own.id
                if (item == null) return@ui finish()
                current = item
                favourite = liked
                account = from
                loaded = false
                marked = false
                wanted = ""
                watched = 0; playingFrom = 0; counted = item.parentKey.isEmpty() && !PlayQueue.isLive
                if (at >= 0) { PlayQueue.ask = false; PlayQueue.restart = false; return@ui begin(item, at) }
                val resume = Seek.canResume(pos, dur) && !PlayQueue.restart
                PlayQueue.restart = false
                if (resume && PlayQueue.ask && app.settings.askResume) return@ui askResume(item, pos, dur, played)
                PlayQueue.ask = false
                begin(item, if (resume) pos else 0L)
            }
        }
    }

    private fun begin(item: Playable, start: Long) {
        startAt = start
        app.monitor.begin(name(item), account?.name.orEmpty(), PlayQueue.isLive)
        announce(item)
        if (paused) full()
        if (pause == 0L) open(item, item.url, start) else handler.postAtTime({ open(item, item.url, start) }, RETRY, SystemClock.uptimeMillis() + pause)
    }

    private fun askResume(item: Playable, pos: Long, dur: Long, played: Long) {
        ui.show(PlayerUi.Mode.HIDDEN)
        fun start(at: Long) { paused = false; PlayQueue.ask = false; ui.closeAsk(); begin(item, at) }
        val left = if (dur > pos) Seek.left(dur - pos) + "." else ""
        val day = if (played > 0) tr(R.string.last_watched, Seek.daysAgo(played, System.currentTimeMillis())) else ""
        ui.ask(tr(R.string.resume_ask, Seek.time(pos)), listOf(item.title, listOf(day, left).filter { it.isNotEmpty() }.joinToString(" ")).joinToString("\n"),
            tr(R.string.resume_from, Seek.time(pos)) to { start(pos) }, tr(R.string.from_start) to { start(0) })
    }

    private fun open(item: Playable, url: String, start: Long) {
        val p = player ?: return
        if (!app.vpn.connected) { feed.close(p); return ui.say(blocked()) }
        ui.say(notice)
        loaded = true
        if (since == 0L) since = SystemClock.elapsedRealtime()
        feed.open(p, url, start, item.userAgent, item.referer, account, account?.let { app.settings.connections(it.id) } ?: 1, play = !paused && !muted && !seeker.stopped, film = !PlayQueue.isLive)
    }

    /** Where the film is; until it loads, the place it was going to start from counts. */
    private fun position(): Long {
        val p = player ?: return startAt
        return if (loaded && p.currentPosition > 0) p.currentPosition else startAt
    }

    private fun linkChanged() {
        val p = player ?: return
        ui.link(app.vpn.connected, Status.vpn(app), Status.place(app))
        if (!app.vpn.connected) {
            save()
            if (feed.offline(p)) return
            startAt = position()
            handler.removeCallbacksAndMessages(RETRY)
            feed.close(p)
            ui.say(blocked())
        } else if (p.playbackState == Player.STATE_IDLE && !ui.asking) reopen(0)
        else feed.online()
    }

    private fun reopen(delay: Long) {
        handler.removeCallbacksAndMessages(RETRY)
        handler.postAtTime({
            val item = current ?: return@postAtTime
            val position = if (PlayQueue.isLive) 0 else position().also { startAt = it }
            // Every other attempt uses the spare HLS address.
            open(item, if (retries % 2 == 1 && item.fallback.isNotEmpty()) item.fallback else item.url, position)
        }, RETRY, SystemClock.uptimeMillis() + delay)
    }

    private fun name(item: Playable?) = listOf(item?.title.orEmpty(), pl.szybkatv.core.EpisodeText.shown(item?.episode.orEmpty())).filter { it.isNotEmpty() }.joinToString(" ")

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { if (reason == Player.DISCONTINUITY_REASON_SEEK) app.monitor.seeking() }

        override fun onRenderedFirstFrame() = seeker.frameSeen()

        override fun onPlayerError(error: PlaybackException) {
            seeker.failed()
            feed.failed(error)
            val http = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            Log.i("SzybkaTV", "Błąd: ${current?.title}: ${error.errorCodeName}${if (http != null) " HTTP $http" else ""}, próba ${retries + 1}, po ${SystemClock.elapsedRealtime() - since} ms")
            val item = current
            // Everything is remembered now, because the verdict may come only after the next attempt has started.
            val from = account?.name.orEmpty(); val at = System.currentTimeMillis(); val attempt = retries + 1; val picture = started; val why = reason(error); val steps = app.meter.steps.text()
            val ms = SystemClock.elapsedRealtime() - (if (since > 0) since else playingFrom.takeIf { it > 0 } ?: SystemClock.elapsedRealtime())
            app.monitor.failed(error) { v ->
                app.errors.add(Errors.Area.PLAY, why, error, from, name(item), ms = ms, attempt = attempt,
                    code = tr(R.string.err_code, error.errorCodeName, error.errorCode) + if (http != null) ", HTTP $http" else "", more = if (picture) tr(R.string.err_had_picture) else tr(R.string.err_no_picture), at = at, verdict = v, steps = steps)
            }
            if (!app.vpn.connected) return ui.say(blocked())
            handle(error, http)
        }

        private fun handle(error: PlaybackException, http: Int?) {
            if (account != null && !checked && Account.refusal(http)) return askAccount(http) { handle(error, http) }
            // A channel that has not started yet usually does not work; one that was playing has probably just stuttered.
            val dead = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            val limit = if (PlayQueue.random || !started && PlayQueue.isLive && spareSource != null) 1 else if (PlayQueue.isLive && started) reconnects else if (http != null && http in 400..499 || broken(error)) 1 else 2
            if (retries < limit) {
                retries++
                // A dead server is silent for several seconds per attempt, so the reason is shown at once and not after the last one.
                if (dead && !started && !PlayQueue.random) ui.say(reason(error) + tr(R.string.trying_again) + hint())
                else if (retries > 1) ui.say(tr(R.string.reconnecting))
                reopen(if (started) minOf(retries * 1000L, 4000L) else 300L)
            } else if (account != null && !checked) askAccount(http) { handle(error, http) }
            else if (PlayQueue.random && !paused && PlayQueue.spare.isNotEmpty()) nextRandom()
            else if (!nextSource()) ui.say((if (tried.size > 1) tr(R.string.no_source_works) else reason(error)) + hint())
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) {
                ui.say("")
                notice = ""
                handler.removeCallbacks(slow)
                started = true
                app.monitor.ready()
                if (since > 0) { Log.i("SzybkaTV", "Start obrazu po ${SystemClock.elapsedRealtime() - since} ms"); since = 0 }
                if (counted) markPlayed()
            }
            if (state != Player.STATE_ENDED) return
            if (PlayQueue.isLive) ended() else if (!paused) next()
        }

        override fun onPlayWhenReadyChanged(play: Boolean, reason: Int) {
            muted = !play && !PlayQueue.isLive && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(settled)
            if (isPlaying) handler.postDelayed(settled, 20_000)
            // An episode counts after a minute and a channel after 15 s, so that mistakes and skipping do not change the history.
            handler.removeCallbacks(minute)
            if (isPlaying) { playingFrom = SystemClock.elapsedRealtime(); if (!counted) handler.postDelayed(minute, (if (PlayQueue.isLive) CHANNEL else MINUTE) - watched) }
            else if (playingFrom > 0) { watched += SystemClock.elapsedRealtime() - playingFrom; playingFrom = 0 }
            controls()
        }

        override fun onTracksChanged(tracks: PlayerTracks) { chooseTracks(); controls() }
        override fun onVideoSizeChanged(size: VideoSize) = controls()
    }

    /** When someone else takes over the account, the server breaks the stream; stubborn reconnecting would throw that device out. */
    private val reconnects get() = if (account != null) 2 else 6

    private fun ended() {
        app.monitor.say(Blame.SERVER, tr(R.string.channel_ended_why))
        if (retries < reconnects) { retries++; reopen(1000) }
        else if (account != null && !checked) askAccount(null) { ended() }
        else { app.errors.add(Errors.Area.PLAY, tr(R.string.channel_ended), account = account?.name.orEmpty(), title = current?.title.orEmpty()); if (!nextSource()) ui.say(tr(R.string.channel_ended_dot)) }
    }

    /** Is the account playing somewhere else? At most one question per item, with the stream closed. */
    private fun askAccount(code: Int?, otherwise: () -> Unit) {
        val source = account ?: return otherwise()
        // A refusal right after a channel change may still concern our own previous stream.
        if (!waited && app.line.closedWithin(5_000)) { waited = true; ui.say(tr(R.string.reconnecting)); return reopen(2_000) }
        feed.close(player)
        val r = request
        app.net {
            val a = try { Account.load(source) } catch (e: IOException) { null } catch (e: org.json.JSONException) { null }
            app.ui {
                if (r != request || player == null) return@ui
                if (a != null) app.settings.setConnections(source.id, a.max)
                Log.i("SzybkaTV", "Konto: zajęte ${a?.active ?: "?"} z ${a?.max ?: "?"}${if (code != null) ", HTTP $code" else ""}")
                if (Account.limitCode(code) || a?.full ?: Account.refusal(code)) return@ui busy()
                checked = true
                otherwise()
            }
        }
    }

    /** Other sources of the same account would refuse too, so nothing more is tried automatically. */
    private fun busy() {
        app.monitor.say(Blame.ACCOUNT, tr(R.string.account_elsewhere_dot))
        app.errors.add(Errors.Area.PLAY, tr(R.string.account_elsewhere), account = account?.name.orEmpty(), title = current?.title.orEmpty())
        feed.close(player)
        handler.removeCallbacksAndMessages(RETRY)
        handler.removeCallbacks(slow)
        ui.say("")
        ui.closePanel()
        ui.show(PlayerUi.Mode.HIDDEN)
        ui.ask(tr(R.string.account_elsewhere_dot), tr(R.string.account_elsewhere_note),
            tr(R.string.retry) to { ui.closeAsk(); checked = false; waited = false; retries = 0; reopen(0) }, tr(R.string.back) to { finish() })
    }

    /** Only what has really started goes to "recently played". */
    private fun markPlayed() {
        val item = current ?: return
        if (marked) return
        marked = true
        app.write {
            app.db.markPlayed(item.key)
            if (item.parentKey.isNotEmpty()) { app.db.markPlayed(item.parentKey); app.db.setLastEpisode(item.parentKey, item.episode) }
            app.ui { app.changed() }
        }
    }

    /** The randomly picked item does not work: the next one may be of another type, so the player opens again. */
    private fun nextRandom() {
        ui.say(tr(R.string.draw_next))
        feed.close(player)
        app.net {
            val ok = Play.nextSpare(app)
            app.ui { if (!isDestroyed) { if (ok) Play.open(this); finish() } }
        }
    }

    private val minute = Runnable { counted = true; markPlayed() }
    private val settled = Runnable { retries = 0; checked = false; waited = false }

    private fun hint() = if (PlayQueue.isLive && PlayQueue.size > 1) tr(R.string.zap_hint) else ""

    /** The channel has neither started nor reported an error: after 8 s it is clear that the remote is not to blame. */
    private val slow = Runnable { if (PlayQueue.isLive && !started && !ui.asking && app.vpn.connected) ui.say(tr(R.string.channel_slow) + hint()) }

    /** The server returned something that is not a stream, usually a page with a message. Repeating will not change that. */
    private fun broken(e: PlaybackException) = e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED || e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

    private fun reason(e: PlaybackException) = when (e.errorCode) {
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> if (PlayQueue.isLive) tr(R.string.channel_off) else tr(R.string.no_film)
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> tr(R.string.server_refused)
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> tr(R.string.server_silent_dot)
        PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> tr(R.string.format_unsupported)
        else -> tr(R.string.play_failed, e.errorCodeName)
    }

    // --- versions and sources ---

    /** All versions of what is playing (for an episode: of the series); empty when there is one. */
    private var versions = emptyList<Item>()
    /** Sources of this channel already tried, so that each gets one chance. */
    private val tried = HashSet<Long>()
    /** A message that stays until the new source starts. */
    private var notice = ""
    private val stall = Stall()
    private val playingId get() = current?.let { it.show ?: it.item }?.id ?: -1
    private val spareSource get() = versions.firstOrNull { it.id !in tried }

    /** The channel does not work: the next source, but only after the old one is stopped, because the account may have one connection. */
    private fun nextSource(): Boolean {
        val next = spareSource?.takeIf { PlayQueue.isLive && app.vpn.connected } ?: return false
        Log.i("SzybkaTV", "Zapasowe źródło ${tried.size + 1} z ${versions.size}")
        feed.close(player)
        notice = tr(R.string.other_source)
        ui.say(notice)
        PlayQueue.replace(PlayQueue.index, next.id)
        go(PlayQueue.index, backup = true)
        return true
    }

    private fun versionName(i: Item): String {
        // Sources of one channel are always from the same country, so the account and the quality are enough.
        fun name(x: Item) = listOf(app.tag(x), if (PlayQueue.isLive) "" else x.region, Quality.label(x.quality)).filter { it.isNotEmpty() }.joinToString(" · ")
        val same = versions.filter { name(it) == name(i) }
        val number = if (same.size > 1 || name(i).isEmpty()) "${same.indexOfFirst { it.id == i.id } + 1}" else ""
        return listOf(name(i), number).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun versionPanel() {
        val rows = arrayListOf(Choice(if (PlayQueue.isLive) tr(R.string.source) else tr(R.string.version)))
        for (v in versions) rows += Choice(versionName(v), v.id == playingId) { ui.closePanel(); touch(); if (v.id != playingId) useVersion(v) }
        ui.panel(rows)
    }

    /** A manual choice: it is remembered, and a film and an episode start from the same place. */
    private fun useVersion(v: Item) {
        val index = PlayQueue.index
        val at = position()
        val part = current?.part
        app.write { app.db.choose(v.id); app.ui { app.changed() } }
        if (PlayQueue.isLive) { feed.close(player); PlayQueue.replace(index, v.id); return go(index) }
        // The account server is asked about episodes of another version, so the stream must be closed then.
        val stopped = part != null && account != null
        if (stopped) { save(); startAt = at; feed.close(player) }
        app.net {
            val all = if (part == null) null else Play.details(app, v)?.episodes.orEmpty()
            val same = all?.indexOfFirst { it.season == part!!.season && it.number == part.number } ?: -1
            val movie = if (part == null) PlayQueue.of(app, v) else null
            app.ui {
                if (player == null || PlayQueue.index != index) return@ui
                if (movie == null && same < 0 && stopped) reopen(0)
                if (movie == null && same < 0) return@ui Toast.makeText(this, tr(R.string.version_no_episode), Toast.LENGTH_LONG).show()
                save(); feed.close(player); current = null; paused = false
                if (movie != null) { PlayQueue.replace(index, movie); go(index, at) }
                else { PlayQueue.vod(Play.queue(v, all!!), same, ask = false); go(same, at) }
            }
        }
    }

    private fun save() {
        val p = player ?: return
        val item = current ?: return
        if (PlayQueue.isLive || !loaded || seeker.active || !counted || p.duration <= 0 || p.playbackState == Player.STATE_IDLE) return
        store(item, p.currentPosition, p.duration)
    }

    /** Only on the write thread. */
    private val ended = pl.szybkatv.core.Session<Playable>()

    /** Only after leaving the player does something watched disappear from "To watch". */
    private fun dropWatched() {
        if (PlayQueue.isLive) return
        val all = (0 until PlayQueue.size).mapNotNull(PlayQueue::peek)
        app.write {
            var gone = false
            for ((p, first) in ended.take()) {
                if (p.parentKey.isEmpty()) gone = app.db.dropWatched(p.key) || gone
                else gone = app.db.dropWatched(p.parentKey, p.key, all.filter { it.parentKey == p.parentKey && it.part?.season != 0 }.map { it.key }, first) || gone
            }
            if (gone) app.ui { app.dropped() }
        }
    }

    private fun store(item: Playable, pos: Long, dur: Long) = app.write {
        ended.note(item, app.db.saveProgress(item.key, pos, dur, undo = ended.fresh(item)))
        if (item.parentKey.isNotEmpty()) app.db.saveShowProgress(item.parentKey, pos, dur)
    }

    private val saver = object : Runnable {
        override fun run() { save(); handler.postDelayed(this, 15_000) }
    }

    // --- audio and subtitles ---

    private fun options(type: Int) = TrackChooser.options(player?.currentTracks, type)

    private val trackKey get() = current?.let { it.parentKey.ifEmpty { it.key } }.orEmpty()
    private var wanted = ""

    /** The manual choice for this title, and without it: Polish, English, default. */
    private fun chooseTracks() {
        val p = player ?: return
        val audio = options(C.TRACK_TYPE_AUDIO)
        val text = options(C.TRACK_TYPE_TEXT)
        if (audio.isEmpty() && text.isEmpty()) return
        val c = TrackChooser.choose(audio, text, app.settings.track("a", trackKey), app.settings.track("t", trackKey),
            polishChannel = PlayQueue.isLive && current?.item?.region == "PL")
        val want = "${c.audio}/${audio.size} ${c.text}/${text.size}"
        if (want == wanted) return
        wanted = want
        val b = p.trackSelectionParameters.buildUpon()
        TrackChooser.apply(b, audio, text, c)
        p.trackSelectionParameters = b.build()
    }

    private var net: NetPanel? = null
    /** The chart lies over the film, which goes on underneath. */
    private fun network() { net?.close(); net = NetPanel(this).show() }

    private fun trackPanel(kind: String) {
        val all = options(if (kind == "a") C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT)
        fun pick(code: String) { app.settings.setTrack(kind, trackKey, code); wanted = ""; chooseTracks(); ui.closePanel(); touch() }
        val rows = ArrayList<Choice>()
        rows += Choice(if (kind == "a") tr(R.string.sound) else tr(R.string.subtitles))
        if (kind == "t") rows += Choice(tr(R.string.off_cap), all.none { it.on }) { pick("off") }
        for (i in Tracks.order(all.map { it.track })) TrackChooser.name(all, i).let { n -> rows += Choice(n, all[i].on) { pick(n) } }
        if (all.isEmpty()) rows += Choice(if (kind == "a") tr(R.string.one_track) else tr(R.string.no_subtitles))
        if (kind == "t") {
            rows += Choice(tr(R.string.subtitle_size))
            listOf(tr(R.string.small_cap), tr(R.string.medium_cap), tr(R.string.large_cap)).forEachIndexed { i, n -> rows += Choice(n, app.settings.subtitleSize == i) { app.settings.subtitleSize = i; subtitles(); trackPanel("t"); touch() } }
        }
        ui.panel(rows)
    }

    // --- on-screen controls ---

    private fun controls() {
        val p = player ?: return
        val item = current ?: return
        val audio = options(C.TRACK_TYPE_AUDIO); val text = options(C.TRACK_TYPE_TEXT)
        val a = audio.indexOfFirst { it.on }; val t = text.indexOfFirst { it.on }
        val sound = if (a >= 0) Tracks.name(audio[a].track) else tr(R.string.none)
        val right = listOf<Pair<String, () -> Unit>>(tr(R.string.network) to ::network, tr(R.string.sound_one, sound) to { trackPanel("a") }, tr(R.string.subtitles_one, if (t >= 0) Tracks.name(text[t].track) else tr(R.string.off_low)) to { trackPanel("t") }) +
            (versions.firstOrNull { it.id == playingId }?.let { listOf<Pair<String, () -> Unit>>("${if (PlayQueue.isLive) tr(R.string.source) else tr(R.string.version)}: ${versionName(it)}" to ::versionPanel) } ?: emptyList())
        val height = p.videoSize.height
        val quality = when { height <= 0 -> ""; height >= 1600 -> "4K"; height >= 1000 -> "FHD"; height >= 700 -> "HD"; else -> "SD" }
        val part = item.part
        val count = if (part == null) 0 else (0 until PlayQueue.size).count { PlayQueue.peek(it)?.part?.season == part.season }
        ui.title.text = item.title
        ui.data.text = listOf(if (part != null) tr(R.string.episode_of, part.number, count) else item.item?.year?.takeIf { it > 0 }?.toString().orEmpty(), part?.title.orEmpty(), quality, if (a >= 0) sound else "")
            .filter { it.isNotEmpty() }.joinToString("  ·  ")
        val star: Pair<String, () -> Unit>? = if (item.show == null && item.item == null) null else (if (favourite) tr(R.string.fav_on_button) else tr(R.string.fav_add_button)) to ::toggleFavourite
        if (PlayQueue.isLive) ui.buttons(listOfNotNull(
            tr(R.string.previous_channel) to ::previousChannel, tr(R.string.day_guide) to ::dayPanel, tr(R.string.tv_guide) to ::allGuide, star), right, 0)
        else ui.buttons(listOfNotNull<Pair<String, () -> Unit>>(
            "−10 s" to { jump(-10_000) }, (if (p.playWhenReady) tr(R.string.pause) else tr(R.string.play)) to { togglePause() }, "+30 s" to { jump(30_000) },
            tr(R.string.from_start) to { seeker.reset(); ui.seekingDone(); p.seekTo(0); startAt = 0; touch() }, if (hasNext) tr(R.string.next_episode) to { choose(PlayQueue.index + 1) } else null, star), right, 1)
    }

    private val hide = Runnable { if (!seeker.active && !ui.panelOpen && !ui.asking && (PlayQueue.isLive || player?.playWhenReady == true)) ui.show(PlayerUi.Mode.HIDDEN) }

    /** Every key postpones hiding by 4 seconds. */
    private fun touch() { handler.removeCallbacks(hide); handler.postDelayed(hide, 4_000) }

    private fun full() { controls(); ui.show(PlayerUi.Mode.FULL); draw(); if (current?.part != null) episodes(current!!.part!!.season); touch() }
    private fun peek() { if (ui.channels.isOpen) return; if (ui.mode == PlayerUi.Mode.HIDDEN) ui.show(PlayerUi.Mode.PEEK); draw(); touch() }

    private val tick = object : Runnable {
        override fun run() {
            draw(); nextCard()
            val p = player
            if (p != null) { feed.look(p); app.monitor.tick(p.playWhenReady && p.playbackState != Player.STATE_READY && (PlayQueue.isLive || p.playbackState != Player.STATE_ENDED)) }
            val waits = PlayQueue.isLive && p != null && p.playWhenReady && p.playbackState == Player.STATE_BUFFERING
            if (stall.tick(waits, SystemClock.elapsedRealtime()) && spareSource != null) nextSource()
            handler.postDelayed(this, 500)
        }
    }

    private fun draw() {
        val p = player ?: return
        if (ui.mode == PlayerUi.Mode.HIDDEN) return
        if (PlayQueue.isLive) return guide()
        val dur = p.duration
        // The texts beside the bar stay as they are: changing them with every frame would lay out the whole row.
        if (seeker.active) return ui.seeking(if (dur > 0) seeker.shown / dur else 0f, Seek.time(seeker.target))
        val at = position()
        ui.time.text = Seek.time(at)
        ui.total.text = if (dur > 0) Seek.time(dur) else ""
        ui.end.text = if (dur > 0) tr(R.string.ends_at, hour(System.currentTimeMillis() + dur - at)) else ""
        ui.bar.show(if (dur > 0) at.toFloat() / dur else 0f)
        ui.bar.ready = if (dur > 0) feed.ready(p).toFloat() / dur else 0f
        ui.bar.visibility = android.view.View.VISIBLE
    }

    private fun announce(item: Playable) {
        controls()
        if (!PlayQueue.isLive) return peek()
        ui.channel.text = "${PlayQueue.index + 1}   ${item.title}"
        day = emptyList(); note = ""
        peek()
        val row = item.item ?: return
        handler.removeCallbacksAndMessages(GUIDE)
        handler.postAtTime({
            app.read {
                val list = app.guide.day(row.key)
                app.ui {
                    if (current !== item) return@ui
                    day = list
                    if (list.isEmpty() && account != null) note = Epg.known(row)
                    else if (list.isEmpty()) Epg.load(app, row) { if (current === item) { note = it; guide() } }
                    guide()
                }
            }
        }, GUIDE, SystemClock.uptimeMillis() + 300)
    }

    // --- television ---

    private var day = emptyList<Programme>()
    private var note = ""
    private var favourite = false
    /** The last channel that was really watched, and whether Back should return to it. */
    private var previous = -1
    private var backWorks = false

    private fun guide() {
        val at = System.currentTimeMillis()
        val list = day.filter { it.end > at }
        val now = list.firstOrNull()?.takeIf { it.start <= at }
        ui.programme.text = if (now != null) "${hours(now)}   ${now.title}" else note.ifEmpty { tr(R.string.guide_none) }
        ui.bar.show(now?.part(at) ?: 0f)
        ui.next.text = list.drop(if (now != null) 1 else 0).take(2).joinToString("  ·  ") { "${hour(it.start)} ${it.title}" }.let { if (it.isEmpty()) "" else tr(R.string.then, it) }
    }

    private fun switchTo(i: Int) {
        val n = PlayQueue.size
        if (n == 0) return finish()
        val to = ((i % n) + n) % n
        if (to == PlayQueue.index) return peek()
        // Channels only passed while switching do not count as previous.
        val seen = watched + if (playingFrom > 0) SystemClock.elapsedRealtime() - playingFrom else 0
        if (previous < 0 || seen > 5_000) previous = PlayQueue.index
        backWorks = previous != to
        go(to)
    }

    private fun previousChannel() {
        if (previous < 0 || previous == PlayQueue.index) return Toast.makeText(this, tr(R.string.no_previous), Toast.LENGTH_SHORT).show()
        val to = previous
        previous = PlayQueue.index
        backWorks = false
        ui.show(PlayerUi.Mode.HIDDEN)
        go(to)
    }

    private fun toggleFavourite() {
        val i = current?.let { it.show ?: it.item } ?: return
        favourite = !favourite
        val on = favourite
        app.write { app.db.setFavourite(i.key, on); app.ui { app.changed(); Play.said(app, on) } }
        controls()
    }

    private fun allGuide() { GuideActivity.open(this, current?.item?.id ?: -1); finish() }

    private fun dayPanel() {
        val at = System.currentTimeMillis()
        val rows = arrayListOf(Choice(tr(R.string.day_guide)))
        for (x in day) rows += Choice("${hour(x.start)}  ${x.title}", x.start <= at && x.end > at) {
            val b = AlertDialog.Builder(this).setTitle(x.title).setMessage("${hours(x)}\n\n${x.text.ifEmpty { tr(R.string.description_none) }}")
            current?.item?.takeIf { x.start > System.currentTimeMillis() }?.let { i -> Play.reminder(this, i.key, i.name, x.title, x.start, x.end).let { (name, act) -> b.setPositiveButton(name) { _, _ -> act() } } }
            b.show()
        }
        if (day.isEmpty()) rows += Choice(tr(R.string.guide_none))
        rows += Choice(tr(R.string.guide_all), false) { allGuide() }
        ui.panel(rows)
    }

    // --- episodes ---

    private val hasNext get() = !PlayQueue.isLive && PlayQueue.index + 1 < PlayQueue.size

    /** The viewer chose the episode, so the pause from the previous one no longer applies to it. */
    private fun choose(i: Int) { paused = false; PlayQueue.ask = true; PlayQueue.restart = false; go(i) }

    private fun episodes(season: Int) {
        val all = (0 until PlayQueue.size).mapNotNull { i -> PlayQueue.peek(i)?.let { i to it } }.filter { it.second.part != null }
        val seasons = all.map { it.second.part!!.season }.distinct()
        val mine = all.filter { it.second.part!!.season == season }
        val total = SeasonsView.total(all.map { it.second.part!! })
        val count = SeasonsView.count(mine.map { it.second.part!! })
        app.read {
            val states = app.db.states(mine.map { it.second.key })
            app.ui {
                if (player == null) return@ui
                val tiles = ArrayList<EpisodeTile>()
                val s = seasons.indexOf(season)
                fun other(n: Int, title: String) { tiles += EpisodeTile(Item(0, 0, Kind.SERIES, title, "", 0, 0, 0f, "", "", "", "", "", "", false, 0, 0, 0, false, "", emptyList(), -1), tr(R.string.show_episodes), false) { episodes(n); ui.focusEpisodes() } }
                if (s > 0) other(seasons[s - 1], "‹ ${SeasonsView.name(seasons[s - 1])}")
                for ((i, x) in mine) {
                    val part = x.part!!
                    val (pos, dur, seen) = states[x.key] ?: Triple(0L, 0L, false)
                    val now = i == PlayQueue.index
                    val at = if (now) position() else pos
                    val e = Episode(part.season, part.number, part.title, part.url, part.key, "", "", at, if (now) player!!.duration.coerceAtLeast(0) else dur, seen, image = part.image)
                    tiles += EpisodeTile(SeasonsView.asItem(e, x.show, count, total), if (now) tr(R.string.playing_now) else SeasonsView.note(e), now) {
                        if (now) ui.show(PlayerUi.Mode.HIDDEN) else { ui.show(PlayerUi.Mode.HIDDEN); choose(i) }
                    }
                }
                if (s < seasons.size - 1) other(seasons[s + 1], "${SeasonsView.name(seasons[s + 1])} ›")
                ui.episodes("${SeasonsView.name(season)} (${mine.size})", tiles)
            }
        }
    }

    /** "Cancel" on the card: this episode plays to the end and nothing starts after it. */
    private var cardOff = false

    private fun nextCard() {
        val p = player ?: return
        val left = p.duration - p.currentPosition
        if (!hasNext || cardOff || !p.playWhenReady || !app.settings.autoNext || seeker.active || p.duration < 120_000 || left > 15_000 || p.playbackState != Player.STATE_READY) {
            if (ui.cardOpen) ui.closeCard()
            return
        }
        val secs = (left - 5_000 + 999) / 1000
        if (secs <= 0) return advance()
        val next = PlayQueue.peek(PlayQueue.index + 1) ?: return
        ui.card(tr(R.string.next_in, secs), listOf(pl.szybkatv.core.EpisodeText.shown(next.episode), next.part?.title.orEmpty()).filter { it.isNotEmpty() }.joinToString("  ·  "),
            tr(R.string.play_now) to ::advance, tr(R.string.cancel) to { cardOff = true; ui.closeCard() })
    }

    /** End of a film or an episode. */
    private fun next() { if (hasNext && app.settings.autoNext && !cardOff) advance() else finish() }

    /** End of an episode: it stays as watched and the next one starts, also from the following season. */
    private fun advance() {
        val item = current ?: return
        val dur = player?.duration ?: 0
        if (dur > 0) { store(item, dur, dur); if (!marked) markPlayed() }
        current = null
        PlayQueue.ask = false
        go(PlayQueue.index + 1)
    }

    // --- pause and seeking ---

    private fun togglePause(play: Boolean = player?.playWhenReady == false) {
        val p = player ?: return
        seeker.commit()
        paused = !play
        muted = false
        p.playWhenReady = play
        if (!play) { save(); ui.closeCard() }
        else if (p.playbackState == Player.STATE_ENDED) return next()
        // The connection attempts ran out during a pause, so Play starts them again.
        else if (p.playbackState == Player.STATE_IDLE && current != null && app.vpn.connected) { retries = 0; reopen(0) }
        if (ui.mode == PlayerUi.Mode.FULL) { controls(); touch() } else if (play) peek() else full()
    }

    private fun jump(by: Long) {
        val p = player ?: return
        if (!p.isCurrentMediaItemSeekable) return Toast.makeText(this, tr(R.string.no_seeking), Toast.LENGTH_SHORT).show()
        seeker.by(by, position()); touch()
    }

    /** Repeats of a held key change nothing: [Seeker] moves with the frames of the screen. */
    private fun seekKey(forward: Boolean, down: Boolean, first: Boolean) {
        val p = player ?: return
        if (!down) return seeker.release()
        if (!first) return touch()
        if (!seeker.active) {
            if (p.playbackState == Player.STATE_IDLE || p.duration <= 0 && !p.isCurrentMediaItemSeekable) return
            if (!p.isCurrentMediaItemSeekable) {
                ui.say(tr(R.string.no_seeking_dot))
                handler.postDelayed({ if (p.playbackState == Player.STATE_READY) ui.say("") }, 2500)
                return
            }
        }
        peek()
        seeker.press(forward, position())
    }

    /** The release of a key does not come to a screen covered by something else. */
    override fun onWindowFocusChanged(on: Boolean) { super.onWindowFocusChanged(on); if (!on && player != null) seeker.release() }

    private fun blocked() = when (app.vpn.state) {
        Vpn.State.CHECKING -> tr(R.string.vpn_checking)
        Vpn.State.NOT_SURFSHARK -> tr(R.string.vpn_not_surfshark)
        Vpn.State.OTHER_VPN -> tr(R.string.vpn_remove_other)
        Vpn.State.NOT_INSTALLED -> tr(R.string.vpn_not_installed)
        else -> tr(R.string.vpn_disconnected_note)
    }

    private fun menu() {
        AlertDialog.Builder(this).setItems(arrayOf(tr(R.string.picture_fit), tr(R.string.reconnect), tr(R.string.network_30))) { _, i ->
            if (i == 1) { retries = 0; reopen(0) }
            else if (i == 2) network()
            else view.resizeMode = when (view.resizeMode) {
                AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
        }.show()
    }

    // --- remote ---

    private fun back() {
        when {
            ui.asking -> finish()
            seeker.active -> seeker.cancel()
            ui.channels.isOpen -> ui.channels.close()
            ui.panelOpen -> { ui.closePanel(); touch() }
            ui.cardOpen -> { cardOff = true; ui.closeCard() }
            ui.mode == PlayerUi.Mode.FULL -> { ui.show(PlayerUi.Mode.HIDDEN); if (!PlayQueue.isLive && player?.playWhenReady == false) finish() }
            // One return to the previous channel; the next Back always exits.
            PlayQueue.isLive && backWorks -> previousChannel()
            else -> finish()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        if (down) ui.held = !first
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> { if (first) backDown = true else if (!down && backDown) { backDown = false; back() }; return true }
            KeyEvent.KEYCODE_MENU -> { if (first) menu(); return true }
        }
        // The rest of a press that closed the list must not do anything underneath.
        if (event.keyCode == spent) { if (!down) spent = 0; if (!first) return true }
        spent = 0
        if (ui.channels.isOpen && listKey(event.keyCode, down, first)) return true
        if (ui.cardOpen && event.keyCode in PAUSING) { mediaKey(event.keyCode, down, first); return true }
        if (ui.asking || ui.panelOpen || ui.cardOpen) { touch(); return super.dispatchKeyEvent(event) }
        if (PlayQueue.isLive) { if (channelKey(event, down, first)) return true } else if (mediaKey(event.keyCode, down, first)) return true
        if (ui.mode == PlayerUi.Mode.FULL) { touch(); return super.dispatchKeyEvent(event) }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (first) okPending = true
                else if (!down && okPending) {
                    okPending = false
                    if (digits.isNotEmpty()) jumpTo.run() else if (PlayQueue.isLive) full() else togglePause()
                }
                return true
            }
            KeyEvent.KEYCODE_GUIDE -> { if (first) allGuide(); return true }
            KeyEvent.KEYCODE_INFO -> { if (first) full(); return true }
        }
        return if (PlayQueue.isLive) liveKey(event, down, first) else vodKey(event, down, first)
    }

    private var backDown = false
    /** The key whose press closed the list of channels, until it is released. */
    private var spent = 0

    /** Up and down choose, OK turns the channel on, left closes. Digits and channel keys close the list and work as always. */
    private fun listKey(key: Int, down: Boolean, first: Boolean): Boolean {
        when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> if (down) ui.channels.move(-1, held = !first)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) ui.channels.move(1, held = !first)
            KeyEvent.KEYCODE_DPAD_RIGHT -> {}
            KeyEvent.KEYCODE_DPAD_LEFT -> if (first) { spent = key; ui.channels.close() }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (first) { spent = key; ui.channels.close(); switchTo(ui.channels.at) }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_LAST_CHANNEL, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_INFO,
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { if (first) ui.channels.close(); return false }
            else -> return false
        }
        return true
    }

    private fun channelList() {
        val all = PlayQueue.channels ?: return
        if (all.size < 2) return peek()
        handler.removeCallbacks(jumpTo); digits = ""
        handler.removeCallbacks(hide)
        ui.show(PlayerUi.Mode.HIDDEN)
        ui.channels.open(all, PlayQueue.index)
    }

    /** Playback keys work with the controls open too. */
    private fun mediaKey(key: Int, down: Boolean, first: Boolean): Boolean {
        when (key) {
            KeyEvent.KEYCODE_MEDIA_REWIND -> seekKey(false, down, first)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seekKey(true, down, first)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> if (first) togglePause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (first) togglePause(true)
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (first) togglePause(false)
            KeyEvent.KEYCODE_MEDIA_STOP -> if (first) finish()
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (first && hasNext) choose(PlayQueue.index + 1)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (first && PlayQueue.index > 0) choose(PlayQueue.index - 1)
            else -> return false
        }
        return true
    }

    private fun vodKey(event: KeyEvent, down: Boolean, first: Boolean): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> seekKey(false, down, first)
            KeyEvent.KEYCODE_DPAD_RIGHT -> seekKey(true, down, first)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (first) full()
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    private fun channelKey(event: KeyEvent, down: Boolean, first: Boolean): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> if (down) switchTo(PlayQueue.index + 1)
            KeyEvent.KEYCODE_CHANNEL_DOWN -> if (down) switchTo(PlayQueue.index - 1)
            KeyEvent.KEYCODE_LAST_CHANNEL -> if (first) previousChannel()
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (first && digits.length < 6) {
                digits += event.keyCode - KeyEvent.KEYCODE_0
                ui.channel.text = digits
                peek()
                handler.removeCallbacks(jumpTo)
                handler.postDelayed(jumpTo, 1500)
            }
            else -> return false
        }
        return true
    }

    private fun liveKey(event: KeyEvent, down: Boolean, first: Boolean): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (down) switchTo(PlayQueue.index + 1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) switchTo(PlayQueue.index - 1)
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (first) peek(); if (down && event.isLongPress) previousChannel() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (first) channelList()
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    private val jumpTo = Runnable { jumpToDigits() }

    private fun jumpToDigits() {
        handler.removeCallbacks(jumpTo)
        val n = digits.toIntOrNull() ?: 0
        digits = ""
        if (n in 1..PlayQueue.size) switchTo(n - 1) else current?.let { ui.channel.text = "${PlayQueue.index + 1}   ${it.title}" }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val CHANNEL = 15_000L
        val SUBTITLE_SP = floatArrayOf(15f, 20f, 26f)
        /** They also work when the next episode card has focus. */
        val PAUSING = setOf(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_STOP)
        val RETRY = Any(); val GUIDE = Any()
    }
}
