package pl.szybkatv

import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.view.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Vpn
import pl.szybkatv.ui.PlayQueue
import pl.szybkatv.ui.Playable
import pl.szybkatv.ui.PlayerActivity
import pl.szybkatv.ui.PlayerUi
import pl.szybkatv.ui.hour
import java.lang.reflect.Proxy
import java.time.Duration

/** The viewer's pause survives a VPN break, errors and leaving for a moment, and the next episode does not start by itself when nobody is watching. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "w960dp-h540dp-land-xhdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class PauseTest {
    /** A player without network and decoders: remembers only the state the screen asks about. */
    private class Fake {
        var play = false; var state = Player.STATE_READY; var pos = 100_000L; var dur = 1_000_000L; var opened = 0
        val it = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { p, m, a ->
            when (m.name) {
                "getPlayWhenReady" -> play
                "setPlayWhenReady" -> { play = a!![0] as Boolean; null }
                "play" -> { play = true; null }
                "pause" -> { play = false; null }
                "prepare" -> { opened++; state = Player.STATE_READY; null }
                "stop" -> { state = Player.STATE_IDLE; null }
                "getPlaybackState" -> state
                "getCurrentPosition" -> pos
                "seekTo" -> { pos = a!!.last() as Long; null }
                "setMediaSource" -> { (a!!.getOrNull(1) as? Long)?.let { x -> pos = x }; null }
                "getDuration" -> dur
                "isCurrentMediaItemSeekable" -> true
                "getCurrentTracks" -> Tracks.EMPTY
                "getVideoSize" -> VideoSize.UNKNOWN
                "getCurrentTimeline" -> Timeline.EMPTY
                "getTrackSelectionParameters" -> TrackSelectionParameters.DEFAULT
                "hashCode" -> System.identityHashCode(p); "equals" -> p === a!![0]; "toString" -> "Fake"
                else -> when (m.returnType) { java.lang.Boolean.TYPE -> false; Integer.TYPE -> 0; java.lang.Long.TYPE -> 0L; java.lang.Float.TYPE -> 1f; else -> null }
            }
        } as ExoPlayer
    }

    private val app = RuntimeEnvironment.getApplication() as App
    private lateinit var control: ActivityController<PlayerActivity>
    private lateinit var a: PlayerActivity
    private lateinit var fake: Fake

    private fun settle(ms: Long = 0) { repeat(8) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idle() }; if (ms > 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); repeat(8) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idle() } } }
    /** A database read can be slow until the classes load. */
    private fun ready() { repeat(40) { settle(); if (field("current").get(a) != null) return }; fail("nic nie gra") }
    private fun field(n: String) = PlayerActivity::class.java.getDeclaredField(n).apply { isAccessible = true }
    private val real get() = field("player").get(a) as ExoPlayer?
    private val listener get() = field("listener").get(a) as Player.Listener
    private val ui get() = field("ui").get(a) as PlayerUi
    private fun vpn(on: Boolean) {
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, if (on) Vpn.State.CONFIRMED else Vpn.State.DISCONNECTED)
        app.onLink?.invoke(); settle(100)
    }
    private fun press(code: Int) { a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)); settle() }
    private fun ended() { fake.state = Player.STATE_ENDED; fake.pos = fake.dur; listener.onPlaybackStateChanged(Player.STATE_ENDED); settle(100) }

    /** Puts a fake in place of the real player, as if an episode were already playing. */
    private fun swap() { real?.release(); fake = Fake().also { it.play = true }; field("player").set(a, fake.it) }

    @Before fun start() {
        PlayQueue.vod((1..4).map { n -> Playable("Serial · S1 O$n", "http://127.0.0.1:9/$n.mkv", "1:e:$n", "", "", parentKey = "1:s:1", episode = "S1 O$n", part = Episode(1, n, "Odcinek $n", "", "1:e:$n", "", "", 0, 0, false)) }, 0, ask = false)
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        control = Robolectric.buildActivity(PlayerActivity::class.java).setup(); a = control.get(); ready()
        swap()
    }
    @After fun stop() { control.pause().stop().destroy() }

    @Test fun playsAtOnceFromTheTile() { control.pause().stop().destroy(); control = Robolectric.buildActivity(PlayerActivity::class.java).setup(); a = control.get(); ready(); assertTrue(real!!.playWhenReady) }

    @Test fun pauseSurvivesVpnBreak() {
        press(KeyEvent.KEYCODE_MEDIA_PAUSE); assertFalse(fake.play)
        vpn(false); vpn(true)
        assertEquals("otwarte ponownie", 1, fake.opened); assertEquals("w tym samym miejscu", 100_000L, fake.pos); assertFalse("pauza zostaje", fake.play)
        press(KeyEvent.KEYCODE_MEDIA_PLAY); assertTrue(fake.play)
        vpn(false); vpn(true); assertTrue("bez pauzy gra dalej", fake.play)
    }

    /** 1000 seconds long and at 100, so it ends in 15 minutes. */
    @Test fun showsWhenItEnds() {
        fun ends(left: Long) = "koniec o ${hour(System.currentTimeMillis() + left)}"
        val before = ends(900_000); press(KeyEvent.KEYCODE_MEDIA_PAUSE); settle(1_000)
        assertTrue("${ui.end.text}", ui.end.isShown && "${ui.end.text}" in listOf(before, ends(900_000)))
        fake.dur = -1; settle(2_000); assertEquals("", "${ui.end.text}")
    }

    @Test fun pauseSurvivesErrorAndRetry() {
        press(KeyEvent.KEYCODE_DPAD_CENTER); assertFalse(fake.play)
        fake.state = Player.STATE_IDLE
        listener.onPlayerError(PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)); settle(5_000)
        assertEquals(1, fake.opened); assertFalse(fake.play)
        // When the attempts run out, Play connects again.
        repeat(3) { fake.state = Player.STATE_IDLE; listener.onPlayerError(PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)); settle(5_000) }
        val before = fake.opened; assertEquals(Player.STATE_IDLE, fake.state)
        press(KeyEvent.KEYCODE_MEDIA_PLAY); settle(100); assertEquals(before + 1, fake.opened); assertTrue(fake.play)
    }

    @Test fun comesBackPausedAtTheSamePlace() {
        fake.pos = 20_000 // too early for a database write, and the place must stay anyway
        control.pause().stop(); assertNull(real); settle()
        control.start().resume(); settle(300)
        assertEquals(20_000L, real!!.currentPosition); assertFalse(real!!.playWhenReady); assertEquals(PlayerUi.Mode.FULL, ui.mode)
        swap(); fake.play = false; settle(10_000); assertEquals("sterowanie nie znika", PlayerUi.Mode.FULL, ui.mode)
        press(KeyEvent.KEYCODE_MEDIA_PLAY); assertTrue(fake.play)
    }

    @Test fun questionAboutResumingStays() {
        app.db.saveProgress("1:e:2", 400_000, 1_000_000)
        press(KeyEvent.KEYCODE_MEDIA_PAUSE); press(KeyEvent.KEYCODE_MEDIA_NEXT); settle(100); assertTrue(ui.asking)
        control.pause().stop(); control.start().resume(); settle(100); assertTrue("po powrocie pyta dalej", ui.asking)
        press(KeyEvent.KEYCODE_DPAD_CENTER); a.window.currentFocus?.performClick(); settle(100)
        assertFalse(ui.asking); assertTrue("odpowiedź zdejmuje pauzę", real!!.playWhenReady); assertEquals(400_000L, real!!.currentPosition)
    }

    @Test fun nextEpisodeWaitsForTheViewer() {
        fake.pos = fake.dur - 4_000; press(KeyEvent.KEYCODE_MEDIA_PAUSE); settle(3_000)
        assertEquals("pauza w ostatnich sekundach", 0, PlayQueue.index); assertFalse(ui.cardOpen)
        ended(); assertEquals("koniec na pauzie", 0, PlayQueue.index); assertFalse(a.isFinishing)
        press(KeyEvent.KEYCODE_MEDIA_PLAY); settle(100); assertEquals("Odtwórz rusza dalej", 1, PlayQueue.index); assertTrue(fake.play)
    }

    /** The next episode card has focus, but Pause on the remote works then too. */
    @Test fun pauseWorksOverTheCard() {
        fake.pos = fake.dur - 12_000; settle(600); assertTrue(ui.cardOpen)
        press(KeyEvent.KEYCODE_MEDIA_PAUSE); settle(600); assertFalse(fake.play); assertFalse(ui.cardOpen)
        fake.pos = fake.dur - 3_000; settle(1_000); assertEquals(0, PlayQueue.index)
    }

    @Test fun nextEpisodeStillFollows() {
        ended(); assertEquals(1, PlayQueue.index); assertTrue(fake.play)
        fake.state = Player.STATE_READY; fake.pos = fake.dur - 4_000; settle(1_000); assertEquals(2, PlayQueue.index); assertTrue(fake.play)
        press(KeyEvent.KEYCODE_MEDIA_PAUSE); press(KeyEvent.KEYCODE_MEDIA_NEXT); settle(100); assertEquals(3, PlayQueue.index); assertTrue("wybór odcinka zdejmuje pauzę", fake.play)
    }

    /** Sound taken by another app is not the viewer's pause: one press keeps playing. */
    @Test fun lostFocusIsNotThePauseOfTheViewer() {
        fake.play = false; listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        vpn(false); vpn(true); assertFalse("samo nie zabiera dźwięku z powrotem", fake.play)
        press(KeyEvent.KEYCODE_DPAD_CENTER); assertTrue(fake.play)
        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        vpn(false); vpn(true); assertTrue(fake.play)
    }

    private fun hdmi(on: Boolean) { app.sendBroadcast(Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG).putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, if (on) 1 else 0)); settle() }

    @Test fun screenTurnedOffPauses() {
        hdmi(false); settle(1_000); hdmi(true); settle(5_000); assertTrue("zmiana trybu obrazu", fake.play)
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); hdmi(false); settle(1_000); hdmi(true); settle(5_000); assertTrue(fake.play)
        hdmi(false); settle(4_000); assertFalse("telewizor wyłączony", fake.play)
        hdmi(true); settle(5_000); assertFalse("po włączeniu czeka na widza", fake.play)
    }
}
