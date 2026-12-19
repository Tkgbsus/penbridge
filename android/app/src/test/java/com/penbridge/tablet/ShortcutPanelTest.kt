package com.penbridge.tablet

import android.view.MotionEvent
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShortcutPanelTest {
    @Test
    fun replacingShortcutsReleasesTheOriginalToggleAndHoldOnce() {
        val events = mutableListOf<String>()
        val panel = ShortcutPanel(
            RuntimeEnvironment.getApplication(),
            { s, action -> events.add("${s.keys}:$action") }, {}, {},
        )
        val list = mutableListOf(Shortcut("Ctrl", "ctrl", "toggle"), Shortcut("Space", "space", "hold"))
        panel.setShortcuts(list)
        val column = panel.getChildAt(0) as LinearLayout
        fun touch(index: Int, action: Int) {
            val button = column.getChildAt(index)
            button.layout(0, 0, 100, 100)
            val e = MotionEvent.obtain(0, 0, action, 10f, 10f, 0)
            button.dispatchTouchEvent(e)
            e.recycle()
        }
        touch(0, MotionEvent.ACTION_DOWN)
        touch(0, MotionEvent.ACTION_UP)
        touch(1, MotionEvent.ACTION_DOWN)
        assertEquals(listOf("ctrl:down", "space:down"), events)
        list.clear()
        panel.setShortcuts(list)
        panel.releaseAll()
        assertEquals(listOf("ctrl:up", "space:up"), events.drop(2).sorted())
    }
}
