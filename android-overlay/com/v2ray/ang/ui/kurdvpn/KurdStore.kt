package com.v2ray.ang.ui.kurdvpn

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class ConfigEntry(val id: String, val raw: String, val folders: Set<String>, val trashed: Boolean = false, val favorite: Boolean = false)
internal data class SubscriptionEntry(val id: String, val label: String, val url: String)
internal data class DnsEntry(val id: String, val label: String, val domain: String, val key: String, val resolvers: String, val method: String = "ChaCha20")

/** AndroidKeyStore AES-GCM: protect private config URLs and DNS shared keys at rest. */
internal class KurdStore(context: Context) {
    private val pref = context.getSharedPreferences("kurdvpn_private_v02", Context.MODE_PRIVATE)
    private val alias = "kurdvpn-v02-aes"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }

    private fun save(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val result = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(iv + result, Base64.NO_WRAP)
        check(pref.edit().putString(name, encoded).commit())
    }
    private fun load(name: String, fallback: String): String {
        val encoded = pref.getString(name, null) ?: return fallback
        return try {
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        } catch (_: Exception) { fallback }
    }

    fun configs(): List<ConfigEntry> = try {
        val data = JSONArray(load("configs", "[]"))
        (0 until data.length()).map { i ->
            val o = data.getJSONObject(i)
            val folders = o.optJSONArray("folders") ?: JSONArray()
            ConfigEntry(o.getString("id"), o.getString("uri"),
                (0 until folders.length()).map { folders.getString(it) }.toSet(), o.optBoolean("trashed"), o.optBoolean("favorite"))
        }
    } catch (_: Exception) { emptyList() }

    fun saveConfigs(data: List<ConfigEntry>) {
        val a = JSONArray()
        data.forEach { e -> a.put(JSONObject().put("id", e.id).put("uri", e.raw)
            .put("folders", JSONArray(e.folders.toList())).put("trashed", e.trashed).put("favorite", e.favorite)) }
        save("configs", a.toString())
    }

    fun groups(): List<String> = try {
        val a = JSONArray(load("groups", "[\"اصلی\",\"پرسرعت\",\"پشتیبان\",\"گیمینگ\"]"))
        (0 until a.length()).map { a.getString(it) }.distinct()
    } catch (_: Exception) { listOf("اصلی", "پرسرعت", "پشتیبان", "گیمینگ") }
    fun saveGroups(groups: List<String>) = save("groups", JSONArray(groups).toString())

    fun dns(): List<DnsEntry> = try {
        val a = JSONArray(load("dns", "[]"))
        (0 until a.length()).map { i -> val o = a.getJSONObject(i)
            DnsEntry(o.getString("id"), o.getString("label"), o.getString("domain"), o.getString("key"), o.getString("resolvers"), o.optString("method", "ChaCha20")) }
    } catch (_: Exception) { emptyList() }
    fun saveDns(data: List<DnsEntry>) {
        val a = JSONArray(); data.forEach { d -> a.put(JSONObject().put("id", d.id)
            .put("label", d.label).put("domain", d.domain).put("key", d.key).put("resolvers", d.resolvers).put("method", d.method)) }
        save("dns", a.toString())
    }
    fun subscriptions(): List<SubscriptionEntry> = try {
        val a = JSONArray(load("subscriptions", "[]"))
        (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            SubscriptionEntry(o.getString("id"), o.getString("label"), o.getString("url"))
        } }
    } catch (_: Exception) { emptyList() }
    fun saveSubscriptions(data: List<SubscriptionEntry>) {
        val arr = JSONArray()
        data.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label).put("url", it.url)) }
        save("subscriptions", arr.toString())
    }

    fun newEntry(link: String, group: String) = ConfigEntry(UUID.randomUUID().toString(), link, setOf(group))
}
