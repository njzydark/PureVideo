package dev.njzy.purevideo.core.storage

import android.content.Context
import android.security.keystore.*
import com.google.gson.Gson
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.plugin.PluginStorageBackend
import java.security.KeyStore
import java.util.Base64
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

// Gson maps enum values from newer builds to null even for non-null Kotlin properties.
// Ignore unsupported sources in this build without rewriting their encrypted records.
internal fun Gson.readSupportedSource(json: String): SourceInstance? {
    val source = fromJson(json, SourceInstance::class.java) ?: return null
    val kind: Kind? = source.kind
    return source.takeIf { kind != null }
}

class Vault(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("library", 0)
    private val gson = Gson()
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val vaultLock = Any()

    private fun key(id: String): SecretKey {
        val alias = "pure.$id"
        return keys.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                alias,
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setBlockModes("GCM")
                            .setEncryptionPaddings("NoPadding")
                            .build()
                    )
                }
                .generateKey()
    }

    fun save(s: SourceInstance, commitSync: Boolean = false) {
        if (s.kind == Kind.LINK) return
        synchronized(vaultLock) {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key(s.id))
            val data = c.iv + c.doFinal(gson.toJson(s).toByteArray())
            val editor = prefs.edit().putString("server." + s.id, Base64.getEncoder().encodeToString(data))
            if (commitSync) editor.commit() else editor.apply()
        }
    }

    private fun embyViewsPrefKey(sourceId: String) = "emby_views_pref:$sourceId"

    fun remove(id: String) {
        synchronized(vaultLock) {
            prefs.edit().remove("server." + id).remove("history." + id).remove(embyViewsPrefKey(id)).apply()
            keys.deleteEntry("pure.$id")
        }
    }

    private fun pluginStoragePrefKey(namespace: String) = "plugin_store.${digest(namespace)}"

    private fun pluginStorageKeyAlias(namespace: String) = "plugin.${digest(namespace).take(24)}"

    fun readPluginStorageMap(namespace: String): MutableMap<String, String> {
        val raw = get(pluginStoragePrefKey(namespace))
        if (raw.isBlank()) return linkedMapOf()
        return runCatching {
            val b = Base64.getDecoder().decode(raw)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(
                Cipher.DECRYPT_MODE,
                key(pluginStorageKeyAlias(namespace)),
                GCMParameterSpec(128, b, 0, 12),
            )
            val json = String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
            val obj = com.google.gson.JsonParser.parseString(json).asJsonObject
            val out = linkedMapOf<String, String>()
            obj.entrySet().forEach { (k, v) ->
                if (!v.isJsonNull) out[k] = v.asString
            }
            out
        }.getOrElse { linkedMapOf() }
    }

    fun writePluginStorageMap(namespace: String, map: Map<String, String>) {
        val prefKey = pluginStoragePrefKey(namespace)
        if (map.isEmpty()) {
            clearPluginStorageNamespace(namespace)
            return
        }
        val obj = com.google.gson.JsonObject()
        map.forEach { (k, v) -> obj.addProperty(k, v) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(pluginStorageKeyAlias(namespace)))
        val data = c.iv + c.doFinal(obj.toString().toByteArray(Charsets.UTF_8))
        val encoded = Base64.getEncoder().encodeToString(data)
        // Track namespace index so uninstalling a plugin wipes every source namespace cleanly
        val index = readPluginNamespaceIndex().toMutableSet()
        index.add(namespace)
        prefs.edit()
            .putString(prefKey, encoded)
            .putString("plugin_store_index", index.joinToString("\n"))
            .apply()
    }

    fun clearPluginStorageNamespace(namespace: String) {
        val prefKey = pluginStoragePrefKey(namespace)
        val index = readPluginNamespaceIndex().filterNot { it == namespace }
        prefs.edit()
            .remove(prefKey)
            .putString("plugin_store_index", index.joinToString("\n"))
            .apply()
        runCatching { keys.deleteEntry("pure.${pluginStorageKeyAlias(namespace)}") }
    }

    fun clearAllPluginStorage(pluginId: String) {
        val prefix = "$pluginId:"
        val matching = readPluginNamespaceIndex().filter { it.startsWith(prefix) || it == pluginId }
        matching.forEach { ns -> clearPluginStorageNamespace(ns) }
    }

    private fun readPluginNamespaceIndex(): List<String> =
        get("plugin_store_index").split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun pluginStorageBackend(): PluginStorageBackend =
        object : PluginStorageBackend {
            @Synchronized
            override fun get(namespace: String, key: String): String? =
                readPluginStorageMap(namespace)[key]

            @Synchronized
            override fun set(namespace: String, key: String, value: String) {
                val map = readPluginStorageMap(namespace)
                map[key] = value
                writePluginStorageMap(namespace, map)
            }

            @Synchronized
            override fun remove(namespace: String, key: String) {
                val map = readPluginStorageMap(namespace)
                if (map.remove(key) != null) {
                    writePluginStorageMap(namespace, map)
                }
            }

            @Synchronized
            override fun clear(namespace: String) {
                clearPluginStorageNamespace(namespace)
            }

            @Synchronized
            override fun keys(namespace: String): List<String> =
                readPluginStorageMap(namespace).keys.toList()
        }

    fun sources() =
        prefs.all.keys
            .filter { it.startsWith("server.") }
            .mapNotNull { k ->
                runCatching {
                        val b = Base64.getDecoder().decode(get(k))
                        val c = Cipher.getInstance("AES/GCM/NoPadding")
                        c.init(
                            Cipher.DECRYPT_MODE,
                            key(k.substringAfter('.')),
                            GCMParameterSpec(128, b, 0, 12),
                        )
                        gson.readSupportedSource(String(c.doFinal(b, 12, b.size - 12)))
                    }
                    .getOrNull()
            }

    fun get(k: String) = prefs.getString(k, "").orEmpty()

    fun set(k: String, v: String) = prefs.edit().putString(k, v).apply()

    fun readEmbyLibraryDisplayPref(sourceId: String): EmbyLibraryDisplayPref {
        if (sourceId.isBlank()) return EmbyLibraryDisplayPref()
        return parseEmbyLibraryDisplayPref(get(embyViewsPrefKey(sourceId)))
    }

    fun writeEmbyLibraryDisplayPref(sourceId: String, pref: EmbyLibraryDisplayPref) {
        if (sourceId.isBlank()) return
        val encoded = encodeEmbyLibraryDisplayPref(pref)
        if (encoded.isEmpty()) {
            prefs.edit().remove(embyViewsPrefKey(sourceId)).apply()
        } else {
            set(embyViewsPrefKey(sourceId), encoded)
        }
    }

    fun isOnboardingDismissed(): Boolean = get("onboarding.dismissed") == "1"

    fun setOnboardingDismissed(dismissed: Boolean) {
        set("onboarding.dismissed", if (dismissed) "1" else "0")
    }

    fun portalLastFocusId(): String = get("onboarding.last_focus_id")

    fun setPortalLastFocusId(id: String) {
        if (id.isNotBlank()) set("onboarding.last_focus_id", id)
    }

    fun readGlobalCinemaPrefs(): GlobalCinemaPrefs? {
        val raw = get("global.cinema.prefs")
        if (raw.isBlank()) return null
        val sanitized = parseGlobalCinemaPrefsJson(raw, gson) ?: return null
        val cleanJson = gson.toJson(sanitized)
        // Strip legacy Tier 1 keys (colorMap/autoCrop/mvcAutoCrop/stereoDisparity/etc.) on first read
        if (cleanJson != raw) {
            set("global.cinema.prefs", cleanJson)
        }
        return sanitized
    }

    fun writeGlobalCinemaPrefs(g: GlobalCinemaPrefs) {
        set("global.cinema.prefs", gson.toJson(sanitizeGlobalCinemaPrefs(g)))
    }

    fun read(t: PlaybackTarget): Prefs {
        val isBili = t.source.kind == Kind.BILI
        val isPlugin = t.source.kind == Kind.PLUGIN
        val isMvc3d = t.title?.stereo == true
        val detected =
            detectStereoOnOpen(
                isMvc3d = isMvc3d,
                name = t.item.name,
                url = t.url,
                tags = t.item.tags,
            )
        // Tier 2: load strictly per-video pos/audio/text; ignore any legacy Tier 1/Tier 3 fields in t.key JSON
        val savedVideo =
            temporary[t.key]
                ?: get(t.key).takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { gson.fromJson(raw, PersistedVideoPrefs::class.java) }.getOrNull()
                }
        val global = readGlobalCinemaPrefs()
        return resolveOpenedVideoPrefs(
            savedVideo = savedVideo,
            global = global,
            isBili = isBili,
            defaultPos = t.item.progress,
            detectedStereo = detected,
            isPlugin = isPlugin,
        )
    }

    private val temporary = mutableMapOf<String, PersistedVideoPrefs>()

    fun history(s: SourceInstance): List<History> {
        val data = get("history." + s.id)
        if (data.isBlank()) return emptyList()
        return runCatching {
                val b = Base64.getDecoder().decode(data)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key(s.id), GCMParameterSpec(128, b, 0, 12))
                gson
                    .fromJson(String(c.doFinal(b, 12, b.size - 12)), Array<History>::class.java)
                    .toList()
            }
            .getOrDefault(emptyList())
    }

    fun write(t: PlaybackTarget, p: Prefs, parent: String) {
        // Tier 2: persist strictly per-video pos, audio, and text (zero Tier 1 session overrides on disk)
        val persisted = extractPersistedVideoPrefs(sanitizePrefsForPersistence(p))
        val s = t.source
        if (s.kind == Kind.LINK) {
            temporary[t.key] = persisted
            return
        }
        set(t.key, gson.toJson(persisted))
        val e = t.item
        if (s.kind == Kind.DAV && ("?" in e.id || "?" in parent)) return
        val row =
            History(e.id, e.version, e.aid, e.name, parent, t.key, p.pos, t.title?.id.orEmpty())
        val rows = (listOf(row) + history(s)).distinctBy { it.key }.take(60)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(s.id))
        set(
            "history." + s.id,
            Base64.getEncoder().encodeToString(c.iv + c.doFinal(gson.toJson(rows).toByteArray())),
        )
    }
}
