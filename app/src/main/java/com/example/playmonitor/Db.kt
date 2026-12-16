package com.example.playmonitor

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity
data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pkg: String,
    val label: String,
    val start: Long,
    val end: Long? = null
)

@Entity
data class Shot(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val time: Long,
    val path: String,
    val face: Boolean
)

@Dao
interface PlayDao {
    @Insert suspend fun insertSession(s: Session): Long
    @Insert suspend fun insertShot(s: Shot)
    @Query("UPDATE Session SET `end` = :end WHERE id = :id") suspend fun close(id: Long, end: Long)
    @Query("SELECT * FROM Session ORDER BY start DESC") fun sessions(): Flow<List<Session>>
    @Query("SELECT * FROM Shot WHERE sessionId = :id ORDER BY time") fun shots(id: Long): Flow<List<Shot>>
    @Query("SELECT * FROM Shot WHERE time < :t") suspend fun oldShots(t: Long): List<Shot>
    @Query("DELETE FROM Shot WHERE time < :t") suspend fun deleteOld(t: Long)
}

@Database(entities = [Session::class, Shot::class], version = 1, exportSchema = false)
abstract class Db : RoomDatabase() {
    abstract fun dao(): PlayDao

    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context): Db = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(c.applicationContext, Db::class.java, "play.db")
                .build().also { inst = it }
        }
    }
}
