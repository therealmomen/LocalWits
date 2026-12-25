package com.localmind.data.model

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

enum class DownloadState { WAITING, RUNNING, CHECKING, PAUSED, FAILED }

/** A model file that is on its way from Hugging Face. */
@Entity(tableName = "downloads", indices = [Index("repo", "path", unique = true)])
data class Download(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val repo: String,
    /** The commit, so that a file which changes in the meantime does not end up half old and half new. */
    val revision: String,
    /** The file within the repository. */
    val path: String,
    /** How the model will be called. */
    val name: String,
    val sizeBytes: Long,
    val sha256: String?,
    val state: DownloadState = DownloadState.WAITING,
    /** Why it failed, in words for the user. */
    val error: String? = null,
    val addedAt: Long,
    /** The vision or audio part to fetch afterwards, a [com.localmind.data.hub.HubFile] as JSON. */
    val projector: String? = null,
    /** Set when this is such a part: the installed model it belongs to. */
    val modelId: Long? = null,
) {
    val source: String get() = source(repo, path)

    companion object {
        fun source(repo: String, path: String) = "$repo/$path"
    }
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY id")
    fun observeAll(): Flow<List<Download>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun byId(id: Long): Download?

    /** Returns -1 when the file is on its way already. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(download: Download): Long

    /** For the user, who may always change the state. */
    @Query("UPDATE downloads SET state = :state, error = NULL WHERE id = :id")
    suspend fun setState(id: Long, state: DownloadState)

    /** For the work in the background, which must not undo a pause. */
    @Query("UPDATE downloads SET state = :state, error = :error WHERE id = :id AND state != 'PAUSED'")
    suspend fun report(id: Long, state: DownloadState, error: String? = null)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)
}
