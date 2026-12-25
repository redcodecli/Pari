package com.pari.assistant.core.memory

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fact: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Dao
interface MemoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: MemoryEntity): Long

    @Query("SELECT * FROM memories ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 25): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE LOWER(fact) LIKE '%' || LOWER(:query) || '%' ORDER BY createdAtMs DESC LIMIT 20")
    suspend fun search(query: String): List<MemoryEntity>

    @Query("SELECT * FROM memories ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<MemoryEntity>>

    @Query("DELETE FROM memories")
    suspend fun clearAll()
}

@Database(entities = [MemoryEntity::class], version = 1, exportSchema = true)
abstract class PariDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
}
