package com.fauxx.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * DAO for accessing the action audit log.
 */
@Dao
interface ActionLogDao {

    /** Insert a new action log entry (write-ahead, before execution). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: ActionLogEntity): Long

    /** Stream all log entries ordered by most recent first. */
    @Query("SELECT * FROM action_log ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<ActionLogEntity>>

    /** Count of actions in the past 24 hours. */
    @Query("SELECT COUNT(*) FROM action_log WHERE timestamp > :sinceMillis AND success = 1")
    fun countSince(sinceMillis: Long): Flow<Int>

    /**
     * Times of logged actions after [sinceMillis], failed ones included, oldest first: the engine
     * rebuilds its action budget and hourly ceiling from them when it starts (#322), so a restart
     * cannot reset either. Both count every logged action (owner ruling on #322).
     *
     * There is no upper bound: a row logged while the clock was set forward stays dated in the
     * future after the clock is corrected. Callers leave out rows after their own now; the engine
     * does, for the budget and for the ceiling.
     */
    @Query("SELECT timestamp FROM action_log WHERE timestamp > :sinceMillis ORDER BY timestamp ASC")
    suspend fun loggedTimestampsSince(sinceMillis: Long): List<Long>

    /** Delete all entries older than [beforeMillis]. */
    @Query("DELETE FROM action_log WHERE timestamp < :beforeMillis")
    suspend fun deleteOlderThan(beforeMillis: Long)

    /** All entries for export, ordered by timestamp ascending. */
    @Query("SELECT * FROM action_log ORDER BY timestamp ASC")
    suspend fun getAllForExport(): List<ActionLogEntity>

    /** Count per category for chart display. */
    @Query("""
        SELECT category, COUNT(*) as count
        FROM action_log
        WHERE timestamp > :sinceMillis
        GROUP BY category
    """)
    suspend fun countPerCategorySince(sinceMillis: Long): List<CategoryCount>
}

/** Projection for category count queries. */
data class CategoryCount(
    val category: com.fauxx.data.querybank.CategoryPool,
    val count: Int
)
