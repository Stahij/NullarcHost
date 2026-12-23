package dev.nullarch.host

import android.app.*
import android.content.Intent
import android.os.*
import dev.nullarch.host.data.HostDatabase
import dev.nullarch.host.runtime.ContainerRunner
import dev.nullarch.host.runtime.CloudflareTunnelManager
import dev.nullarch.host.runtime.RelayAgentManager
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream

class HostingForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao by lazy { HostDatabase.get(this).projectDao() }
    private var lock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        File(filesDir, "logs").mkdirs()
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Локальный хостинг", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, notification("Ожидание команд"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_START_PROJECT -> launchProject(intent)
            ACTION_START_TUNNEL -> launchTunnel()
            ACTION_STOP_TUNNEL -> stopTunnel()
            ACTION_START_RELAY -> startRelay()
            ACTION_STOP_RELAY -> stopRelay()
            ACTION_STOP_PROJECT -> stopProject(intent.getLongExtra(EXTRA_ID, -1))
            else -> updateNotification("Сервис NullarcHost активен")
        }
        return START_STICKY
    }

    private fun launchProject(i: Intent) {
        val id = i.getLongExtra(EXTRA_ID, -1)
        if (id <= 0) return
        scope.launch {
            val projectLog = File(filesDir, "logs/project_$id.log")
            projectLog.parentFile?.mkdirs()
            try {
                dao.updateStatus(id, "STARTING")
                val runner = ContainerRunner(this@HostingForegroundService)
                val process = runner.start(id, i.getStringExtra(EXTRA_PATH).orEmpty(),
                    i.getStringExtra(EXTRA_STACK).orEmpty(), i.getStringExtra(EXTRA_BUILD).orEmpty(),
                    i.getStringExtra(EXTRA_COMMAND).orEmpty(), i.getStringExtra(EXTRA_ENV) ?: "[]",
                    i.getIntExtra(EXTRA_PORT, 8080))
                ContainerRunner.put(id, process)
                acquireLock()
                dao.updateStatus(id, "RUNNING")
                updateNotification("Проект $id запущен")
                FileOutputStream(runner.log(id), true).bufferedWriter().use { writer ->
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { writer.appendLine(it); writer.flush() }
                    }
                }
                val exit = process.waitFor()
                ContainerRunner.remove(id)
                dao.updateStatus(id, if (exit == 0) "STOPPED" else "ERROR")
                updateNotification("Проект $id завершён · код $exit")
            } catch (e: Exception) {
                ContainerRunner.remove(id)
                dao.updateStatus(id, "ERROR")
                runCatching {
                    projectLog.parentFile?.mkdirs()
                    FileOutputStream(projectLog, true).bufferedWriter().use { writer ->
                        writer.appendLine("[NullarcHost] ERROR: ${e.javaClass.simpleName}: ${e.message}")
                        e.cause?.let { writer.appendLine("[NullarcHost] CAUSE: ${it.javaClass.simpleName}: ${it.message}") }
                    }
                }
                updateNotification("Ошибка запуска проекта $id")
            } finally {
                if (ContainerRunner.activeCount() == 0) releaseLock()
            }
        }
    }

    private fun stopProject(id: Long) {
        if (id <= 0) return
        scope.launch {
            ContainerRunner.get(id)?.let { p ->
                p.destroy()
                if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
            }
            ContainerRunner.remove(id)
            dao.updateStatus(id, "STOPPED")
            updateNotification("Проект $id остановлен")
            if (ContainerRunner.activeCount() == 0) releaseLock()
        }
    }


    private fun launchTunnel() {
        scope.launch {
            try {
                val process = CloudflareTunnelManager.start(this@HostingForegroundService)
                acquireLock()
                updateNotification("Cloudflare Tunnel подключается")
                val tunnelLog = File(filesDir, "logs/cloudflare-tunnel.log")
                tunnelLog.parentFile?.mkdirs()
                FileOutputStream(tunnelLog, true).bufferedWriter().use { writer ->
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> writer.appendLine(line); writer.flush() }
                    }
                }
                val exit = process.waitFor()
                CloudflareTunnelManager.finish(process)
                updateNotification("Cloudflare Tunnel завершён · код $exit")
            } catch (error: Exception) {
                appendLog("cloudflare-tunnel.log", "[NullarcHost] ERROR: ${error.javaClass.simpleName}: ${error.message}")
                updateNotification("Ошибка Cloudflare Tunnel")
            } finally {
                if (ContainerRunner.activeCount() == 0 && !CloudflareTunnelManager.isRunning() && !RelayAgentManager.isRunning()) releaseLock()
            }
        }
    }

    private fun stopTunnel() {
        scope.launch {
            CloudflareTunnelManager.stop()
            updateNotification("Cloudflare Tunnel остановлен")
            if (ContainerRunner.activeCount() == 0) releaseLock()
        }
    }

    private fun startRelay() {
        try {
            RelayAgentManager.start(this@HostingForegroundService) { message ->
                appendLog("relay-agent.log", "[NullarcHost] $message")
            }
            acquireLock()
            updateNotification("Relay Gateway подключается")
        } catch (error: Exception) {
            appendLog("relay-agent.log", "[NullarcHost] ERROR: ${error.javaClass.simpleName}: ${error.message}")
            updateNotification("Ошибка запуска Relay Gateway")
        }
    }

    private fun stopRelay() {
        RelayAgentManager.stop()
        updateNotification("Relay Gateway остановлен")
        if (ContainerRunner.activeCount() == 0 && !CloudflareTunnelManager.isRunning()) releaseLock()
    }

    private fun appendLog(name: String, message: String) {
        runCatching {
            val logFile = File(filesDir, "logs/$name")
            logFile.parentFile?.mkdirs()
            FileOutputStream(logFile, true).bufferedWriter().use { it.appendLine(message) }
        }
    }

    private fun acquireLock() {
        if (lock?.isHeld == true) return
        lock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NullarcHost::Processes")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun releaseLock() { lock?.let { if (it.isHeld) it.release() }; lock = null }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(message))
    }

    private fun notification(message: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return b.setContentTitle("NullarcHost").setContentText(message)
            .setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build()
    }

    override fun onDestroy() {
        scope.cancel()
        RelayAgentManager.stop()
        releaseLock()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "dev.nullarch.host.action.START"
        const val ACTION_STOP = "dev.nullarch.host.action.STOP"
        const val ACTION_START_PROJECT = "dev.nullarch.host.action.START_PROJECT"
        const val ACTION_STOP_PROJECT = "dev.nullarch.host.action.STOP_PROJECT"
        const val ACTION_START_TUNNEL = "dev.nullarch.host.action.START_TUNNEL"
        const val ACTION_STOP_TUNNEL = "dev.nullarch.host.action.STOP_TUNNEL"
        const val ACTION_START_RELAY = "dev.nullarch.host.action.START_RELAY"
        const val ACTION_STOP_RELAY = "dev.nullarch.host.action.STOP_RELAY"
        const val EXTRA_ACTIVE_COUNT = "active_count"
        const val EXTRA_ID = "project_id"
        const val EXTRA_PATH = "project_path"
        const val EXTRA_STACK = "project_stack"
        const val EXTRA_BUILD = "build_command"
        const val EXTRA_COMMAND = "start_command"
        const val EXTRA_ENV = "env_json"
        const val EXTRA_PORT = "project_port"
        private const val CHANNEL = "hosting_status"
        private const val NOTIFICATION = 4101
    }
}
