package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProxyDao {
    @Query("SELECT * FROM proxies ORDER BY createdAt DESC")
    fun observeAllProxies(): Flow<List<ProxyEntity>>

    @Query("SELECT * FROM proxies ORDER BY createdAt DESC")
    suspend fun getAllProxiesSnapshot(): List<ProxyEntity>

    @Query("SELECT * FROM proxies WHERE status = 'LIVE' AND isUsed = 0 ORDER BY latencyMs ASC")
    fun observeLiveProxies(): Flow<List<ProxyEntity>>

    @Query("SELECT * FROM proxies WHERE category = :category AND isUsed = 0 ORDER BY createdAt DESC")
    suspend fun getUnusedProxiesByCategory(category: String): List<ProxyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProxy(proxy: ProxyEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProxies(proxies: List<ProxyEntity>)

    @Update
    suspend fun updateProxy(proxy: ProxyEntity)

    @Query(
        "UPDATE proxies SET status = :status, latencyMs = :latencyMs, exitIp = :exitIp, " +
            "lastCheckedAt = :checkedAt, lastError = :error WHERE id = :id"
    )
    suspend fun updateCheckStatus(
        id: Long,
        status: String,
        latencyMs: Long?,
        exitIp: String?,
        checkedAt: Long?,
        error: String?
    )

    @Query(
        "UPDATE proxies SET isUsed = 1, usedAt = :usedAt, exitIp = COALESCE(:exitIp, exitIp) WHERE id = :id"
    )
    suspend fun markProxyUsed(id: Long, usedAt: Long, exitIp: String?)

    @Query("DELETE FROM proxies WHERE id = :id")
    suspend fun deleteProxyById(id: Long)

    @Query("DELETE FROM proxies WHERE status = 'DEAD' AND category = :category AND isUsed = 0")
    suspend fun deleteDeadProxiesByCategory(category: String)

    @Query("DELETE FROM proxies WHERE status = 'DEAD' AND isUsed = 0")
    suspend fun deleteDeadProxies()

    @Query("DELETE FROM proxies WHERE isUsed = 1")
    suspend fun deleteUsedProxies()
}
