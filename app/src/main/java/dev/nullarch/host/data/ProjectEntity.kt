package dev.nullarch.host.data
import androidx.room.Entity
import androidx.room.PrimaryKey
@Entity(tableName = "projects")
data class ProjectEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val repositoryUrl: String, val category: String, val status: String = "STOPPED", val createdAt: Long = System.currentTimeMillis())
