package dev.nullarch.host.data
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
@Entity(tableName = "projects")
data class ProjectEntity(
 @PrimaryKey(autoGenerate = true) val id: Long = 0,
 val name: String,
 val repositoryUrl: String,
 val category: String,
 val status: String = "STOPPED",
 val createdAt: Long = System.currentTimeMillis(),
 @ColumnInfo(defaultValue = "'Unknown'") val detectedStack: String = "Unknown",
 @ColumnInfo(defaultValue = "''") val buildCommand: String = "",
 @ColumnInfo(defaultValue = "''") val startCommand: String = "",
 @ColumnInfo(defaultValue = "8080") val port: Int = 8080,
 @ColumnInfo(defaultValue = "'[]'") val envJson: String = "[]",
 @ColumnInfo(defaultValue = "''") val localPath: String = "",
 @ColumnInfo(defaultValue = "'{}'") val analysisJson: String = "{}"
)
