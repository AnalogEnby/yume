package com.yume.app

import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.yume.app.ui.blockCanvasTouches
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A toolbar button must take a pen's tap, which (unlike a finger's) is full of move events. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PenTapTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun tap(activity: Activity, tool: Int, moves: Int) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val t0 = SystemClock.uptimeMillis()
        fun send(action: Int, k: Int) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = 100f + k; y = 100f; pressure = 0.2f + 0.1f * k; size = 0.1f })
            val e = MotionEvent.obtain(t0, t0 + 8L * k, action, 1, props, c, 0, 0, 1f, 1f, 1, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
            activity.dispatchTouchEvent(e)
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0)
        for (k in 1..moves) send(MotionEvent.ACTION_MOVE, k)
        send(MotionEvent.ACTION_UP, moves + 1)
    }

    @Test fun penAndFingerTapsBothClick() {
        var clicks = 0
        rule.setContent {
            Box(Modifier.fillMaxSize().blockCanvasTouches()) {
                Box(Modifier.fillMaxSize().clickable { clicks++ })
            }
        }
        rule.runOnIdle { tap(rule.activity, MotionEvent.TOOL_TYPE_FINGER, 0) }
        rule.runOnIdle { assertEquals("finger", 1, clicks) }
        rule.runOnIdle { tap(rule.activity, MotionEvent.TOOL_TYPE_STYLUS, 3) }
        rule.runOnIdle { assertEquals("pen", 2, clicks) }
    }
}
