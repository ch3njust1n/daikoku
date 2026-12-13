package com.budgetpilot.app.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/**
 * Resilient HTTP client for Daikoku Mac server communication over Tailscale / LAN.
 *
 * Solves common Android mobile connectivity issues:
 * 1. MagicDNS hiccups (UnknownHostException on Private DNS / 5G) -> automatic failover to
 *    direct Tailscale IPv4 (100.121.57.83) on the configured port.
 * 2. Stale HttpURLConnection pooled sockets across Wi-Fi <-> 5G <-> VPN transitions ->
 *    forces "Connection: close" on one-shot REST calls and retries across failover candidates.
 * 3. Remembers the last working base URL in memory so subsequent calls succeed on attempt #1.
 */
object ServerClient {

    const val DEFAULT_PORT = 8790
    const val DEFAULT_MAGIC_DNS_URL = "http://justins-macbook-air.tail6f17e9.ts.net:$DEFAULT_PORT"
    const val DEFAULT_TAILSCALE_IP = "100.121.57.83"

    @Volatile
    private var lastGoodBaseUrl: String? = null

    @Volatile
    private var learnedFallbackIp: String = DEFAULT_TAILSCALE_IP

    data class HttpResult(
        val code: Int,
        val body: String,
        val baseUrl: String,
    ) {
        val isSuccess: Boolean get() = code in 200..299
    }

    fun resetCache() {
        lastGoodBaseUrl = null
    }

    fun learnFallbackIp(ip: String?) {
        val clean = ip?.trim().orEmpty()
        if (clean.isNotBlank() && clean != "127.0.0.1" && clean != "localhost") {
            learnedFallbackIp = clean
        }
    }

    /**
     * Build ordered, deduplicated list of candidate server base URLs.
     */
    fun candidateBaseUrls(configuredUrl: String): List<String> {
        val clean = configuredUrl.trim().trimEnd('/')
        if (clean.isBlank()) return emptyList()

        val out = LinkedHashSet<String>()

        // 1. Prefer the last-known working endpoint if it shares the same port
        val cfgUri = runCatching { URI(clean) }.getOrNull()
        val scheme = cfgUri?.scheme?.takeIf { it == "http" || it == "https" } ?: "http"
        val port = cfgUri?.port?.takeIf { it > 0 } ?: DEFAULT_PORT
        val host = cfgUri?.host.orEmpty()

        lastGoodBaseUrl?.let { cached ->
            val cachedPort = runCatching { URI(cached).port }.getOrNull() ?: DEFAULT_PORT
            if (cachedPort == port) out += cached
        }

        // 2. Configured primary URL (e.g. Tailscale MagicDNS hostname)
        out += clean

        // 3. Direct Tailscale IPv4 fallback (bypasses MagicDNS UnknownHostException)
        if (host != learnedFallbackIp && learnedFallbackIp.isNotBlank()) {
            out += "$scheme://$learnedFallbackIp:$port"
        }
        if (host != DEFAULT_TAILSCALE_IP && learnedFallbackIp != DEFAULT_TAILSCALE_IP) {
            out += "$scheme://$DEFAULT_TAILSCALE_IP:$port"
        }

        return out.toList()
    }

    /**
     * Execute a one-shot REST request with automatic failover across MagicDNS and direct Tailscale IP.
     *
     * IMPORTANT: For mutating POST/PUT/DELETE requests, once the request body has been transmitted to
     * the server we NEVER retry on read timeout (prevents duplicate chat messages / duplicate writes).
     */
    fun request(
        settings: AppSettings,
        pathWithQuery: String,
        method: String = "GET",
        jsonBody: String? = null,
        connectTimeoutMs: Int = 5_000,
        readTimeoutMs: Int = 12_000,
        retryOnReadTimeout: Boolean = (method.uppercase() == "GET"),
    ): HttpResult {
        val candidates = candidateBaseUrls(settings.cdcServerUrl)
        if (candidates.isEmpty()) {
            throw IOException("Server URL not configured")
        }
        val token = settings.cdcToken.trim()
        val cleanPath = if (pathWithQuery.startsWith("/")) pathWithQuery else "/$pathWithQuery"
        var lastError: Exception? = null
        var anyBodySent = false

        // Up to 2 passes if connection failed BEFORE any request bytes were sent (absorbs Tailscale/Wi-Fi handoffs)
        for (attempt in 0..1) {
            if (attempt > 0) {
                if (anyBodySent) break
                lastGoodBaseUrl = null
                runCatching { Thread.sleep(600L) }
            }
            val currentCandidates = if (attempt == 0) candidates else candidateBaseUrls(settings.cdcServerUrl)
            for (base in currentCandidates) {
                var conn: HttpURLConnection? = null
                var bodySent = false
                try {
                    conn = (URL("$base$cleanPath").openConnection() as HttpURLConnection).apply {
                        requestMethod = method
                        connectTimeout = connectTimeoutMs
                        readTimeout = readTimeoutMs
                        useCaches = false
                        // Prevent reusing dead half-open sockets after Wi-Fi/5G/Tailscale VPN handoffs
                        setRequestProperty("Connection", "close")
                        if (token.isNotBlank()) {
                            setRequestProperty("X-Webhook-Token", token)
                        }
                        if (jsonBody != null) {
                            doOutput = true
                            setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        }
                    }
                    if (jsonBody != null) {
                        conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                        bodySent = true
                        anyBodySent = true
                    }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader()?.readText().orEmpty()
                    lastGoodBaseUrl = base
                    return HttpResult(code = code, body = body, baseUrl = base)
                } catch (e: Exception) {
                    lastError = e
                    // If a mutating request already transmitted its body and timed out waiting for the response,
                    // do NOT re-transmit to a fallback endpoint (the server is already processing it!).
                    if (bodySent && !retryOnReadTimeout && e is java.net.SocketTimeoutException) {
                        throw e
                    }
                    if (lastGoodBaseUrl == base) {
                        lastGoodBaseUrl = null
                    }
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
        }
        throw lastError ?: IOException("Unable to reach Daikoku server")
    }

    /**
     * Quick health probe to lock onto the fastest reachable endpoint.
     */
    fun probeHealth(settings: AppSettings): Boolean {
        return runCatching {
            val res = request(
                settings = settings,
                pathWithQuery = "/api/health",
                method = "GET",
                connectTimeoutMs = 3_500,
                readTimeoutMs = 4_000,
            )
            if (res.isSuccess) {
                val obj = org.json.JSONObject(res.body)
                learnFallbackIp(obj.optString("tailscale_ip").ifBlank { obj.optString("lan_ip") })
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    /**
     * Open an SSE connection to /api/cdc/stream trying failover candidates.
     */
    fun openSseConnection(
        settings: AppSettings,
        sinceSeq: Long,
        connectTimeoutMs: Int = 7_000,
        readTimeoutMs: Int = 25_000,
    ): Pair<String, HttpURLConnection> {
        val candidates = candidateBaseUrls(settings.cdcServerUrl)
        if (candidates.isEmpty()) throw IOException("Server URL not configured")
        val token = settings.cdcToken.trim()
        var lastError: Exception? = null

        for (base in candidates) {
            var conn: HttpURLConnection? = null
            try {
                // Authenticate via X-Webhook-Token header only (never expose token in URL query string)
                val streamUrl = "$base/api/cdc/stream?since=$sinceSeq"
                conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "text/event-stream")
                    setRequestProperty("Cache-Control", "no-cache")
                    if (token.isNotBlank()) setRequestProperty("X-Webhook-Token", token)
                    useCaches = false
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                }
                val code = conn.responseCode
                if (code == 200 || code == 401 || code == 403) {
                    if (code == 200) lastGoodBaseUrl = base
                    return base to conn
                }
                runCatching { conn.disconnect() }
                lastError = IOException("HTTP $code from $base")
            } catch (e: Exception) {
                runCatching { conn?.disconnect() }
                if (lastGoodBaseUrl == base) lastGoodBaseUrl = null
                lastError = e
            }
        }
        throw lastError ?: IOException("Unable to connect to CDC stream")
    }
}
