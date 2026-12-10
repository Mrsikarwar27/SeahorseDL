package com.seahorsedl.app.data.repository

import com.seahorsedl.app.data.db.HistoryDao
import com.seahorsedl.app.data.db.HistoryEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HistoryRepository @Inject constructor(
    private val historyDao: HistoryDao
) {
    val history: Flow<List<HistoryEntity>> = historyDao.observeAll()
    val downloadedUrls: Flow<List<String>> = historyDao.observeDownloadedUrls()

    suspend fun findById(id: String): HistoryEntity? = historyDao.getById(id)

    suspend fun delete(ids: List<String>) {
        if (ids.isNotEmpty()) historyDao.deleteByIds(ids)
    }

    suspend fun delete(id: String) = historyDao.deleteById(id)

    suspend fun clear() = historyDao.clear()
}
