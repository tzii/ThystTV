 package com.github.andreyasadchy.xtra.db
 
 import androidx.room.Dao
 import androidx.room.Insert
 import androidx.room.Query
 import com.github.andreyasadchy.xtra.model.stats.CategoryWatchTime
 import com.github.andreyasadchy.xtra.model.stats.HourlyWatchTime
 import com.github.andreyasadchy.xtra.model.stats.WatchSession
 
 @Dao
 interface WatchSessionDao {
     
     @Insert
     suspend fun insert(session: WatchSession)
     
     @Query("""
         SELECT gameId, gameName, 
                SUM(durationSeconds) as totalSeconds, 
                COUNT(*) as sessionCount 
         FROM watch_sessions 
         WHERE date BETWEEN :startDate AND :endDate
         GROUP BY gameId, gameName 
         ORDER BY totalSeconds DESC
     """)
     suspend fun getCategoryBreakdown(startDate: String, endDate: String): List<CategoryWatchTime>
     
     @Query("""
         SELECT hourOfDay, 
                SUM(durationSeconds) as totalSeconds, 
                COUNT(*) as sessionCount 
         FROM watch_sessions 
         WHERE date BETWEEN :startDate AND :endDate
         GROUP BY hourOfDay 
         ORDER BY hourOfDay ASC
     """)
     suspend fun getHourlyBreakdown(startDate: String, endDate: String): List<HourlyWatchTime>
     
    @Query("""
        SELECT channelId, channelName, channelLogin,
               SUM(durationSeconds) as totalWatchSeconds,
               COUNT(*) as sessionCount,
               COUNT(DISTINCT date) as distinctDaysWatched
        FROM watch_sessions 
        WHERE channelId IS NOT NULL
        GROUP BY channelId, channelName, channelLogin
        ORDER BY totalWatchSeconds DESC
        LIMIT :limit
    """)
    suspend fun getStreamerLoyaltyData(limit: Int = 20): List<RawStreamerLoyalty>

    @Query("""
        SELECT channelId, channelName, channelLogin,
               SUM(durationSeconds) as totalWatchSeconds,
               COUNT(*) as sessionCount,
               COUNT(DISTINCT date) as distinctDaysWatched
        FROM watch_sessions
        WHERE channelId IS NOT NULL AND date BETWEEN :startDate AND :endDate
        GROUP BY channelId, channelName, channelLogin
        ORDER BY totalWatchSeconds DESC
        LIMIT :limit
    """)
    suspend fun getStreamerLoyaltyData(startDate: String, endDate: String, limit: Int = 20): List<RawStreamerLoyalty>
 }

data class RawStreamerLoyalty(
    val channelId: String?,
    val channelName: String?,
    val channelLogin: String?,
    val totalWatchSeconds: Long,
    val sessionCount: Int,
    val distinctDaysWatched: Int
)
