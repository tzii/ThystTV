package com.github.andreyasadchy.xtra.ui.following.videos

import android.app.Application
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.view.children
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.ContinueWatchingItem
import com.github.andreyasadchy.xtra.ui.UiTestRender
import com.github.andreyasadchy.xtra.ui.common.ProtectedChannel
import com.github.andreyasadchy.xtra.ui.common.SpoilerShield
import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldRules
import com.github.andreyasadchy.xtra.ui.view.MarginItemDecoration
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28], qualifiers = "w360dp-h800dp-mdpi")
class ContinueWatchingAdapterTest {
    private val activity by lazy {
        Robolectric.buildActivity(AppCompatActivity::class.java).apply { get().setTheme(R.style.BaseDarkTheme) }.setup().get()
    }
    private val resumed = mutableListOf<String?>()
    private val dismissed = mutableListOf<Long>()
    private val row = ContinueWatchingRowAdapter({ resumed += it.id }, { dismissed += it })

    @Before fun setup() = activity.prefs().edit { clear() }

    private fun item(id: Long, hideProgress: Boolean = false, channelId: String = "c1") = ContinueWatchingItem(
        Video(
            id = id.toString(), channelId = channelId, channelLogin = "caster", channelName = "Caster", title = "Secret result $id",
            thumbnailURL = "https://example.test/t.jpg", durationSeconds = 3 * 3600,
        ),
        positionMs = 45 * 60_000L, hideProgress = hideProgress,
    )

    private fun settle() = repeat(3) {
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(root.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(root.resources.displayMetrics.heightPixels, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun show(vararg items: ContinueWatchingItem, columns: Int = 1): RecyclerView {
        val list = RecyclerView(activity).apply {
            layoutManager = GridLayoutManager(activity, columns).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int) = if (position < row.itemCount) columns else 1
                }
            }
            adapter = ConcatAdapter(row, Cells())
        }
        activity.setContentView(list)
        row.submit(items.toList())
        settle()
        return list
    }

    private fun RecyclerView.cards() = findViewById<RecyclerView>(R.id.continueWatchingCards)
    private fun View.text(id: Int) = findViewById<TextView>(id).text.toString()

    @Test fun `a card shows the time left and resumes with one tap`() {
        val card = show(item(1)).cards().getChildAt(0)
        assertEquals("Secret result 1", card.text(R.id.title))
        assertEquals("Caster", card.text(R.id.username))
        assertEquals("Remaining 2h 15m", card.text(R.id.remaining))
        assertEquals(View.VISIBLE, card.findViewById<View>(R.id.progressBar).visibility)
        assertEquals(View.GONE, card.findViewById<View>(R.id.spoilerReveal).visibility)
        card.performClick()
        assertEquals(listOf<String?>("1"), resumed)
        val node = card.createAccessibilityNodeInfo()
        assertEquals(activity.getString(R.string.resume), node.actionList.single { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK }.label)
    }

    @Test fun `Spoiler Shield hides the title, preview and progress until revealed`() {
        SpoilerShield.saveRules(activity.prefs(), SpoilerShieldRules(channels = listOf(ProtectedChannel(id = "c1"))))
        val list = show(item(1), item(2, channelId = "c2"))
        fun card(position: Int) = list.cards().findViewHolderForAdapterPosition(position)!!.itemView
        assertEquals(activity.getString(R.string.spoiler_shield_title_hidden), card(0).text(R.id.title))
        assertTrue(card(0).findViewById<android.widget.ImageView>(R.id.thumbnail).drawable is ColorDrawable)
        assertEquals(View.GONE, card(0).findViewById<View>(R.id.progressBar).visibility)
        assertEquals("", card(0).text(R.id.remaining))
        assertEquals("other channels are untouched", "Remaining 2h 15m", card(1).text(R.id.remaining))
        card(0).findViewById<View>(R.id.spoilerReveal).performClick()
        settle()
        assertEquals("Secret result 1", card(0).text(R.id.title))
        assertEquals("Remaining 2h 15m", card(0).text(R.id.remaining))
    }

    @Test fun `hiding only previews still hides how long the VoD is`() {
        SpoilerShield.saveRules(activity.prefs(), SpoilerShieldRules(channels = listOf(ProtectedChannel(id = "c1"))))
        activity.prefs().edit { putBoolean(C.SPOILER_SHIELD_HIDE_TITLES, false) }
        val card = show(item(1)).cards().getChildAt(0)
        assertEquals("Secret result 1", card.text(R.id.title))
        assertEquals("", card.text(R.id.remaining))
        assertEquals(View.GONE, card.findViewById<View>(R.id.progressBar).visibility)
    }

    @Test fun `spoiler-free VoDs keep the title but not the progress`() {
        val card = show(item(1, hideProgress = true)).cards().getChildAt(0)
        assertEquals("Secret result 1", card.text(R.id.title))
        assertEquals("", card.text(R.id.remaining))
        assertEquals(View.GONE, card.findViewById<View>(R.id.progressBar).visibility)
    }

    @Test fun `the row disappears with its last card`() {
        val list = show(item(1))
        assertEquals(1, row.itemCount)
        row.submit(emptyList())
        settle()
        assertEquals(0, row.itemCount)
        assertFalse(list.children.any { it.id == R.id.continueWatchingRow })
    }

    @Test fun `the row spans the grid and leaves the columns below it aligned`() {
        val list = show(item(1), item(2), item(3), columns = 3)
        list.addItemDecoration(MarginItemDecoration(6, 3))
        settle()
        assertEquals(list.width, list.children.first { it.id == R.id.continueWatchingRow }.width)
        val margins = (1..3).map { list.layoutManager!!.getRightDecorationWidth(list.findViewHolderForAdapterPosition(it)!!.itemView) }
        assertEquals(listOf(6, 6, 0), margins)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the row renders on a phone`() {
        UiTestRender.save(show(item(1), item(2), item(3)), "continue-watching-phone")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w800dp-h360dp-land-mdpi")
    fun `landscape uses narrower cards`() {
        val list = show(item(1), item(2), item(3), item(4), item(5), columns = 2)
        assertEquals(200, list.cards().getChildAt(0).width)
        UiTestRender.save(list, "continue-watching-landscape")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-land-mdpi")
    fun `a tablet uses wider cards`() {
        val list = show(item(1), item(2), item(3), item(4), item(5), columns = 3)
        assertEquals(280, list.cards().getChildAt(0).width)
        UiTestRender.save(list, "continue-watching-tablet")
    }

    private class Cells : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 6
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(TextView(parent.context).apply {
                text = "Video"
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200)
            }) {}
    }
}
