package com.localmind.data.model

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.TypeConverter
import androidx.room.Update
import com.localmind.engine.ThinkingLevel
import kotlinx.coroutines.flow.Flow

/** A model file in the app's own storage. */
@Entity(tableName = "models")
data class InstalledModel(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Name of the file in the models folder. */
    val fileName: String,
    val sizeBytes: Long,
    val architecture: String,
    val quantization: String,
    val parameters: Long,
    val contextLength: Int,
    val contextBytesPerToken: Long,
    val hasChatTemplate: Boolean,
    val supportsTools: Boolean,
    val addedAt: Long,
    /** The vision or audio part, for models that have it in a file of its own. */
    val projectorFile: String? = null,
    @ColumnInfo(defaultValue = "0") val projectorBytes: Long = 0,
    @ColumnInfo(defaultValue = "0") val sees: Boolean = false,
    @ColumnInfo(defaultValue = "0") val hears: Boolean = false,
    /** [com.localmind.data.settings.ModelSettings] of this model alone, as JSON. */
    val settings: String? = null,
    /** How much the model can be asked to think; empty when it does not think, null when that is not known yet. */
    val thinkingLevels: List<ThinkingLevel>? = null,
    /** Where it was downloaded from, see [Download.source]; null when the user brought the file. */
    val source: String? = null,
    /** The folder on another storage; null for the storage inside the app. */
    val folder: String? = null,
)

internal class ThinkingLevelsConverter {
    @TypeConverter
    fun fromLevels(levels: List<ThinkingLevel>?): String? = levels?.joinToString(",") { it.name }

    @TypeConverter
    fun toLevels(text: String?): List<ThinkingLevel>? =
        text?.split(',')?.mapNotNull { name -> ThinkingLevel.entries.find { it.name == name } }
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM models")
    suspend fun all(): List<InstalledModel>

    @Query("SELECT * FROM models ORDER BY name COLLATE NOCASE, id")
    fun observeAll(): Flow<List<InstalledModel>>

    @Query("SELECT * FROM models WHERE id = :id")
    suspend fun byId(id: Long): InstalledModel?

    @Query("SELECT * FROM models WHERE id = :id")
    fun observe(id: Long): Flow<InstalledModel?>

    @Query("UPDATE models SET settings = :settings WHERE id = :id")
    suspend fun setSettings(id: Long, settings: String?)

    @Query("UPDATE models SET thinkingLevels = :levels WHERE id = :id")
    suspend fun setThinkingLevels(id: Long, levels: List<ThinkingLevel>)

    @Query("UPDATE models SET name = :name WHERE id = :id")
    suspend fun setName(id: Long, name: String)

    @Update
    suspend fun update(model: InstalledModel)

    @Insert
    suspend fun insert(model: InstalledModel): Long

    @Query("DELETE FROM models WHERE id = :id")
    suspend fun delete(id: Long)
}
