package dev.nullarch.host.data
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY createdAt DESC") fun observeAll(): Flow<List<ProjectEntity>>
    @Insert suspend fun insert(project: ProjectEntity): Long
    @Query("UPDATE projects SET status = :status WHERE id = :id") suspend fun updateStatus(id: Long, status: String)
    @Query("DELETE FROM projects WHERE id = :id") suspend fun delete(id: Long)
}
