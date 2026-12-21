package com.mihubx.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "addons")
data class AddonEntity(
    @PrimaryKey val providerKey: String,
    val manifestUrlCipher: String,
    val configureUrlCipher: String?,
    val manifestId: String,
    val name: String,
    val description: String?,
    val version: String,
    val typesJson: String,
    val prefixesJson: String,
    val resourcesJson: String,
    val catalogsJson: String,
    val manifestJson: String,
    val enabled: Boolean = true,
    val configureUrl: String? = null,
    val status: String = "Ready",
    val validatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "library")
data class LibraryEntity(
    @PrimaryKey val key: String,
    val tmdbId: Long,
    val mediaType: String,
    val title: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val overview: String?,
    val year: String?,
    val rating: Double?,
    val imdbId: String?,
    val savedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "metadata_cache")
data class MetadataCacheEntity(
    @PrimaryKey val cacheKey: String,
    val body: String,
    val expiresAt: Long,
)

@Dao
interface AddonDao {
    @Query("SELECT * FROM addons ORDER BY name COLLATE NOCASE") fun observeAll(): Flow<List<AddonEntity>>
    @Query("SELECT * FROM addons WHERE enabled = 1 ORDER BY name COLLATE NOCASE") suspend fun enabled(): List<AddonEntity>
    @Query("SELECT * FROM addons WHERE providerKey = :providerKey LIMIT 1") suspend fun find(providerKey: String): AddonEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(addon: AddonEntity)
    @Query("UPDATE addons SET enabled = :enabled WHERE providerKey = :providerKey") suspend fun setEnabled(providerKey: String, enabled: Boolean)
    @Query("DELETE FROM addons WHERE providerKey = :providerKey") suspend fun remove(providerKey: String)
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM library ORDER BY savedAt DESC") fun observeAll(): Flow<List<LibraryEntity>>
    @Query("SELECT * FROM library WHERE key = :key LIMIT 1") suspend fun find(key: String): LibraryEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(item: LibraryEntity)
    @Query("DELETE FROM library WHERE key = :key") suspend fun remove(key: String)
}

@Dao
interface MetadataCacheDao {
    @Query("SELECT * FROM metadata_cache WHERE cacheKey = :key LIMIT 1") suspend fun find(key: String): MetadataCacheEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(item: MetadataCacheEntity)
    @Query("DELETE FROM metadata_cache WHERE expiresAt <= :now") suspend fun clearExpired(now: Long)
}

@Database(entities = [AddonEntity::class, LibraryEntity::class, MetadataCacheEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun addons(): AddonDao
    abstract fun library(): LibraryDao
    abstract fun metadataCache(): MetadataCacheDao

    companion object {
        @Volatile private var instance: AppDatabase? = null
        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "mihubx.db")
                .build()
                .also { instance = it }
        }
    }
}
