package dev.nullarch.host.data
import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
@Database(entities = [ProjectEntity::class], version = 1, exportSchema = false)
abstract class HostDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    companion object {
        @Volatile private var INSTANCE: HostDatabase? = null
        fun get(context: Context): HostDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(context.applicationContext, HostDatabase::class.java, "nullarch_host.db").build().also { INSTANCE = it }
        }
    }
}
