package com.seahorsedl.app.data.db

import androidx.room.TypeConverter
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.MediaKind

class Converters {

    @TypeConverter
    fun statusToString(status: DownloadStatus): String = status.name

    @TypeConverter
    fun stringToStatus(value: String): DownloadStatus =
        runCatching { DownloadStatus.valueOf(value) }.getOrDefault(DownloadStatus.FAILED)

    @TypeConverter
    fun mediaKindToString(kind: MediaKind): String = kind.name

    @TypeConverter
    fun stringToMediaKind(value: String): MediaKind =
        runCatching { MediaKind.valueOf(value) }.getOrDefault(MediaKind.VIDEO)
}
