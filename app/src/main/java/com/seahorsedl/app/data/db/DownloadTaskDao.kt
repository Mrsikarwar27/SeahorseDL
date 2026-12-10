package com.seahorsedl.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.seahorsedl.app.data.model.DownloadStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadTaskDao {

    @Query("SELECT * FROM download_tasks ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAt ASC")
    suspend fun byStatus(status: DownloadStatus): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAt ASC")
    fun observeByStatus(status: DownloadStatus): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: DownloadTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tasks: List<DownloadTaskEntity>)

    @Query(
        "UPDATE download_tasks SET status = :status, progress = :progress, speedBytesPerSec = :speed, " +
            "etaSeconds = :eta, updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun updateProgress(
        id: String,
        status: DownloadStatus,
        progress: Float,
        speed: Long,
        eta: Long,
        updatedAt: Long
    )

    @Query(
        "UPDATE download_tasks SET status = :status, errorMessage = :error, updatedAt = :updatedAt " +
            "WHERE id = :id"
    )
    suspend fun updateStatus(
        id: String,
        status: DownloadStatus,
        error: String?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET status = :to WHERE status = :from")
    suspend fun replaceStatus(from: DownloadStatus, to: DownloadStatus)

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM download_tasks")
    suspend fun clear()
}
