package dev.nullarch.host.data
import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
@Database(entities = [ProjectEntity::class], version = 2, exportSchema = false)
abstract class HostDatabase : RoomDatabase() {
 abstract fun projectDao(): ProjectDao
 companion object {
  private val MIGRATION_1_2 = object : Migration(1, 2) {
   override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL("ALTER TABLE projects ADD COLUMN detectedStack TEXT NOT NULL DEFAULT 'Unknown'")
    db.execSQL("ALTER TABLE projects ADD COLUMN buildCommand TEXT NOT NULL DEFAULT ''")
    db.execSQL("ALTER TABLE projects ADD COLUMN startCommand TEXT NOT NULL DEFAULT ''")
    db.execSQL("ALTER TABLE projects ADD COLUMN port INTEGER NOT NULL DEFAULT 8080")
    db.execSQL("ALTER TABLE projects ADD COLUMN envJson TEXT NOT NULL DEFAULT '[]'")
    db.execSQL("ALTER TABLE projects ADD COLUMN localPath TEXT NOT NULL DEFAULT ''")
    db.execSQL("ALTER TABLE projects ADD COLUMN analysisJson TEXT NOT NULL DEFAULT '{}'")
   }
  }
  @Volatile private var INSTANCE: HostDatabase? = null
  fun get(context: Context): HostDatabase = INSTANCE ?: synchronized(this) {
   INSTANCE ?: Room.databaseBuilder(context.applicationContext, HostDatabase::class.java, "nullarch_host.db")
    .addMigrations(MIGRATION_1_2).build().also { INSTANCE = it }
  }
 }
}
