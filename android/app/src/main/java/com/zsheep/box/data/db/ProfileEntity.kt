package com.zsheep.box.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import com.zsheep.box.service.ProfileUpdateWorker
import io.nekohasekai.libbox.version as libboxVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

enum class ProfileType(val value: Int) {
    LOCAL(0),
    REMOTE(1),
    ;

    companion object {
        fun fromValue(v: Int): ProfileType = entries.firstOrNull { it.value == v } ?: LOCAL
    }
}

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val type: Int = ProfileType.LOCAL.value,
    val path: String,
    val remoteURL: String? = null,
    val autoUpdate: Boolean = true,
    val autoUpdateInterval: Int = 60,
    val lastUpdated: Long? = System.currentTimeMillis(),
    val orderIndex: Int = 0,
) {
    val profileType: ProfileType
        get() = ProfileType.fromValue(type)

    fun readContent(): String {
        val file = File(path)
        return if (file.exists()) file.readText(Charsets.UTF_8) else "{}"
    }

    fun writeContent(content: String) {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
    }
}

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY orderIndex ASC, id ASC")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY orderIndex ASC, id ASC")
    suspend fun getAll(): List<ProfileEntity>

    @Query("SELECT * FROM profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ProfileEntity?

    @Query("SELECT COALESCE(MAX(id), 0) + 1 FROM profiles")
    suspend fun nextId(): Long

    @Query("SELECT COALESCE(MAX(orderIndex), -1) + 1 FROM profiles")
    suspend fun nextOrderIndex(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ProfileEntity): Long

    @Update
    suspend fun update(entity: ProfileEntity)

    @Update
    suspend fun updateAll(entities: List<ProfileEntity>)

    @Delete
    suspend fun delete(entity: ProfileEntity)
}

@Database(entities = [ProfileEntity::class], version = 1, exportSchema = false)
abstract class ProfileDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao

    companion object {
        @Volatile
        private var INSTANCE: ProfileDatabase? = null

        fun getInstance(context: Context): ProfileDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ProfileDatabase::class.java,
                    "profiles.db",
                ).build().also { INSTANCE = it }
            }
    }
}

class ProfileRepository(private val context: Context) {
    private val dao = ProfileDatabase.getInstance(context).profileDao()
    val configsDir: File
        get() = File(context.filesDir, "configs").apply { mkdirs() }

    fun observeProfiles(): Flow<List<ProfileEntity>> = dao.observeAll()

    suspend fun list(): List<ProfileEntity> = dao.getAll()

    suspend fun get(id: Long): ProfileEntity? = dao.getById(id)

    suspend fun nextId(): Long = dao.nextId()

    fun configFileFor(profileId: Long): File = File(configsDir, "config_$profileId.json")

    suspend fun create(profile: ProfileEntity): ProfileEntity {
        val nextOrder = dao.nextOrderIndex()
        val insertedId = dao.insert(profile.copy(orderIndex = nextOrder))
        val created = dao.getById(insertedId) ?: profile.copy(id = insertedId, orderIndex = nextOrder)
        runCatching { ProfileUpdateWorker.syncSchedule(context, dao.getAll()) }
        return created
    }

    suspend fun update(profile: ProfileEntity) {
        val previous = dao.getById(profile.id)
        dao.update(profile)
        val scheduleChanged = previous == null ||
            previous.profileType != profile.profileType ||
            previous.autoUpdate != profile.autoUpdate ||
            previous.autoUpdateInterval != profile.autoUpdateInterval ||
            previous.remoteURL != profile.remoteURL
        if (scheduleChanged) {
            runCatching { ProfileUpdateWorker.syncSchedule(context, dao.getAll()) }
        }
    }

    suspend fun updateOrder(profiles: List<ProfileEntity>) {
        val reindexed = profiles.mapIndexed { index, item -> item.copy(orderIndex = index) }
        dao.updateAll(reindexed)
    }

    suspend fun delete(profile: ProfileEntity) {
        runCatching { File(profile.path).delete() }
        dao.delete(profile)
        runCatching { ProfileUpdateWorker.syncSchedule(context, dao.getAll()) }
    }

    suspend fun fetchRemoteConfig(urlString: String): String =
        withContext(Dispatchers.IO) {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 25_000
                val coreVersion = runCatching { libboxVersion() }.getOrDefault("1.15.0-beta.7")
                setRequestProperty("User-Agent", "sing-box/$coreVersion (Android)")
                instanceFollowRedirects = true
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code downloading remote profile")
                }
                val maxBytes = 10 * 1024 * 1024
                if (connection.contentLengthLong > maxBytes) {
                    throw IllegalStateException("Remote profile exceeds ${maxBytes / (1024 * 1024)} MiB limit")
                }
                connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            throw IllegalStateException("Remote profile exceeds ${maxBytes / (1024 * 1024)} MiB limit")
                        }
                        out.write(buf, 0, read)
                    }
                    out.toString("UTF-8")
                }
            } finally {
                connection.disconnect()
            }
        }
}
