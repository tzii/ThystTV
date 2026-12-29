package com.github.andreyasadchy.xtra.ui.channel

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleRegistry
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.channel.about.ChannelAboutFragment
import com.github.andreyasadchy.xtra.ui.channel.about.ChannelPanelAdapter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class ChannelAdapterTeardownTest {
    private val activity = Robolectric.buildActivity(FragmentActivity::class.java).apply { get().setTheme(R.style.BaseDarkTheme) }.setup()
    private val containerId = View.generateViewId()

    @Before fun setup() {
        activity.get().setContentView(FrameLayout(activity.get()).apply { id = containerId })
    }

    @After fun teardown() {
        activity.pause().stop().destroy()
    }

    @Test fun `About releases its panel adapter with each view`() {
        val host = Fragment()
        activity.get().supportFragmentManager.beginTransaction().add(host, null).commitNow()
        val fragment = ChannelAboutFragment()
        repeat(2) {
            val root = fragment.onCreateView(LayoutInflater.from(activity.get()), null, null)
            val list = root.findViewById<RecyclerView>(R.id.recyclerView)
            val adapter = ChannelPanelAdapter(host)
            list.adapter = adapter
            ReflectionHelpers.setField(fragment, "panelAdapter", adapter)
            assertTrue(adapter.hasObservers())

            fragment.onDestroyView()

            assertNull(list.adapter)
            assertFalse("the adapter still refers to the closed list", adapter.hasObservers())
            assertNull(ReflectionHelpers.getField<Any?>(fragment, "panelAdapter"))
            assertNull(ReflectionHelpers.getField<Any?>(fragment, "_binding"))
        }
    }

    @Test fun `the channel pager leaves nothing on a fragment that outlives its view`() {
        // Not laid out, so the real adapter never creates its Hilt tabs.
        val host = PagerHost(laidOut = false) { fragment ->
            ChannelPagerAdapter(fragment, ChannelPagerFragmentArgs(null, null, null, null, false, null), listOf("0", "1"))
        }
        assertPagerReleased(host)
    }

    @Test fun `tabs, their state and the selected tab survive the back stack`() {
        // The same lifecycle and fragment manager as ChannelPagerAdapter, with plain tabs.
        val host = PagerHost(laidOut = true) { fragment ->
            object : FragmentStateAdapter(fragment.childFragmentManager, fragment.viewLifecycleOwner.lifecycle) {
                override fun getItemCount() = 3
                override fun createFragment(position: Int) = Tab()
            }
        }
        val tabs = assertPagerReleased(host) { pager ->
            pager.setCurrentItem(1, false)
            layout()
            host.childFragmentManager.fragments.toList().also { assertEquals(3, it.size) }
        }
        layout()
        assertEquals(1, host.pager.currentItem)
        val restored = host.childFragmentManager.fragments
        assertEquals(tabs.size, restored.size)
        tabs.forEach { tab -> assertSame(tab, restored.single { it.tag == tab.tag }) }
    }

    private fun <T> assertPagerReleased(host: PagerHost, beforeLeaving: (ViewPager2) -> T): T {
        val manager = activity.get().supportFragmentManager
        manager.beginTransaction().replace(containerId, host).commit()
        manager.executePendingTransactions()
        layout()
        val result = beforeLeaving(host.pager)
        val oldPager = host.pager
        manager.beginTransaction().replace(containerId, Fragment()).addToBackStack(null).commit()
        manager.executePendingTransactions()
        assertNull(host.view)
        assertEquals("the pager still listens to the fragment", host.observersWithoutPager, host.observers())
        manager.popBackStackImmediate()
        assertNotSame(oldPager, host.pager)
        return result
    }

    private fun assertPagerReleased(host: PagerHost) = assertPagerReleased(host) { }

    private fun layout() {
        shadowOf(Looper.getMainLooper()).idle()
        val container = activity.get().findViewById<View>(containerId)
        container.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, 400, 800)
        shadowOf(Looper.getMainLooper()).idle()
    }

    class PagerHost(private val laidOut: Boolean, private val createAdapter: (Fragment) -> FragmentStateAdapter) : Fragment() {
        lateinit var pager: ViewPager2
        var observersWithoutPager = 0

        fun observers() = (lifecycle as LifecycleRegistry).observerCount

        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
            pager = ViewPager2(requireContext()).apply { id = R.id.viewPager; offscreenPageLimit = 3 }
            return FrameLayout(requireContext()).apply { if (laidOut) addView(pager) }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            observersWithoutPager = observers()
            pager.adapter = createAdapter(this)
        }
    }

    class Tab : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = View(requireContext())
    }
}
