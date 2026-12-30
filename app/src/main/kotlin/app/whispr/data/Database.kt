package app.whispr.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** A finished dictation. */
@Entity(tableName = "history", indices = [Index("at")])
data class HistoryEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val text: String,
    /** As recognised, before the refinement. */
    val heard: String,
    val language: String,
    val words: Int,
    val audioMs: Int,
    /** From stopping to the result. */
    val waitMs: Int,
)

/** A word of the user's; [spoken] is how it sounds, if it is not written that way. */
@Entity(tableName = "words", indices = [Index("written", unique = true)])
data class DictionaryWord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val written: String,
    val spoken: String = "",
)

data class Totals(val words: Int, val audioMs: Long, val dictations: Int)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history WHERE :query = '' OR instr(lower(text), lower(:query)) > 0 ORDER BY at DESC LIMIT 500")
    fun search(query: String): Flow<List<HistoryEntry>>

    @Query("SELECT COALESCE(SUM(words), 0) AS words, COALESCE(SUM(audioMs), 0) AS audioMs, COUNT(*) AS dictations FROM history WHERE at >= :since")
    fun totals(since: Long): Flow<Totals>

    @Insert suspend fun add(entry: HistoryEntry): Long
    @Query("DELETE FROM history WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM history") suspend fun clear()
    @Query("DELETE FROM history WHERE at < :before") suspend fun deleteBefore(before: Long)
}

@Dao
interface WordDao {
    @Query("SELECT * FROM words ORDER BY written COLLATE NOCASE") fun all(): Flow<List<DictionaryWord>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(word: DictionaryWord)
    @Query("DELETE FROM words WHERE id = :id") suspend fun delete(id: Long)
}

@Database(entities = [HistoryEntry::class, DictionaryWord::class], version = 1)
abstract class WhisprDatabase : RoomDatabase() {
    abstract fun history(): HistoryDao
    abstract fun words(): WordDao

    companion object {
        fun open(context: Context) = Room.databaseBuilder(context.applicationContext, WhisprDatabase::class.java, "whispr.db").build()
    }
}
