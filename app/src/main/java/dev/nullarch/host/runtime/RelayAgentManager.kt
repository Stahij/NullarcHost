package dev.nullarch.host.runtime

import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

object RelayAgentManager {
    data class Config(val gatewayUrl: String, val siteId: String, val token: String, val localPort: Int)

    private const val PREFS = "nullarchost_relay_secure"
    private const val KEY_URL = "gateway_url"
    private const val KEY_SITE = "site_id"
    private const val KEY_TOKEN = "agent_token"
    private const val KEY_PORT = "local_port"
    private val running = AtomicBoolean(false)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var config: Config? = null
    @Volatile private var retryDelay = 1000L
    @Volatile private var logListener: ((String) -> Unit)? = null
    private val scheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()

    @Suppress("DEPRECATION")
    private fun preferences(context: Context) = EncryptedSharedPreferences.create(
        context,
        PREFS,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun saveConfig(context: Context, gatewayUrl: String, siteId: String, token: String, localPort: Int) {
        val normalized = gatewayUrl.trim().trimEnd('/')
        val uri = URI(normalized)
        require(uri.scheme in listOf("https", "wss")) { "Gateway должен использовать HTTPS или WSS." }
        require(!uri.host.isNullOrBlank()) { "Укажите корректный адрес Gateway." }
        require(siteId.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Site ID: 1–64 символа, латиница, цифры, _ или -." }
        require(token.trim().length >= 32) { "Relay Token должен содержать не менее 32 символов." }
        require(localPort in 1..65535) { "Порт должен быть в диапазоне 1–65535." }
        preferences(context).edit()
            .putString(KEY_URL, normalized)
            .putString(KEY_SITE, siteId)
            .putString(KEY_TOKEN, token.trim())
            .putInt(KEY_PORT, localPort)
            .apply()
    }

    fun hasConfig(context: Context): Boolean = runCatching {
        val p = preferences(context)
        !p.getString(KEY_URL, null).isNullOrBlank() &&
            !p.getString(KEY_SITE, null).isNullOrBlank() &&
            !p.getString(KEY_TOKEN, null).isNullOrBlank() &&
            p.getInt(KEY_PORT, 0) in 1..65535
    }.getOrDefault(false)

    fun start(context: Context, onLog: (String) -> Unit = {}) {
        if (!running.compareAndSet(false, true)) return
        val p = preferences(context)
        val loaded = Config(
            p.getString(KEY_URL, "") ?: "",
            p.getString(KEY_SITE, "") ?: "",
            p.getString(KEY_TOKEN, "") ?: "",
            p.getInt(KEY_PORT, 0)
        )
        if (loaded.gatewayUrl.isBlank() || loaded.siteId.isBlank() || loaded.token.isBlank() || loaded.localPort !in 1..65535) {
            running.set(false)
            throw IllegalStateException("Сначала сохраните настройки Relay Gateway.")
        }
        config = loaded
        logListener = onLog
        retryDelay = 1000L
        connect()
    }

    private fun connect() {
        if (!running.get()) return
        val cfg = config ?: return
        val base = cfg.gatewayUrl.replaceFirst(Regex("^https://"), "wss://")
        val wsUrl = base.replaceFirst(Regex("^http://"), "ws://") + "/agent/" + cfg.siteId
        val request = Request.Builder().url(wsUrl).header("Authorization", "Bearer " + cfg.token).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                retryDelay = 1000L
                logListener?.invoke("Relay Gateway подключён.")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleRequest(webSocket, text, cfg)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleRequest(webSocket, bytes.utf8(), cfg)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                logListener?.invoke("Relay отключён: $code")
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                logListener?.invoke("Relay connection error: ${t.message ?: "unknown"}")
                scheduleReconnect()
            }
        })
    }

    private fun handleRequest(webSocket: WebSocket, raw: String, cfg: Config) {
        try {
            val message = JSONObject(raw)
            if (message.optString("type") != "request") return
            val id = message.getString("id")
            val method = message.optString("method", "GET").uppercase()
            val path = message.optString("path", "/")
            require(path.startsWith("/") && !path.startsWith("//")) { "Invalid request path" }
            val body = Base64.decode(message.optString("body", ""), Base64.DEFAULT)
            val headers = message.optJSONObject("headers") ?: JSONObject()
            val requestBuilder = Request.Builder().url("http://127.0.0.1:${cfg.localPort}$path")
            val contentType = headers.optString("content-type", "application/octet-stream")
            val requestBody = if (method in listOf("GET", "HEAD")) null
                else body.toRequestBody(contentType.toMediaTypeOrNull())
            requestBuilder.method(method, requestBody)
            val iterator = headers.keys()
            while (iterator.hasNext()) {
                val name = iterator.next()
                if (name.lowercase() in HOP_BY_HOP || name.equals("host", true) || name.equals("content-length", true)) continue
                val value = headers.optString(name)
                if (value.isNotBlank()) requestBuilder.header(name, value)
            }
            client.newCall(requestBuilder.build()).execute().use { response ->
                val responseHeaders = JSONObject()
                for (name in response.headers.names()) {
                    if (name.lowercase() !in HOP_BY_HOP && !name.equals("content-length", true)) {
                        responseHeaders.put(name.lowercase(), response.header(name).orEmpty())
                    }
                }
                val responseBytes = response.body?.bytes() ?: ByteArray(0)
                val payload = JSONObject()
                    .put("type", "response")
                    .put("id", id)
                    .put("status", response.code)
                    .put("headers", responseHeaders)
                    .put("body", Base64.encodeToString(responseBytes, Base64.NO_WRAP))
                webSocket.send(payload.toString())
            }
        } catch (error: Exception) {
            logListener?.invoke("Ошибка обработки Relay request: ${error.message}")
        }
    }

    private fun scheduleReconnect() {
        if (!running.get()) return
        val delay = retryDelay
        retryDelay = min(retryDelay * 2, 60000L)
        scheduler.schedule({ connect() }, delay, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        running.set(false)
        socket?.close(1000, "User stopped relay")
        socket = null
        config = null
        logListener?.invoke("Relay остановлен.")
        logListener = null
    }

    fun isRunning(): Boolean = running.get()

    private val HOP_BY_HOP = setOf(
        "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
        "te", "trailer", "transfer-encoding", "upgrade"
    )
}
