package com.v2ray.ang.handler

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.util.LogUtil
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

/**
 * Bulut VPN: Firestore-dan (admin panelde goşulan) VPN kodlaryny alyp, programmanyň
 * serwer sanawyna ýazýar. Firebase SDK ulanylmaýar, diňe REST (OkHttp) bilen işleýär.
 */
object BulutSync {
    private const val API_KEY = "AIzaSyD3bicRO8THygvSs2PUjL-JPfyJA8S1nLo"
    private const val PROJECT = "bulut-vpn-1bb73"
    private const val SUB_ID = "bulut-cloud"
    private const val BASE = "https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents"

    private val client = OkHttpClient()
    private val jsonType = "application/json".toMediaType()
    private val prefs
        get() = AngApplication.application.getSharedPreferences("bulut_sync", Context.MODE_PRIVATE)

    private fun saveTokens(idToken: String, refresh: String, expiresIn: String) {
        val ttl = (expiresIn.toLongOrNull() ?: 3600L) - 120L
        prefs.edit()
            .putString("idToken", idToken)
            .putString("refresh", refresh)
            .putLong("exp", System.currentTimeMillis() + ttl * 1000L)
            .apply()
    }

    private fun post(request: Request): JsonObject? {
        client.newCall(request).execute().use { r ->
            val body = r.body?.string()
            if (!r.isSuccessful || body.isNullOrBlank()) {
                LogUtil.e(AppConfig.TAG, "BulutSync request failed: ${r.code}")
                return null
            }
            return JsonParser.parseString(body).asJsonObject
        }
    }

    private fun anonymousSignUp(): String? {
        val req = Request.Builder()
            .url("https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$API_KEY")
            .post("{\"returnSecureToken\":true}".toRequestBody(jsonType))
            .build()
        val o = post(req) ?: return null
        val id = o.get("idToken")?.asString ?: return null
        saveTokens(id, o.get("refreshToken")?.asString ?: "", o.get("expiresIn")?.asString ?: "3600")
        return id
    }

    private fun refreshToken(refresh: String): String? {
        val req = Request.Builder()
            .url("https://securetoken.googleapis.com/v1/token?key=$API_KEY")
            .post(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).build())
            .build()
        val o = post(req) ?: return null
        val id = o.get("id_token")?.asString ?: return null
        saveTokens(id, o.get("refresh_token")?.asString ?: refresh, o.get("expires_in")?.asString ?: "3600")
        return id
    }

    private fun token(): String? {
        val saved = prefs.getString("idToken", null)
        if (saved != null && System.currentTimeMillis() < prefs.getLong("exp", 0L)) return saved
        val refresh = prefs.getString("refresh", null)
        if (!refresh.isNullOrBlank()) {
            refreshToken(refresh)?.let { return it }
        }
        return anonymousSignUp()
    }

    private fun get(url: String, token: String): JsonObject? =
        post(Request.Builder().url(url).header("Authorization", "Bearer $token").build())

    private fun str(fields: JsonObject, key: String): String =
        fields.getAsJsonObject(key)?.get("stringValue")?.asString ?: ""

    /** Ýeke-täk sinhronizasiýa. Sanaw täzelense true gaýtarýar. Fon akymynda çagyr. */
    @Synchronized
    fun sync(force: Boolean = false): Boolean {
        val tk = token() ?: return false

        val meta = get("$BASE/meta/config", tk)
        val version = meta?.getAsJsonObject("fields")?.getAsJsonObject("version")
            ?.get("integerValue")?.asString ?: "0"
        if (!force && prefs.getString("version", null) == version && MmkvManager.decodeSubscription(SUB_ID) != null) {
            return false
        }

        val list = get("$BASE/configs?pageSize=300", tk) ?: return false
        val lines = mutableListOf<String>()
        list.getAsJsonArray("documents")?.forEach { el ->
            val fields = el.asJsonObject.getAsJsonObject("fields") ?: return@forEach
            val active = fields.getAsJsonObject("active")?.get("booleanValue")?.asBoolean ?: true
            val code = str(fields, "code").trim()
            if (!active || code.isEmpty()) return@forEach
            val name = str(fields, "name").ifBlank { "Bulut" }
            val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            lines.add(code.substringBefore("#") + "#" + encoded)
        }

        if (MmkvManager.decodeSubscription(SUB_ID) == null) {
            MmkvManager.encodeSubscription(SUB_ID, SubscriptionItem(remarks = "Bulut VPN"))
        }
        if (lines.isEmpty()) {
            MmkvManager.removeServerViaSubid(SUB_ID)
        } else {
            val (count, _) = AngConfigManager.importBatchConfig(lines.joinToString("\n"), SUB_ID, false)
            if (count <= 0) return false
        }
        prefs.edit().putString("version", version).apply()
        return true
    }
}
