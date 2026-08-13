package dev.foksa.camerashareconverter.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface JobDao {
    @Query("SELECT * FROM conversion_jobs ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<JobEntity>>

    @Query("SELECT * FROM conversion_jobs WHERE id = :id")
    suspend fun get(id: String): JobEntity?

    @Query("SELECT * FROM conversion_jobs WHERE state = 'QUEUED' ORDER BY createdAtEpochMs ASC LIMIT 1")
    suspend fun nextQueued(): JobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(job: JobEntity)

    @Update
    suspend fun update(job: JobEntity)

    @Query(
        "UPDATE conversion_jobs SET state = 'INTERRUPTED', errorCode = 'ENGINE_ERROR', " +
            "errorMessage = 'Conversion was interrupted. Tap retry to start again.', progress = 0, " +
            "updatedAtEpochMs = :now WHERE state IN ('CONVERTING', 'ANALYZING')",
    )
    suspend fun markInterrupted(now: Long)

    @Query("DELETE FROM conversion_jobs WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM conversion_jobs WHERE state IN ('COMPLETED', 'CANCELED', 'FAILED', 'INTERRUPTED', 'ALREADY_COMPATIBLE')")
    suspend fun clearFinished()
}

