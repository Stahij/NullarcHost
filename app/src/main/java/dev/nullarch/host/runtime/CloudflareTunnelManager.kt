package dev.nullarch.host.runtime

import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object CloudflareTunnelManager {
    private const val VERSION = "2026.12.0"
    private const val BINARY_URL = "https://github.com/cloudflare/cloudflared/releases/download/2026.12.0/cloudflared-linux-arm64"
    private const val BINARY_SHA256 = "113022beb797eb4bb1fa4a32f451aac7ea013dbfad1a55ee22b59c424bf2d373"
    private const val PREFS = "cloudflare_tunnel_secure"
    private val processLock = Any()
    @Volatile private var tunnelProcess: Process? = null

    @Suppress("DEPRECATION")
    private fun preferences(context: Context) =
        EncryptedSharedPreferences.create(
            context,
            PREFS,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )

    fun saveToken(context: Context, token: String) {
        require(token.trim().startsWith("eyJ") && token.trim().length >= 80) {
            "Неверный формат Cloudflare Tunnel Token."
        }
        preferences(context).edit().putString("tunnel_token", token.trim()).apply()
    }

    fun hasToken(context: Context): Boolean =
        !preferences(context).getString("tunnel_token", null).isNullOrBlank()

    fun clearToken(context: Context) {
        preferences(context).edit().remove("tunnel_token").apply()
    }

    fun isRunning(): Boolean = synchronized(processLock) {
        tunnelProcess?.isAlive == true
    }

    suspend fun start(context: Context): Process = withContext(Dispatchers.IO) {
        synchronized(processLock) {
            check(tunnelProcess?.isAlive != true) { "Cloudflare Tunnel уже запущен." }
        }
        val token = preferences(context).getString("tunnel_token", null)
            ?: throw IllegalStateException("Сначала сохраните Cloudflare Tunnel Token.")
        require(android.os.Build.SUPPORTED_ABIS.contains("arm64-v8a")) {
            "Cloudflare Tunnel поддерживается только на ARM64."
        }

        val installer = AlpineRuntimeInstaller(context)
        if (!installer.installed()) installer.install()
        val runtime = File(context.filesDir, "runtime")
        val rootfs = File(runtime, "rootfs")
        require(File(rootfs, "bin/sh").isFile) { "Не удалось подготовить Alpine runtime." }
        val binary = File(rootfs, "usr/local/bin/cloudflared")
        if (!binary.isFile || !binary.canExecute()) {
            val downloaded = File(runtime, "cloudflared-$VERSION")
            downloadAndVerify(downloaded)
            binary.parentFile?.mkdirs()
            downloaded.copyTo(binary, overwrite = true)
            downloaded.delete()
            binary.setExecutable(true, false)
        }

        val tokenFile = File(runtime, "cloudflare-token")
        tokenFile.writeText(token)
        tokenFile.setReadable(false, false)
        tokenFile.setWritable(false, false)
        tokenFile.setReadable(true, true)
        tokenFile.setWritable(true, true)

        val proot = File(runtime, "bin/proot")
        require(proot.canExecute()) { "PRoot не установлен." }
        val command = listOf(
            proot.absolutePath, "-0", "-r", rootfs.absolutePath,
            "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-b", "${context.filesDir.absolutePath}:/host",
            "/usr/local/bin/cloudflared", "tunnel", "--no-autoupdate",
            "run", "--token-file", "/host/runtime/cloudflare-token"
        )
        val logDir = File(context.filesDir, "logs").apply { mkdirs() }
        File(logDir, "cloudflare-tunnel.log").writeText("[NullarcHost] Starting cloudflared $VERSION\n")
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        synchronized(processLock) {
            check(tunnelProcess?.isAlive != true) { "Cloudflare Tunnel уже запущен." }
            tunnelProcess = process
        }
        process
    }

    fun stop() {
        synchronized(processLock) {
            tunnelProcess?.let { process ->
                process.destroy()
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
            }
            tunnelProcess = null
        }
    }

    fun finish(process: Process) {
        synchronized(processLock) {
            if (tunnelProcess === process) tunnelProcess = null
        }
    }

    private fun downloadAndVerify(target: File) {
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, target.name + ".part")
        val connection = URL(BINARY_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20000
            connection.readTimeout = 120000
            connection.setRequestProperty("User-Agent", "NullarcHost/0.4")
            check(connection.responseCode in 200..299) {
                "Не удалось загрузить cloudflared: HTTP ${connection.responseCode}"
            }
            connection.inputStream.use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 60L * 1024 * 1024) { "Размер cloudflared превышает лимит." }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }
        val digest = MessageDigest.getInstance("SHA-256")
        partial.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        require(actual == BINARY_SHA256) {
            partial.delete()
            "Проверка SHA-256 cloudflared завершилась ошибкой."
        }
        check(partial.renameTo(target)) { "Не удалось сохранить cloudflared." }
    }
}
