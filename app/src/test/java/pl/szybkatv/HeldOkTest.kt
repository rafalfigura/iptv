package pl.szybkatv

import android.app.Activity
import android.app.AlertDialog
import android.view.KeyEvent
import android.view.KeyEvent.*
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import pl.szybkatv.ui.ignoreHeldOk

/** The first menu item is sometimes a removal, so releasing a held OK must not select it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HeldOkTest {
    /** Robolectric does not lay out the window by itself, and a list without rows has nothing to select. */
    private fun ready(list: android.widget.ListView) {
        list.isFocusableInTouchMode = true
        fun lay() { list.measure(android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.EXACTLY)); list.layout(0, 0, 600, 400) }
        lay(); list.requestFocusFromTouch(); list.setSelection(0); lay(); ShadowLooper.idleMainLooper()
        assertEquals(0, list.selectedItemPosition)
    }

    @Test fun releaseAndRepeatsChooseNothing() {
        var chosen = -1
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val dialog = AlertDialog.Builder(a).setItems(arrayOf("Usuń", "Szczegóły")) { _, n -> chosen = n }.show().also { it.ignoreHeldOk() }
        ShadowLooper.idleMainLooper()
        val list = dialog.listView
        ready(list)
        fun key(action: Int, repeat: Int = 0) { dialog.dispatchKeyEvent(KeyEvent(0, 0, action, KEYCODE_DPAD_CENTER, repeat)); ShadowLooper.idleMainLooper() }
        for (n in 5..12) key(ACTION_DOWN, n)
        key(ACTION_UP)
        assertEquals(-1, chosen); assertEquals(true, dialog.isShowing)
        key(ACTION_DOWN); key(ACTION_UP)
        assertEquals(0, chosen)
    }
}
