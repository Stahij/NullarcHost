package dev.nullarch.host
import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.util.Locale
data class DeviceStats(val cpuPercent: Float, val usedRamMb: Long, val totalRamMb: Long) {
    val ramPercent: Int get() = if (totalRamMb == 0L) 0 else ((usedRamMb * 100) / totalRamMb).toInt()
}
class DeviceMonitor(context: Context) {
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private var previousCpu = Process.getElapsedCpuTime()
    private var previousWall = SystemClock.elapsedRealtime()
    fun read(): DeviceStats {
        val nowCpu = Process.getElapsedCpuTime()
        val nowWall = SystemClock.elapsedRealtime()
        val cpuDelta = (nowCpu - previousCpu).coerceAtLeast(0)
        val wallDelta = (nowWall - previousWall).coerceAtLeast(1)
        previousCpu = nowCpu
        previousWall = nowWall
        val memory = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memory)
        val total = memory.totalMem / (1024 * 1024)
        val used = (memory.totalMem - memory.availMem) / (1024 * 1024)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        return DeviceStats(((cpuDelta.toFloat() / wallDelta) * 100f / cores).coerceIn(0f, 100f), used, total)
    }
}
fun Float.asPercent(): String = String.format(Locale.getDefault(), "%.1f%%", this)
