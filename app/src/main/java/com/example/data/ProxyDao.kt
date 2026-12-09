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

    @Query("SELECT * FROM proxies WHERE status = 'LIVE' ORDER BY latencyMs ASC")
    fun observeLiveProxies(): Flow<List<ProxyEntity>>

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

    @Query("DELETE FROM proxies WHERE id = :id")
    suspend fun deleteProxyById(id: Long)

    @Query("DELETE FROM proxies WHERE status = 'DEAD'")
    suspend fun deleteDeadProxies()
}
