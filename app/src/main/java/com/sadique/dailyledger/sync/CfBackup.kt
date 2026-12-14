package com.sadique.dailyledger.sync

import com.sadique.dailyledger.ai.GeminiGateway
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Transport for the owner's Cloudflare Worker backup store.
 * The Worker encrypts every copy server-side (AES-256-GCM, key held in the Worker),
 * so no key or passphrase is ever needed on the phone. Blocking calls - use on IO.
 *
 * When the caller could get one, the signed-in user's Firebase ID token
 * rides along as `Authorization: Bearer …`, in addition to — never instead
 * of — the app token the current Worker expects. That only becomes real
 * authentication once the Worker verifies the token and checks it against
 * the requested user; until then it changes nothing the Worker accepts.
 */
object CfBackup {
    private const val BASE = "https://dailyledger-ai.sadique6571.workers.dev"

    internal fun backupUrl(ownerId: String, slot: String? = null): String {
        // Account ids and slot names are data, not URL syntax: a stray & or
        // # in one must not turn into another query parameter.
        fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        val query = "user=" + encode(ownerId) + (slot?.let { "&slot=" + encode(it) } ?: "")
        return "$BASE/backup?$query"
    }

    private fun HttpURLConnection.authorize(idToken: String?) {
        setRequestProperty("x-app-token", GeminiGateway.APP_TOKEN)
        if (!idToken.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $idToken")
    }

    fun put(ownerId: String, json: String, idToken: String? = null) {
        val connection = (URL(backupUrl(ownerId)).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            authorize(idToken)
        }
        try {
            connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) throw DriveHttpException(code, "")
        } finally {
            connection.disconnect()
        }
    }

    /** Returns the decrypted snapshot JSON, or null when no copy exists in that slot. */
    fun get(ownerId: String, slot: String = "latest", idToken: String? = null): String? {
        val connection = (URL(backupUrl(ownerId, slot)).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            authorize(idToken)
        }
        try {
            return when (val code = connection.responseCode) {
                404 -> null
                in 200..299 -> connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                else -> throw DriveHttpException(code, "")
            }
        } finally {
            connection.disconnect()
        }
    }
}
