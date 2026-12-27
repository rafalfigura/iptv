package pl.szybkatv.ui

import android.os.SystemClock
import android.view.View
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import pl.szybkatv.core.Seek
import kotlin.math.abs
import kotlin.math.exp

/**
 * Seeking with the remote. A short press moves by a fixed step and quick presses add up to one jump. A held key glides
 * over the film: the film stops, and every now and then it shows a single frame from the place being passed.
 * The frames come from the player itself, so they need neither a second connection to the account nor a second decoder.
 */
class Seeker(private val view: View, private val player: () -> ExoPlayer?, private val draw: () -> Unit, /** Called with the place the film really goes to. */ private val done: (Long) -> Unit) {
    /** Where the film is going to be; -1 when nobody is seeking. */
    var target = -1L
        private set
    /** The target as drawn: it follows [target] smoothly. */
    var shown = 0f
        private set
    /** Where the film was before seeking. */
    var from = 0L
        private set
    val active get() = target >= 0
    /** The film is stopped by gliding and not by the viewer. */
    var stopped = false
        private set
    /** Off after an error while gliding: the server does not like being asked so often. */
    private var frames = true

    private var held = 0
    private var heldFrom = 0L
    private var last = 0L
    private var play = false
    /** The place of the last requested frame, when it was requested and whether it is already on the screen. */
    private var asked = -1L
    private var askedAt = 0L
    private var seen = false

    fun press(forward: Boolean, position: Long) {
        begin(position)
        held = if (forward) 1 else -1
        heldFrom = SystemClock.uptimeMillis()
        move(Seek.step(forward))
    }

    fun release() { if (held != 0) { held = 0; settle() } }

    /** One step without holding, from a button on the screen. */
    fun by(step: Long, position: Long) { begin(position); move(step); settle() }

    private fun begin(position: Long) {
        view.removeCallbacks(commit)
        if (active) return
        target = position; from = position; shown = position.toFloat()
        asked = -1
        last = SystemClock.uptimeMillis()
        view.postOnAnimation(frame)
    }

    private fun move(step: Long) { target = Seek.target(target, step, player()?.duration ?: 0); draw() }

    /** A place already in memory opens at once; for any other the server gets one request after the last press. */
    private fun settle() {
        view.removeCallbacks(commit)
        val p = player() ?: return reset()
        if (stopped || target in p.currentPosition - Seek.BEHIND..p.bufferedPosition) commit() else view.postDelayed(commit, Seek.WAIT)
    }

    private val commit = Runnable { commit() }

    fun commit() {
        val p = player()
        if (!active || p == null) return reset()
        // The frame on the screen is already from this place, so the film goes on from it without asking the server again.
        val here = stopped && asked >= 0 && abs(asked - target) < Seek.NEAR && p.playbackState != Player.STATE_IDLE
        val at = if (here) asked else target
        if (!here) p.seekTo(at)
        finish(at)
    }

    /** Back: the film returns to where it was. */
    fun cancel() {
        if (!active) return
        if (asked >= 0) player()?.seekTo(from)
        finish(from)
    }

    private fun finish(at: Long) {
        val resume = stopped && play
        reset()
        if (resume) player()?.playWhenReady = true
        done(at)
    }

    /** Forgets seeking without moving the film. */
    fun reset() {
        view.removeCallbacks(commit); view.removeCallbacks(frame)
        target = -1; asked = -1; held = 0; stopped = false
    }

    /** Another item: maybe from another server. */
    fun restart() { reset(); frames = true }

    fun frameSeen() { seen = true }
    fun failed() { if (stopped) frames = false }

    private val frame = object : Runnable {
        override fun run() {
            val p = player()
            if (!active || p == null) return
            val now = SystemClock.uptimeMillis()
            val passed = (now - last).coerceIn(0, 100)
            last = now
            val glide = now - heldFrom - Seek.HOLD
            if (held != 0 && glide > 0) {
                if (!stopped) { stopped = true; play = p.playWhenReady; p.playWhenReady = false }
                target = Seek.target(target, (held * Seek.speed(glide, p.duration) * passed).toLong(), p.duration)
            }
            shown += (target - shown) * (1 - exp(-passed / 70f))
            if (stopped) preview(p, now)
            draw()
            view.postOnAnimation(this)
        }
    }

    /** The next frame is requested only when the previous one is visible, so that requests never queue up. */
    private fun preview(p: ExoPlayer, now: Long) {
        if (!frames || p.playbackState == Player.STATE_IDLE) return
        if (asked >= 0 && (now - askedAt < (if (seen) Seek.FRAME else Seek.PATIENCE) || abs(target - asked) < Seek.NEAR)) return
        asked = target; askedAt = now; seen = false
        p.seekTo(target)
    }
}
