 package com.github.andreyasadchy.xtra.ui.stats
 
 import com.github.andreyasadchy.xtra.model.stats.CategoryWatchTime
 import com.github.andreyasadchy.xtra.model.stats.HourlyWatchTime
 import com.github.andreyasadchy.xtra.model.stats.StreamerLoyalty
 import kotlinx.coroutines.Dispatchers
 import kotlinx.coroutines.ExperimentalCoroutinesApi
 import kotlinx.coroutines.flow.flowOf
 import kotlinx.coroutines.test.StandardTestDispatcher
 import kotlinx.coroutines.test.resetMain
 import kotlinx.coroutines.test.runTest
 import kotlinx.coroutines.test.setMain
 import org.junit.After
 import org.junit.Assert.assertEquals
 import org.junit.Before
 import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
 
 @OptIn(ExperimentalCoroutinesApi::class)
 class StatsViewModelTest {
 
     private val testDispatcher = StandardTestDispatcher()
     private lateinit var repository: StatsRepository
 
     @Before
     fun setup() {
         Dispatchers.setMain(testDispatcher)
         repository = mock()
     }
 
     @After
     fun tearDown() {
         Dispatchers.resetMain()
     }
    
    private fun setupDefaultMocks() {
        whenever(repository.getAllScreenTime()).thenReturn(flowOf(emptyList()))
        whenever(repository.getTopWatchedStreams(any())).thenReturn(flowOf(emptyList()))
        whenever(repository.getWatchStreakFlow()).thenReturn(flowOf(null))
    }
 
     @Test
    fun `categoryBreakdown loads data on init`() = runTest {
        setupDefaultMocks()
        val categories = listOf(
            CategoryWatchTime("123", "Just Chatting", 3600L, 5),
            CategoryWatchTime("456", "Minecraft", 1800L, 3)
         )
        whenever(repository.getCategoryBreakdown(any(), any())).thenReturn(categories)
         whenever(repository.getHourlyBreakdown(any(), any())).thenReturn(emptyList())
         whenever(repository.getStreamerLoyalty(any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())
         
        val viewModel = StatsViewModel(repository)
         testDispatcher.scheduler.advanceUntilIdle()
         
        assertEquals(2, viewModel.categoryBreakdown.value.size)
        assertEquals("Just Chatting", viewModel.categoryBreakdown.value[0].gameName)
     }
 
     @Test
    fun `hourlyBreakdown loads 24 hours of data`() = runTest {
        setupDefaultMocks()
        val hourly = (0..23).map { HourlyWatchTime(it, (it * 100).toLong(), it) }
         whenever(repository.getCategoryBreakdown(any(), any())).thenReturn(emptyList())
        whenever(repository.getHourlyBreakdown(any(), any())).thenReturn(hourly)
         whenever(repository.getStreamerLoyalty(any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())
         
        val viewModel = StatsViewModel(repository)
         testDispatcher.scheduler.advanceUntilIdle()
         
        assertEquals(24, viewModel.hourlyBreakdown.value.size)
     }
 
     @Test
    fun `streamerLoyalty loads data on init`() = runTest {
        setupDefaultMocks()
        val loyalty = listOf(
            StreamerLoyalty("123", "TopStreamer", "topstreamer", 10000L, 50, 20, 100f),
            StreamerLoyalty("456", "SecondStreamer", "secondstreamer", 5000L, 25, 10, 50f)
        )
         whenever(repository.getCategoryBreakdown(any(), any())).thenReturn(emptyList())
         whenever(repository.getHourlyBreakdown(any(), any())).thenReturn(emptyList())
        whenever(repository.getStreamerLoyalty(any(), anyOrNull(), anyOrNull())).thenReturn(loyalty)
         
        val viewModel = StatsViewModel(repository)
         testDispatcher.scheduler.advanceUntilIdle()
         
        assertEquals(2, viewModel.streamerLoyalty.value.size)
        assertEquals(100f, viewModel.streamerLoyalty.value[0].loyaltyScore)
     }
 }
