package com.github.andreyasadchy.xtra.ui.player

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentPlayerBinding
import com.github.andreyasadchy.xtra.databinding.LayoutPlayerVodResumeBannerBinding
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [28], qualifiers = "w360dp-h720dp-mdpi")
class VodResumeBannerTouchTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()

    @After fun closeWindow() {
        activity.pause().stop().destroy()
    }

    @Test fun `resume and dismiss receive taps while empty space still reaches player gestures`() {
        val context = ContextThemeWrapper(activity.get(), R.style.BaseDarkTheme)
        val inflater = LayoutInflater.from(context)
        val player = FragmentPlayerBinding.inflate(inflater)
        player.playerLayout.layoutParams = FrameLayout.LayoutParams(360, 202)
        player.chatLayout.visibility = View.GONE
        val hits = mutableListOf<String>()
        player.dragView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) hits += "gesture"
            true
        }
        val banner = LayoutPlayerVodResumeBannerBinding.inflate(inflater, player.vodResumeBannerHost, true)
        player.vodResumeBannerHost.visibility = View.VISIBLE
        banner.vodResumeBannerMessage.text = context.getString(R.string.vod_resume_prompt_message, "1:23:45")
        banner.vodResumeBannerAccept.setOnClickListener { hits += "resume" }
        banner.vodResumeBannerDismiss.setOnClickListener { hits += "dismiss" }
        val root = player.root
        activity.get().setContentView(root)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        fun tap(x: Float, y: Float) {
            val downTime = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                try {
                    assertTrue(root.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        }
        for (button in listOf(banner.vodResumeBannerAccept, banner.vodResumeBannerDismiss)) {
            val bounds = Rect(0, 0, button.width, button.height)
            root.offsetDescendantRectToMyCoords(button, bounds)
            assertTrue("Button must fit inside the player: $bounds", !bounds.isEmpty && Rect(0, 0, 360, 202).contains(bounds))
            tap(bounds.exactCenterX(), bounds.exactCenterY())
        }
        tap(10f, 10f)
        assertEquals(listOf("resume", "dismiss", "gesture"), hits)
    }
}
