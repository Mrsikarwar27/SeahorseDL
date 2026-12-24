package com.seahorsedl.app.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.MediaKind

@Entity(
    tableName = "download_tasks",
    indices = [Index("status"), Index("createdAt")]
)
data class DownloadTaskEntity(
    @PrimaryKey val id: String,
    val url: String,
    val title: String,
    val thumbnailUrl: String?,
    val channel: String?,
    val presetKey: String,
    val mediaKind: MediaKind,
    val sizeBytes: Long?,
    val sizeApproximate: Boolean,
    val status: DownloadStatus,
    val progress: Float = 0f,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = 0L,
    val errorMessage: String? = null,
    val directMediaUrl: String? = null,
    val playlistIndex: Int? = null,
    val isPhoto: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "history",
    indices = [Index("completedAt"), Index("mediaKind"), Index("url")]
)
data class HistoryEntity(
    @PrimaryKey val id: String,
    val url: String,
    val title: String,
    val thumbnailUrl: String?,
    val channel: String?,
    val presetKey: String,
    val mediaKind: MediaKind,
    val sizeBytes: Long,
    val filePath: String?,
    val contentUri: String?,
    val mimeType: String,
    val width: Int? = null,
    val height: Int? = null,
    val sourceLabel: String? = null,
    val completedAt: Long
)
