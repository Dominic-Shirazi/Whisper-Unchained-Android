// This file manages persistent configuration for Whisper Unchained.
// It is called by MainActivity, FloatingButtonService, and ApiClient.
// Inputs: User inputs from Settings UI or QR code scan, with sensitive credentials (API keys) protected by hardware-backed KeyStore AES-256-GCM.
// Outputs: Provider settings (base URL, API key, model, prompt hints), behavioral flags (auto-trim, boot start, Tailscale auto-restart), and injection mode.
// It resolves endpoints according to the OpenAI standard (/v1/audio/transcriptions, /health, /v1/models) and migrates legacy URLs cleanly.
// Reason for edit: Persist cached PC skills list (cachedPcSkillsJson) across restarts and resolve paired-PC or phone-local skills in getSkillsForOnDeviceAiService() per contract 05 §7 item 2 (F-80).
// Reason for edit: Add phone-local skills storage (localSkillsJson, getLocalSkills/saveLocalSkills), usesLocalSkills(), and one-time PC-copy migration flag per contract 05 §7 (F-79).
// Reason for edit: Add OnDeviceTextFixer 3-way choice (Nothing / Your PC / An AI service), usesCloudAiService(), hasAiServiceConfigured(), and normalizeChatCompletionsUrl() per contract 05 §6 (F-78).
// Reason for edit: Add onDeviceUsePcAi toggle, hasPairedPc()/usesPcAi() helpers, and getProcessTextUrl() for F-77 (phone transcribes, PC's AI fixes text).
// Reason for edit: Ensure applyQrPayload resets transcriptionTarget to TranscriptionTarget.PC.id so pairing a PC always activates PC mode for both Type pill and mic tap per F-73.
// Reason for edit: Add on-device model and download preferences per contract 05 §2.3 & §2.6.
// Reason for edit: Accurate provider info (corrected Together pricing, realistic speed claims, verified privacy summaries, pricing URLs) per F-27.
// Reason for edit: Add NameCorrections URL, QueuedMutation queue and immediate local cache sync per F-43.

package com.example.whisperremote.data

// Reason for edit: Added isServerVerified and isSetupDismissedManually tracking for setup checklist per contract F-16.
// Reason for edit: Added QrPayload validation (scheme http/https, non-empty host, /v1 suffix) and host confirmation support per contract F-12.
// Reason for edit: Gate pref repair logs behind BuildConfig.DEBUG to protect privacy in release builds per contract F-9.
// Reason for edit: Encrypt only real secrets (api_key, cleanup_chat_key) and auto-repair/decrypt non-secret preferences (cleanup_punctuation, options, URLs) per Q-3.

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.whisperremote.BuildConfig
import com.example.whisperremote.util.KeyStoreCryptoHelper
import org.json.JSONArray
import org.json.JSONObject

// Reason for edit: Add QueuedMutation model with retry attempts and human-readable describe() per F-43, F-45 & F-60
data class QueuedMutation(
    val id: String = java.util.UUID.randomUUID().toString(),
    val type: String, // "vocab", "name", or "phrases"
    val addWords: List<String> = emptyList(),
    val removeWords: List<String> = emptyList(),
    val setNameCorrections: Map<String, String> = emptyMap(),
    val removeNameCorrections: List<String> = emptyList(),
    val triggerPhrases: List<TriggerPhrase> = emptyList(),
    val attempts: Int = 0
) {
    fun describe(): String {
        return when (type) {
            "vocab" -> {
                when {
                    addWords.isNotEmpty() && removeWords.isNotEmpty() ->
                        "change '${removeWords.first()}' to '${addWords.first()}'"
                    addWords.isNotEmpty() ->
                        "add '${addWords.joinToString()}'"
                    else ->
                        "remove '${removeWords.joinToString()}'"
                }
            }
            "name" -> {
                when {
                    setNameCorrections.isNotEmpty() && removeNameCorrections.isNotEmpty() ->
                        "change '${removeNameCorrections.first()}' to '${setNameCorrections.entries.first().let { "${it.key} → ${it.value}" }}'"
                    setNameCorrections.isNotEmpty() ->
                        "set '${setNameCorrections.entries.joinToString { "${it.key} → ${it.value}" }}'"
                    else ->
                        "remove '${removeNameCorrections.joinToString()}'"
                }
            }
            // Reason for edit: Use "catchphrases" wording in user-visible sync description per catchphrase wording catch-up
            "phrases" -> "save ${triggerPhrases.size} catchphrases"
            else -> "item $id"
        }
    }

    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("type", type)
            if (attempts > 0) put("attempts", attempts)
            if (addWords.isNotEmpty()) put("addWords", JSONArray(addWords))
            if (removeWords.isNotEmpty()) put("removeWords", JSONArray(removeWords))
            if (setNameCorrections.isNotEmpty()) {
                val setObj = JSONObject()
                for ((k, v) in setNameCorrections) setObj.put(k, v)
                put("setNameCorrections", setObj)
            }
            if (removeNameCorrections.isNotEmpty()) put("removeNameCorrections", JSONArray(removeNameCorrections))
            if (triggerPhrases.isNotEmpty()) {
                val phrasesArray = JSONArray()
                triggerPhrases.forEach { phrasesArray.put(it.toJson()) }
                put("triggerPhrases", phrasesArray)
            }
        }
    }

    companion object {
        fun fromJson(json: JSONObject): QueuedMutation {
            val id = json.optString("id", java.util.UUID.randomUUID().toString())
            val type = json.optString("type", "vocab")
            val attempts = json.optInt("attempts", 0)
            val addArray = json.optJSONArray("addWords") ?: JSONArray()
            val addWords = (0 until addArray.length()).map { addArray.getString(it) }
            val removeArray = json.optJSONArray("removeWords") ?: JSONArray()
            val removeWords = (0 until removeArray.length()).map { removeArray.getString(it) }

            val setObj = json.optJSONObject("setNameCorrections")
            val setNameCorrections = mutableMapOf<String, String>()
            if (setObj != null) {
                for (k in setObj.keys()) {
                    setNameCorrections[k] = setObj.getString(k)
                }
            }

            val removeNameArray = json.optJSONArray("removeNameCorrections") ?: JSONArray()
            val removeNameCorrections = (0 until removeNameArray.length()).map { removeNameArray.getString(it) }

            val phrasesArray = json.optJSONArray("triggerPhrases") ?: JSONArray()
            val triggerPhrases = (0 until phrasesArray.length()).map { TriggerPhrase.fromJson(phrasesArray.getJSONObject(it)) }

            return QueuedMutation(
                id = id,
                type = type,
                addWords = addWords,
                removeWords = removeWords,
                setNameCorrections = setNameCorrections,
                removeNameCorrections = removeNameCorrections,
                triggerPhrases = triggerPhrases,
                attempts = attempts
            )
        }
    }
}

data class QrPayload(
    val baseUrl: String,
    val apiKey: String?,
    val model: String?,
    val name: String?,
    val hostDisplay: String,
    val certSha256: String? = null,
    val version: Int = 1,
    val altBaseUrls: List<String> = emptyList()
)

enum class InjectionMode {
    ACCESSIBILITY,
    CLIPBOARD
}

// Reason for edit: Use "Your PC" consistently across TranscriptionTarget and OnDeviceTextFixer per R-F78 review item 3
enum class TranscriptionTarget(val id: String, val displayName: String) {
    ON_DEVICE("phone", "On this phone"),
    PC("pc", "Your PC"),
    CLOUD("cloud", "Cloud service");

    companion object {
        fun fromId(id: String): TranscriptionTarget {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: PC
        }
    }
}

// Reason for edit: F-78 3-way choice under "On this phone" -> "Fix the text with" per contract 05 §6 item 1
enum class OnDeviceTextFixer(val id: String, val displayName: String) {
    NONE("none", "Nothing"),
    PC("pc", "Your PC"),
    AI_SERVICE("ai_service", "An AI service");

    companion object {
        fun fromId(id: String): OnDeviceTextFixer {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: NONE
        }
    }
}

enum class ProviderPreset(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val tagLine: String,
    val privacySummary: String,
    val pricingSummary: String,
    val speedSummary: String,
    val pricingUrl: String? = null
) {
    SELF_HOSTED(
        displayName = "Self-Hosted",
        defaultBaseUrl = "",
        defaultModel = "large-v3-turbo",
        tagLine = "Default · Most Private",
        privacySummary = "Audio goes only to your own PC. Your PC keeps a transcript log you control. Nothing goes to a cloud service unless you set one up.",
        pricingSummary = "Free ($0.00). Runs entirely on your own computer hardware.",
        speedSummary = "Instant local GPU processing.",
        pricingUrl = null
    ),
    GROQ(
        displayName = "Groq Cloud",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        defaultModel = "whisper-large-v3-turbo",
        tagLine = "Recommended Cloud · Zero Training",
        privacySummary = "Groq says API audio is not used to train models; see Groq's privacy policy.",
        pricingSummary = "~$0.04 / hour of audio (as of Nov 2026). Generous free tier available with your own API key.",
        speedSummary = "Very fast (usually well under a second for short clips).",
        pricingUrl = "https://groq.com/pricing/"
    ),
    TOGETHER(
        displayName = "Together AI",
        defaultBaseUrl = "https://api.together.xyz/v1",
        defaultModel = "whisper-large-v3",
        tagLine = "Zero Training · Dedicated Whisper",
        privacySummary = "Zero model training. Commercial API terms guarantee customer inputs and audio are never used to train models.",
        pricingSummary = "~$0.0015 / minute (~$0.09 / hour as of Nov 2026). Billed directly by Together AI with your own API key.",
        speedSummary = "High-speed processing on dedicated GPU clusters.",
        pricingUrl = "https://www.together.ai/pricing"
    ),
    OPENAI(
        displayName = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "whisper-1",
        tagLine = "Official Whisper",
        privacySummary = "No training on commercial API data. Audio is retained on OpenAI servers for 30 days for abuse monitoring before automatic deletion.",
        pricingSummary = "~$0.006 / minute (~$0.36 / hour as of Nov 2026). Billed directly by OpenAI with your own API key.",
        speedSummary = "Moderate (~800ms - 1.5s).",
        pricingUrl = "https://openai.com/api/pricing/"
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "openai/whisper-large-v3",
        tagLine = "Multi-Provider Router",
        privacySummary = "Proxy aggregator. Your request passes through OpenRouter before forwarding to the underlying model provider, subject to both privacy policies.",
        pricingSummary = "Pass-through upstream rates with flexible credit system.",
        speedSummary = "Slightly slower due to extra proxy routing hop.",
        pricingUrl = "https://openrouter.ai/models/openai/whisper-large-v3"
    ),
    CUSTOM(
        displayName = "Custom Endpoint",
        defaultBaseUrl = "",
        defaultModel = "",
        tagLine = "Your Own Server / Proxy",
        privacySummary = "Controlled entirely by the server or reverse proxy endpoint you specify (e.g. Speaches, Ollama, RunPod, vLLM).",
        pricingSummary = "Determined by your hosting provider or self-hosted server.",
        speedSummary = "Depends on your server hardware and network connection.",
        pricingUrl = null
    );

    companion object {
        fun fromLegacy(name: String?): ProviderPreset {
            return when (name) {
                "HEAD_PC" -> SELF_HOSTED
                "OLLAMA" -> CUSTOM
                "OPENROUTER_OPENAI" -> OPENAI
                else -> values().find { it.name == name } ?: SELF_HOSTED
            }
        }
    }
}

// Reason for edit: Added chat presets for cloud dictation cleanup per Q-2
// Reason for edit: Add serverCertSha256 and QR payload v2 parsing with pinned TLS certificate support per contract 06.
enum class ChatProviderPreset(val displayName: String, val defaultUrl: String, val defaultModel: String) {
    GROQ("Groq (llama-3.3-70b)", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"),
    TOGETHER("Together AI", "https://api.together.xyz/v1/chat/completions", "meta-llama/Llama-3.3-70B-Instruct-Turbo"),
    OPENAI("OpenAI (gpt-4o-mini)", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "meta-llama/llama-3.3-70b-instruct"),
    OLLAMA("Ollama / LocalAI (Tailscale/LAN)", "http://100.x.y.z:11434/v1/chat/completions", "llama3.2"),
    CUSTOM("Custom Endpoint", "", "");

    companion object {
        fun fromLegacy(name: String?): ChatProviderPreset {
            return when (name) {
                "OPENROUTER_OPENAI" -> OPENAI
                else -> values().find { it.name == name } ?: GROQ
            }
        }
    }
}

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val isHardwareEncrypted: Boolean
        get() = KeyStoreCryptoHelper.isHardwareAvailable()

    init {
        migrateFromEncryptedSharedPreferences(context)
        migrateFromLegacyPlaintext(context)
        repairCiphertextInPlaintextPrefs()
    }

    private fun putSecretString(key: String, value: String) {
        val cipher = if (value.isNotBlank()) KeyStoreCryptoHelper.encrypt(value) else ""
        prefs.edit().putString(key, cipher).apply()
    }

    private fun getSecretString(key: String, defaultValue: String = ""): String {
        val raw = prefs.getString(key, null) ?: return defaultValue
        if (raw.isBlank()) return defaultValue
        return KeyStoreCryptoHelper.decrypt(raw)
    }

    private fun putPlainString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    private fun getPlainString(key: String, defaultValue: String = ""): String {
        val raw = prefs.getString(key, null) ?: return defaultValue
        return if (raw.startsWith("enc:v1:")) {
            val decrypted = KeyStoreCryptoHelper.decrypt(raw)
            prefs.edit().putString(key, decrypted).apply()
            decrypted
        } else {
            raw
        }
    }

    /**
     * Repairs any non-secret preferences that were accidentally stored as "enc:v1:..."
     * during the initial migration pass. Idempotent and runs on startup.
     */
    private fun repairCiphertextInPlaintextPrefs() {
        val all = prefs.all
        val editor = prefs.edit()
        var changed = false
        for ((key, value) in all) {
            if (key !in SECRET_KEYS && value is String && value.startsWith("enc:v1:")) {
                val decrypted = KeyStoreCryptoHelper.decrypt(value)
                editor.putString(key, decrypted)
                changed = true
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "Repaired accidentally encrypted non-secret key '$key' -> '$decrypted'")
                }
            }
        }
        if (changed) {
            editor.apply()
        }
    }

    private fun migrateFromEncryptedSharedPreferences(context: Context) {
        try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            val encPrefs = EncryptedSharedPreferences.create(
                context,
                "WhisperRemoteSecurePrefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            val all = encPrefs.all
            if (all.isNotEmpty()) {
                Log.d(TAG, "Migrating ${all.size} items from EncryptedSharedPreferences to direct Android KeyStore")
                for ((key, value) in all) {
                    if (value != null) {
                        if (key in SECRET_KEYS) {
                            if (value is String) putSecretString(key, value)
                        } else {
                            when (value) {
                                is String -> {
                                    val plain = if (value.startsWith("enc:v1:")) KeyStoreCryptoHelper.decrypt(value) else value
                                    putPlainString(key, plain)
                                }
                                is Boolean -> prefs.edit().putBoolean(key, value).apply()
                                is Int -> prefs.edit().putInt(key, value).apply()
                                is Long -> prefs.edit().putLong(key, value).apply()
                                is Float -> prefs.edit().putFloat(key, value).apply()
                                is Set<*> -> @Suppress("UNCHECKED_CAST") prefs.edit().putStringSet(key, value as Set<String>).apply()
                            }
                        }
                    }
                }
                encPrefs.edit().clear().apply()
                Log.d(TAG, "Migration from EncryptedSharedPreferences complete and old file cleared")
            }
        } catch (e: Throwable) {
            // No legacy EncryptedSharedPreferences or already migrated
        }
    }

    private fun migrateFromLegacyPlaintext(context: Context) {
        try {
            val legacy = context.getSharedPreferences("WhisperRemotePrefs", Context.MODE_PRIVATE)
            val all = legacy.all
            if (all.isNotEmpty()) {
                Log.d(TAG, "Migrating ${all.size} items from legacy plaintext to direct Android KeyStore")
                for ((key, value) in all) {
                    if (!prefs.contains(key) && value != null) {
                        if (key in SECRET_KEYS) {
                            if (value is String) putSecretString(key, value)
                        } else {
                            when (value) {
                                is String -> putPlainString(key, value)
                                is Boolean -> prefs.edit().putBoolean(key, value).apply()
                                is Int -> prefs.edit().putInt(key, value).apply()
                                is Long -> prefs.edit().putLong(key, value).apply()
                                is Float -> prefs.edit().putFloat(key, value).apply()
                                is Set<*> -> @Suppress("UNCHECKED_CAST") prefs.edit().putStringSet(key, value as Set<String>).apply()
                            }
                        }
                    }
                }
                legacy.edit().clear().apply()
                Log.d(TAG, "Legacy plaintext preferences migrated and file cleared")
            }
        } catch (e: Throwable) {
            // Ignore
        }
    }

    companion object {
        private const val TAG = "SettingsRepository"
        private const val PREFS_NAME = "WhisperUnchainedPrefs"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_ALT_BASE_URLS = "alt_base_urls"
        private const val KEY_LAST_WORKING_URL = "last_working_url"
        private const val KEY_LEGACY_API_URL = "api_url"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "model_name"
        private const val KEY_PROMPT_HINTS = "prompt_hints"
        private const val KEY_AUTO_TRIM_HINTS = "auto_trim_hints"
        private const val KEY_INJECTION_MODE = "injection_mode"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_AUTO_RESTART_TAILSCALE = "auto_restart_tailscale"
        private const val KEY_PRESET = "provider_preset"
        private const val KEY_PROCESSING_MODE = "processing_mode"

        const val DEFAULT_MODEL = "large-v3-turbo"

        val SECRET_KEYS = setOf(KEY_API_KEY, "cleanup_chat_key")

        /**
         * Validates and parses the QR pairing JSON payload according to contract F-12.
         * Enforces: version 1, scheme http or https, non-empty host, and path ending with /v1.
         * Returns a valid QrPayload if compliant, null otherwise.
         */
        fun parseAndValidateQrPayload(jsonStr: String): QrPayload? {
            val trimmed = jsonStr.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                return try {
                    val uri = java.net.URI(trimmed)
                    val host = uri.host
                    if (host.isNullOrBlank()) return null
                    var cleanUrl = trimmed
                    if (!cleanUrl.endsWith("/v1")) {
                        cleanUrl = if (cleanUrl.endsWith("/")) "${cleanUrl}v1" else "$cleanUrl/v1"
                    }
                    val hostDisplay = if (uri.port != -1) "$host:${uri.port}" else host
                    QrPayload(
                        baseUrl = cleanUrl,
                        apiKey = null,
                        model = null,
                        name = "Your PC",
                        hostDisplay = hostDisplay
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to parse raw URL QR code", e)
                    null
                }
            }

            return try {
                val json = JSONObject(jsonStr)
                val version = json.optInt("v", -1)
                if (version != 1 && version != 2) {
                    Log.w(TAG, "Unsupported QR payload version: $version")
                    return null
                }

                var certSha256: String? = null
                if (version == 2) {
                    val rawPin = json.optString("cert_sha256", "").trim().lowercase()
                    if (rawPin.length != 64 || !rawPin.matches(Regex("^[0-9a-f]{64}$"))) {
                        Log.w(TAG, "Invalid cert_sha256 in v2 payload: $rawPin")
                        return null
                    }
                    certSha256 = rawPin
                }

                var importedBaseUrl = json.optString("base_url", "").trim()
                if (importedBaseUrl.isBlank()) {
                    return null
                }

                val uri = try {
                    java.net.URI(importedBaseUrl)
                } catch (e: Exception) {
                    null
                }
                if (uri == null) {
                    Log.w(TAG, "Malformed URI in QR base_url: $importedBaseUrl")
                    return null
                }
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") {
                    Log.w(TAG, "Invalid QR base_url scheme: $scheme")
                    return null
                }

                val host = uri.host
                if (host.isNullOrBlank()) {
                    Log.w(TAG, "Missing host in QR base_url: $importedBaseUrl")
                    return null
                }

                if (version == 2 && scheme != "https") {
                    Log.w(TAG, "v2 payload must use https scheme: $importedBaseUrl")
                    return null
                }

                // In Play flavor, reject v1 cleartext/unpinned payloads per contract 06 §2 & §3.3
                // Reason for edit: Replace "Whisper Unchained Server" product name with plain wording per F-84 §1
                if (BuildConfig.FLAVOR == "play" && (scheme == "http" || version == 1)) {
                    Log.w(TAG, "Play flavor rejects unpinned v1 or http payload")
                    throw IllegalArgumentException("This pairing code is from an older server. Update Whisper Unchained on your PC, then scan again.")
                }

                // Ensure path ends with /v1 (or append it)
                if (!importedBaseUrl.endsWith("/v1")) {
                    importedBaseUrl = if (importedBaseUrl.endsWith("/")) {
                        "${importedBaseUrl}v1"
                    } else {
                        "$importedBaseUrl/v1"
                    }
                }

                // Optional alt_base_urls (up to 2 alternate addresses) per contract 01 §7 & F-55
                val altList = mutableListOf<String>()
                val altArray = json.optJSONArray("alt_base_urls")
                if (altArray != null) {
                    for (i in 0 until minOf(2, altArray.length())) {
                        val altUrl = altArray.optString(i, "").trim()
                        if (altUrl.isNotBlank()) {
                            try {
                                val altUri = java.net.URI(altUrl)
                                val altScheme = altUri.scheme?.lowercase()
                                val altHost = altUri.host
                                if ((altScheme == "http" || altScheme == "https") && !altHost.isNullOrBlank()) {
                                    if (version == 2 && altScheme != "https") {
                                        // Skip invalid cleartext alt url in v2
                                    } else {
                                        val cleanAlt = if (altUrl.endsWith("/v1")) altUrl else (if (altUrl.endsWith("/")) "${altUrl}v1" else "$altUrl/v1")
                                        altList.add(cleanAlt)
                                    }
                                }
                            } catch (ignored: Exception) {}
                        }
                    }
                }

                val hostDisplay = if (uri.port != -1) "$host:${uri.port}" else host
                val key = if (json.has("api_key") && !json.isNull("api_key")) json.getString("api_key") else null
                val model = if (json.has("model") && !json.isNull("model")) json.getString("model") else null
                val name = if (json.has("name") && !json.isNull("name")) json.getString("name") else null

                QrPayload(
                    baseUrl = importedBaseUrl,
                    apiKey = key,
                    model = model,
                    name = name,
                    hostDisplay = hostDisplay,
                    certSha256 = certSha256,
                    version = version,
                    altBaseUrls = altList
                )
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse QR payload", e)
                null
            }
        }
    }

    /**
     * Retrieves the base URL (ending in /v1 for OpenAI compatibility).
     * If legacy "api_url" exists (e.g. ".../transcribe"), it automatically migrates it.
     * Never returns a fake demo IP; returns "" if unconfigured so hint is displayed.
     */
    var baseUrl: String
        get() {
            val savedBase = getPlainString(KEY_BASE_URL, "")
            if (savedBase.isNotBlank() && !savedBase.contains("100.x.y.z") && !savedBase.contains("your-server-ip")) {
                return savedBase.trimEnd('/')
            }

            val legacy = getPlainString(KEY_LEGACY_API_URL, "")
            if (legacy.isNotBlank() && !legacy.contains("your-server-ip") && !legacy.contains("100.x.y.z")) {
                val cleaned = if (legacy.endsWith("/transcribe")) {
                    legacy.removeSuffix("/transcribe") + "/v1"
                } else if (!legacy.endsWith("/v1")) {
                    legacy.trimEnd('/') + "/v1"
                } else {
                    legacy
                }
                baseUrl = cleaned
                return cleaned.trimEnd('/')
            }

            return if (savedBase.isNotBlank() && !savedBase.contains("100.x.y.z") && !savedBase.contains("your-server-ip")) savedBase.trimEnd('/') else ""
        }
        set(value) {
            val clean = value.trim().trimEnd('/')
            putPlainString(KEY_BASE_URL, clean)
            putPlainString(KEY_LEGACY_API_URL, clean)
        }

    var altBaseUrls: List<String>
        get() {
            val jsonStr = getPlainString(KEY_ALT_BASE_URLS, "")
            if (jsonStr.isBlank()) return emptyList()
            return try {
                val array = JSONArray(jsonStr)
                (0 until array.length()).map { array.getString(it).trimEnd('/') }
            } catch (e: Exception) {
                emptyList()
            }
        }
        set(value) {
            val array = JSONArray(value.map { it.trim().trimEnd('/') })
            putPlainString(KEY_ALT_BASE_URLS, array.toString())
        }

    var lastWorkingBaseUrl: String
        get() {
            val saved = getPlainString(KEY_LAST_WORKING_URL, "")
            if (saved.isNotBlank()) return saved.trimEnd('/')
            return baseUrl
        }
        set(value) {
            putPlainString(KEY_LAST_WORKING_URL, value.trim().trimEnd('/') )
        }

    /**
     * Returns all paired PC base URLs: starting with the last working address, followed by the others.
     */
    fun getAllPcBaseUrls(): List<String> {
        val primary = baseUrl
        val alts = altBaseUrls
        val all = mutableListOf<String>()
        val lastWorking = lastWorkingBaseUrl
        if (lastWorking.isNotBlank()) {
            all.add(lastWorking)
        }
        if (primary.isNotBlank() && !all.contains(primary)) {
            all.add(primary)
        }
        for (alt in alts) {
            if (alt.isNotBlank() && !all.contains(alt)) {
                all.add(alt)
            }
        }
        return all
    }

    var serverCertSha256: String?
        get() = prefs.getString("server_cert_sha256", null)
        set(value) {
            if (value != null) putPlainString("server_cert_sha256", value.trim().lowercase())
            else prefs.edit().remove("server_cert_sha256").apply()
        }

    var apiKey: String
        get() = getSecretString(KEY_API_KEY, "")
        set(value) = putSecretString(KEY_API_KEY, value.trim())

    var modelName: String
        get() = getPlainString(KEY_MODEL, DEFAULT_MODEL).ifBlank { DEFAULT_MODEL }
        set(value) = putPlainString(KEY_MODEL, value.trim())

    var promptHints: String
        get() = getPlainString(KEY_PROMPT_HINTS, "")
        set(value) = putPlainString(KEY_PROMPT_HINTS, value.trim())

    var autoTrimHints: Boolean
        get() = prefs.getBoolean(KEY_AUTO_TRIM_HINTS, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_TRIM_HINTS, value).apply()

    var injectionMode: InjectionMode
        get() {
            val name = getPlainString(KEY_INJECTION_MODE, InjectionMode.ACCESSIBILITY.name)
            return try {
                InjectionMode.valueOf(name)
            } catch (e: Exception) {
                InjectionMode.ACCESSIBILITY
            }
        }
        set(value) = putPlainString(KEY_INJECTION_MODE, value.name)

    var startOnBoot: Boolean
        get() = prefs.getBoolean(KEY_START_ON_BOOT, true)
        set(value) = prefs.edit().putBoolean(KEY_START_ON_BOOT, value).apply()

    var autoRestartTailscale: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RESTART_TAILSCALE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RESTART_TAILSCALE, value).apply()

    // Reason for edit: Track whether connection has been tested/verified for setup checklist per contract F-16
    var isServerVerified: Boolean
        get() = prefs.getBoolean("server_verified", false)
        set(value) = prefs.edit().putBoolean("server_verified", value).apply()

    var isSetupDismissedManually: Boolean
        get() = prefs.getBoolean("setup_dismissed_manually", false)
        set(value) = prefs.edit().putBoolean("setup_dismissed_manually", value).apply()

    // Reason for edit: Added hasCompletedFirstRunChecklist per contracts/04-look-and-feel.md §4
    var hasCompletedFirstRunChecklist: Boolean
        get() = prefs.getBoolean("has_completed_first_run_checklist", false) || isSetupDismissedManually
        set(value) {
            prefs.edit().putBoolean("has_completed_first_run_checklist", value).apply()
            if (value) isSetupDismissedManually = true
        }

    var providerPreset: ProviderPreset
        get() {
            val name = getPlainString(KEY_PRESET, ProviderPreset.SELF_HOSTED.name)
            return ProviderPreset.fromLegacy(name)
        }
        set(value) = putPlainString(KEY_PRESET, value.name)

    var processingMode: String
        get() = getPlainString(KEY_PROCESSING_MODE, "full").ifBlank { "full" }
        set(value) = putPlainString(KEY_PROCESSING_MODE, value)

    // Reason for edit: Added dictation cleanup style and endpoint preferences per contracts/02-cleanup.md
    var cleanupEnabled: Boolean
        get() = prefs.getBoolean("cleanup_enabled", false)
        set(value) = prefs.edit().putBoolean("cleanup_enabled", value).apply()

    // Reason for edit: Track whether user explicitly toggled cleanup switch per contract K-10
    var cleanupUserSet: Boolean
        get() = prefs.getBoolean("cleanup_user_set", false)
        set(value) = prefs.edit().putBoolean("cleanup_user_set", value).apply()

    fun syncSmartCleanupDefault(cleanupAlwaysFromServer: Boolean? = null) {
        if (cleanupUserSet) return
        if (providerPreset == ProviderPreset.SELF_HOSTED) {
            if (cleanupAlwaysFromServer != null) {
                cleanupEnabled = cleanupAlwaysFromServer
            }
        } else {
            val hasChatModel = cleanupChatUrl.isNotBlank() && cleanupChatKey.isNotBlank()
            cleanupEnabled = hasChatModel
        }
    }

    var cleanupPunctuation: String
        get() = getPlainString("cleanup_punctuation", "standard").ifBlank { "standard" }
        set(value) = putPlainString("cleanup_punctuation", value)

    var cleanupRewrite: String
        get() = getPlainString("cleanup_rewrite", "keep").ifBlank { "keep" }
        set(value) = putPlainString("cleanup_rewrite", value)

    // Reason for edit: Added cleanup_tone per contracts/02-cleanup.md v2 (K-5)
    var cleanupTone: String
        get() = getPlainString("cleanup_tone", "neutral").ifBlank { "neutral" }
        set(value) = putPlainString("cleanup_tone", value)

    var cleanupShorten: String
        get() = getPlainString("cleanup_shorten", "off").ifBlank { "off" }
        set(value) = putPlainString("cleanup_shorten", value)

    var cleanupEmoji: String
        get() = getPlainString("cleanup_emoji", "off").ifBlank { "off" }
        set(value) = putPlainString("cleanup_emoji", value)

    var cleanupChatUrl: String
        get() = getPlainString("cleanup_chat_url", "https://api.openai.com/v1/chat/completions")
        set(value) = putPlainString("cleanup_chat_url", value.trim())

    var cleanupChatKey: String
        get() = getSecretString("cleanup_chat_key", "")
        set(value) = putSecretString("cleanup_chat_key", value.trim())

    var cleanupChatModel: String
        get() = getPlainString("cleanup_chat_model", "gpt-4o-mini").ifBlank { "gpt-4o-mini" }
        set(value) = putPlainString("cleanup_chat_model", value.trim())

    var cleanupChatPreset: ChatProviderPreset
        get() {
            val name = getPlainString("cleanup_chat_preset", ChatProviderPreset.GROQ.name)
            return ChatProviderPreset.fromLegacy(name)
        }
        set(value) = putPlainString("cleanup_chat_preset", value.name)

    /**
     * Resolves the full URL for POST /v1/audio/transcriptions
     */
    fun getTranscribeUrl(): String = getTranscribeUrl(lastWorkingBaseUrl)

    fun getTranscribeUrl(base: String): String {
        if (base.isBlank()) return ""
        return if (base.endsWith("/v1")) {
            "$base/audio/transcriptions"
        } else {
            "$base/v1/audio/transcriptions"
        }
    }

    /**
     * Resolves the GET /health URL by stripping /v1 from the base URL.
     */
    fun getHealthUrl(): String = getHealthUrl(lastWorkingBaseUrl)

    fun getHealthUrl(base: String): String {
        if (base.isBlank()) return ""
        val root = if (base.endsWith("/v1")) {
            base.substring(0, base.length - 3)
        } else {
            base
        }
        return "${root.trimEnd('/')}/health"
    }

    /**
     * Resolves the GET /v1/models URL for connection testing.
     */
    fun getModelsUrl(): String = getModelsUrl(lastWorkingBaseUrl)

    fun getModelsUrl(base: String): String {
        if (base.isBlank()) return ""
        return if (base.endsWith("/v1")) {
            "$base/models"
        } else {
            "$base/v1/models"
        }
    }

    /**
     * Resolves the GET / POST /v1/vocabulary URL per contracts/01-transcription-api.md §8.
     * Reason for edit: Added shared vocabulary endpoint resolver and offline sync queue.
     */
    fun getVocabularyUrl(): String = getVocabularyUrl(lastWorkingBaseUrl)

    fun getVocabularyUrl(base: String): String {
        return if (base.endsWith("/v1")) {
            "$base/vocabulary"
        } else {
            "$base/v1/vocabulary"
        }
    }

    // Reason for edit: Added NameCorrections endpoint resolver per contract 01 §8 and F-43
    fun getNameCorrectionsUrl(): String = getNameCorrectionsUrl(lastWorkingBaseUrl)

    fun getNameCorrectionsUrl(base: String): String {
        return if (base.endsWith("/v1")) {
            "$base/name_corrections"
        } else {
            "$base/v1/name_corrections"
        }
    }

    // Reason for edit: Added CustomTriggers endpoint resolver per contract 01 §11 & F-53
    fun getCustomTriggersUrl(): String = getCustomTriggersUrl(lastWorkingBaseUrl)

    fun getCustomTriggersUrl(base: String): String {
        return if (base.endsWith("/v1")) {
            "$base/custom_triggers"
        } else {
            "$base/v1/custom_triggers"
        }
    }

    // Reason for edit: Added TriggerPhrases endpoint resolver per contract 01 §13 & F-60
    fun getTriggerPhrasesUrl(): String = getTriggerPhrasesUrl(lastWorkingBaseUrl)

    fun getTriggerPhrasesUrl(base: String): String {
        val b = (if (base.isNotBlank()) base else baseUrl).trimEnd('/')
        return if (b.endsWith("/v1")) {
            "$b/trigger_phrases"
        } else {
            "$b/v1/trigger_phrases"
        }
    }

    // Reason for edit: Added EditText endpoint resolver for typed instructions per contract 01 §12 & F-54
    fun getEditTextUrl(): String = getEditTextUrl(lastWorkingBaseUrl)

    fun getEditTextUrl(base: String): String {
        if (base.isBlank()) return ""
        val root = if (base.endsWith("/v1")) {
            base.substring(0, base.length - 3).trimEnd('/')
        } else {
            base.trimEnd('/')
        }
        return "$root/dictate/v1/edit_text"
    }

    // Reason for edit: Added EditSelection endpoint resolver for spoken instructions over highlighted text per contract 01 §14 & F-65
    fun getEditSelectionUrl(): String = getEditSelectionUrl(lastWorkingBaseUrl)

    fun getEditSelectionUrl(base: String): String {
        if (base.isBlank()) return ""
        val root = if (base.endsWith("/v1")) {
            base.substring(0, base.length - 3).trimEnd('/')
        } else {
            base.trimEnd('/')
        }
        return "$root/dictate/v1/edit_selection"
    }

    // Reason for edit: Added ProcessText endpoint resolver for on-device speech + PC AI fixing per contract 01 §15 & F-77
    fun getProcessTextUrl(): String = getProcessTextUrl(lastWorkingBaseUrl)

    fun getProcessTextUrl(base: String): String {
        val effective = if (base.isNotBlank()) base else baseUrl
        if (effective.isBlank()) return ""
        val root = if (effective.endsWith("/v1")) {
            effective.substring(0, effective.length - 3).trimEnd('/')
        } else {
            effective.trimEnd('/')
        }
        return "$root/dictate/v1/process_text"
    }

    // Reason for edit: Added pending mutations queue and immediate cache sync per F-43
    var pendingMutationsJson: String
        get() = getPlainString("pending_word_mutations_json", "[]")
        set(value) = putPlainString("pending_word_mutations_json", value)

    fun getPendingMutations(): List<QueuedMutation> {
        val jsonStr = pendingMutationsJson
        if (jsonStr.isBlank() || jsonStr == "[]") return emptyList()
        return try {
            val array = JSONArray(jsonStr)
            (0 until array.length()).map { QueuedMutation.fromJson(array.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addPendingMutation(mutation: QueuedMutation) {
        val list = getPendingMutations().toMutableList()
        list.add(mutation)
        savePendingMutations(list)
    }

    fun removePendingMutation(id: String) {
        val list = getPendingMutations().filterNot { it.id == id }
        savePendingMutations(list)
    }

    fun clearPendingMutations() {
        savePendingMutations(emptyList())
    }

    // Reason for edit: Add incrementMutationAttempts for dropping poison-pill mutations after 3 attempts per F-45
    fun incrementMutationAttempts(id: String): Int {
        val list = getPendingMutations().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return 0
        val current = list[index]
        val updated = current.copy(attempts = current.attempts + 1)
        list[index] = updated
        savePendingMutations(list)
        return updated.attempts
    }

    private fun savePendingMutations(mutations: List<QueuedMutation>) {
        val array = JSONArray()
        for (m in mutations) {
            array.put(m.toJson())
        }
        pendingMutationsJson = array.toString()
    }

    fun isVocabPending(word: String): Boolean {
        val trimmed = word.trim()
        val mutations = getPendingMutations()
        return mutations.any { m ->
            m.type == "vocab" && (
                m.addWords.any { it.equals(trimmed, ignoreCase = true) } ||
                m.removeWords.any { it.equals(trimmed, ignoreCase = true) }
            )
        }
    }

    fun isNameCorrectionPending(heard: String): Boolean {
        val trimmed = heard.trim()
        val mutations = getPendingMutations()
        return mutations.any { m ->
            m.type == "name" && (
                m.setNameCorrections.keys.any { it.equals(trimmed, ignoreCase = true) } ||
                m.removeNameCorrections.any { it.equals(trimmed, ignoreCase = true) }
            )
        }
    }

    fun queueWordMutation(mutation: QueuedMutation) {
        addPendingMutation(mutation)
        when (mutation.type) {
            "vocab" -> {
                val currentVocab = cachedServerVocabulary.toMutableSet()
                currentVocab.removeAll(mutation.removeWords.toSet())
                currentVocab.addAll(mutation.addWords)
                cachedServerVocabulary = currentVocab

                val pendingVocab = pendingVocabularyQueue.toMutableSet()
                pendingVocab.removeAll(mutation.removeWords.toSet())
                pendingVocab.addAll(mutation.addWords)
                pendingVocabularyQueue = pendingVocab
            }
            "name" -> {
                val currentMap = parseCachedServerNameCorrections().toMutableMap()
                for (rem in mutation.removeNameCorrections) {
                    val keyToRemove = currentMap.keys.firstOrNull { it.equals(rem, ignoreCase = true) }
                    if (keyToRemove != null) currentMap.remove(keyToRemove)
                }
                for ((k, v) in mutation.setNameCorrections) {
                    val existingKey = currentMap.keys.firstOrNull { it.equals(k, ignoreCase = true) }
                    if (existingKey != null && existingKey != k) {
                        currentMap.remove(existingKey)
                    }
                    currentMap[k] = v
                }
                updateCachedServerNameCorrections(currentMap)
            }
            "phrases" -> {
                if (mutation.triggerPhrases.isNotEmpty()) {
                    updateCachedTriggerPhrases(mutation.triggerPhrases)
                }
            }
        }
    }

    fun parseCachedServerNameCorrections(): Map<String, String> {
        val json = cachedServerNameCorrectionsJson
        if (json.isBlank()) return emptyMap()
        return try {
            val obj = JSONObject(json)
            val map = mutableMapOf<String, String>()
            for (k in obj.keys()) {
                map[k] = obj.getString(k)
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun updateCachedServerNameCorrections(corrections: Map<String, String>) {
        val obj = JSONObject()
        for ((k, v) in corrections) {
            obj.put(k, v)
        }
        cachedServerNameCorrectionsJson = obj.toString()
    }

    var pendingVocabularyQueue: Set<String>
        get() = prefs.getStringSet("pending_vocab_queue", emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet("pending_vocab_queue", value).apply()

    // Reason for edit: Added local name corrections for cloud presets per contracts/04 §6
    var localNameCorrections: String
        get() = getPlainString("local_name_corrections", "")
        set(value) = putPlainString("local_name_corrections", value.trim())

    // Reason for edit: On-device transcription configuration & offline vocabulary cache per contract 05 §2
    var cachedServerVocabulary: Set<String>
        get() = prefs.getStringSet("cached_server_vocabulary", emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet("cached_server_vocabulary", value).apply()

    var cachedServerNameCorrectionsJson: String
        get() = getPlainString("cached_server_name_corrections_json", "")
        set(value) = putPlainString("cached_server_name_corrections_json", value)

    // Reason for edit: Make "hey Whisper" first in the default catchphrase order (hey Whisper, prompt AI, prompte I, end prompt) and fallback label per F-83 without altering saved lists
    // Reason for edit: Remove hardcoded "hey Whisper" and use "skills" wording in subtitle per F-62
    // Reason for edit: Cache trigger phrases and custom triggers count for instant Home screen subtitles per F-60
    var cachedTriggerPhrasesJson: String
        get() = getPlainString("cached_trigger_phrases_json", "")
        set(value) = putPlainString("cached_trigger_phrases_json", value)

    fun parseCachedTriggerPhrases(): List<TriggerPhrase> {
        val raw = cachedTriggerPhrasesJson
        if (raw.isBlank()) return listOf(
            TriggerPhrase("hey Whisper", "edit"),
            TriggerPhrase("prompt AI", "edit"),
            TriggerPhrase("prompte I", "edit"),
            TriggerPhrase("end prompt", "end")
        )
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { TriggerPhrase.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            listOf(
                TriggerPhrase("hey Whisper", "edit"),
                TriggerPhrase("prompt AI", "edit"),
                TriggerPhrase("prompte I", "edit"),
                TriggerPhrase("end prompt", "end")
            )
        }
    }

    // Reason for edit: build 46. The person's own catchphrases for asking the AI, when this phone works
    // without a PC and the list was changed here. Null: the built-in ones apply.
    fun ownAskAiPhrases(): List<TriggerPhrase>? {
        if (hasPairedPc() || cachedTriggerPhrasesJson.isBlank()) return null
        return parseCachedTriggerPhrases()
    }

    fun updateCachedTriggerPhrases(phrases: List<TriggerPhrase>) {
        val arr = JSONArray()
        phrases.forEach { arr.put(it.toJson()) }
        cachedTriggerPhrasesJson = arr.toString()
    }

    var cachedCustomTriggersCount: Int
        get() = prefs.getInt("cached_custom_triggers_count", 0)
        set(value) = prefs.edit().putInt("cached_custom_triggers_count", value).apply()

    fun getWordsSubtitle(): String {
        val vocabCount = cachedServerVocabulary.size
        val corrCount = parseCachedServerNameCorrections().size
        return if (vocabCount > 0 || corrCount > 0) {
            val vocabLabel = if (vocabCount == 1) "1 word" else "$vocabCount words"
            val corrLabel = if (corrCount == 1) "1 correction" else "$corrCount corrections"
            "$vocabLabel, $corrLabel"
        } else {
            "Vocabulary, corrections and shortcuts"
        }
    }

    fun getTriggersSubtitle(): String {
        if (usesPcAi()) {
            val phrases = parseCachedTriggerPhrases()
            val firstEdit = phrases.firstOrNull { it.isEdit() }?.phrase ?: "hey Whisper"
            val customCount = cachedCustomTriggersCount
            return if (customCount > 0) {
                val skillLabel = if (customCount == 1) "1 skill" else "$customCount skills"
                "$firstEdit · $skillLabel"
            } else {
                firstEdit
            }
        }
        if (usesLocalSkills() && usesCloudAiService()) {
            val localCount = getLocalSkills().size
            return if (localCount > 0) {
                val skillLabel = if (localCount == 1) "1 skill" else "$localCount skills"
                "hey Whisper · $skillLabel"
            } else {
                "hey Whisper"
            }
        }
        return "Set up on your PC"
    }

    var removeFillerSounds: Boolean
        get() = prefs.getBoolean("remove_filler_sounds", false)
        set(value) = prefs.edit().putBoolean("remove_filler_sounds", value).apply()

    var transcriptionTarget: String
        get() = getPlainString("transcription_target", TranscriptionTarget.PC.id)
        set(value) = putPlainString("transcription_target", value)

    var fallbackToOnDevice: Boolean
        get() = prefs.getBoolean("fallback_to_on_device", true)
        set(value) = prefs.edit().putBoolean("fallback_to_on_device", value).apply()

    // Reason for edit: F-77/F-78 compatibility — keep onDeviceUsePcAi in sync with the F-78 3-way onDeviceTextFixer choice per contract 05 §5 & §6
    var onDeviceUsePcAi: Boolean
        get() = onDeviceTextFixer == OnDeviceTextFixer.PC.id
        set(value) {
            prefs.edit().putBoolean("on_device_use_pc_ai", value).apply()
            if (value) {
                putPlainString("on_device_text_fixer", OnDeviceTextFixer.PC.id)
            } else if (getPlainString("on_device_text_fixer", "") == OnDeviceTextFixer.PC.id) {
                putPlainString("on_device_text_fixer", OnDeviceTextFixer.NONE.id)
            }
        }

    // Reason for edit: F-78 3-way choice under "On this phone" ("Nothing" / "Your PC" / "An AI service"), defaulting to Nothing with migration from F-77 onDeviceUsePcAi
    var onDeviceTextFixer: String
        get() {
            val saved = getPlainString("on_device_text_fixer", "")
            if (saved.isNotBlank()) return saved
            return if (prefs.getBoolean("on_device_use_pc_ai", false)) {
                OnDeviceTextFixer.PC.id
            } else {
                OnDeviceTextFixer.NONE.id
            }
        }
        set(value) {
            val normalized = OnDeviceTextFixer.fromId(value).id
            putPlainString("on_device_text_fixer", normalized)
            prefs.edit().putBoolean("on_device_use_pc_ai", normalized == OnDeviceTextFixer.PC.id).apply()
        }

    // Reason for edit: True when a self-hosted PC server is paired (used to show/hide "Your PC" under "Fix the text with" per contract 05 §5 & §6)
    fun hasPairedPc(): Boolean {
        return providerPreset == ProviderPreset.SELF_HOSTED &&
            getAllPcBaseUrls().any { it.startsWith("http") }
    }

    // Reason for edit: True when a chat completions AI service is configured (cloud with key, or local/LAN/Tailscale OpenAI-compatible server without key) per contract 05 §6
    fun hasAiServiceConfigured(): Boolean {
        val url = cleanupChatUrl.trim()
        if (url.isBlank() || !url.startsWith("http") || url.contains("100.x.y.z")) return false
        if (cleanupChatModel.trim().isBlank()) return false
        return cleanupChatKey.isNotBlank() || isLocalOpenAiCompatibleUrl(url)
    }

    // Reason for edit: True when PC AI features (skills, cleanup style, highlight rewrite, typed instruction) are active in either PC mode or On-device + Your PC mode per contract 05 §5 & §6
    fun usesPcAi(): Boolean {
        return when (transcriptionTarget) {
            TranscriptionTarget.PC.id -> providerPreset == ProviderPreset.SELF_HOSTED
            TranscriptionTarget.ON_DEVICE.id -> onDeviceTextFixer == OnDeviceTextFixer.PC.id && hasPairedPc()
            else -> false
        }
    }

    // Reason for edit: Phone-local skills storage for no-PC mode per contract 05 §7 items 1-2 (F-79)
    var localSkillsJson: String
        get() = getPlainString("local_skills_json", "[]")
        set(value) = putPlainString("local_skills_json", value)

    var localSkillsMigrationOffered: Boolean
        get() = prefs.getBoolean("local_skills_migration_offered", false)
        set(value) = prefs.edit().putBoolean("local_skills_migration_offered", value).apply()

    fun getLocalSkills(): List<CustomTrigger> {
        val raw = localSkillsJson
        if (raw.isBlank() || raw == "[]") return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { CustomTrigger.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveLocalSkills(skills: List<CustomTrigger>) {
        val arr = JSONArray()
        skills.forEach { arr.put(it.toJson()) }
        localSkillsJson = arr.toString()
    }

    // Reason for edit: Persist last copy of paired PC's skills list across restarts so "On this phone + An AI service" runs PC skills on-device even if PC is unreachable per contract 05 §7 item 2 (F-80)
    var cachedPcSkillsJson: String
        get() = getPlainString("cached_pc_skills_json", "[]")
        set(value) = putPlainString("cached_pc_skills_json", value)

    fun getCachedPcSkills(): List<CustomTrigger> {
        val raw = cachedPcSkillsJson
        if (raw.isBlank() || raw == "[]") return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { CustomTrigger.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveCachedPcSkills(skills: List<CustomTrigger>) {
        val arr = JSONArray()
        skills.forEach { arr.put(it.toJson()) }
        cachedPcSkillsJson = arr.toString()
        cachedCustomTriggersCount = skills.size
    }

    // Reason for edit: Active skill list for "On this phone + An AI service" — phone's local list when no PC is paired, or last cached copy of the PC's list when a PC is paired per F-79 & F-80
    fun getSkillsForOnDeviceAiService(): List<CustomTrigger> {
        return if (usesLocalSkills()) getLocalSkills() else getCachedPcSkills()
    }

    // Reason for edit: Per contract 05 §7 item 2 — when a PC is paired, the PC's list is authoritative; when no PC is paired, the phone's list is used
    fun usesLocalSkills(): Boolean = !hasPairedPc()

    // Reason for edit: True once when a phone that has local skills is paired with a PC, to offer "Copy your N skills to your PC?" per contract 05 §7 item 2
    fun hasPendingLocalSkillsMigration(): Boolean {
        return hasPairedPc() && !localSkillsMigrationOffered && getLocalSkills().isNotEmpty()
    }

    // Reason for edit: True when "On this phone" is set to fix text with an external/custom AI service (no PC required) per contract 05 §6 (F-78)
    fun usesCloudAiService(): Boolean {
        return transcriptionTarget == TranscriptionTarget.ON_DEVICE.id &&
            onDeviceTextFixer == OnDeviceTextFixer.AI_SERVICE.id &&
            hasAiServiceConfigured()
    }

    // Reason for edit: Detect local/LAN/Tailscale OpenAI-compatible endpoints that do not require an API key (e.g. Ollama, llama.cpp, vLLM) per contract 05 §6 item 3
    fun isLocalOpenAiCompatibleUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("http://localhost") ||
            lower.startsWith("http://127.0.0.1") ||
            lower.startsWith("http://10.") ||
            lower.startsWith("http://192.168.") ||
            lower.startsWith("http://100.") ||
            Regex("^http://172\\.(1[6-9]|2\\d|3[0-1])\\.").containsMatchIn(lower)
    }

    // Reason for edit: Normalize any OpenAI-compatible base URL (e.g. ".../v1") to ".../v1/chat/completions" per contract 05 §6 item 3
    fun normalizeChatCompletionsUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        return if (trimmed.endsWith("/chat/completions", ignoreCase = true)) {
            trimmed
        } else if (trimmed.endsWith("/v1", ignoreCase = true)) {
            "$trimmed/chat/completions"
        } else {
            trimmed
        }
    }

    // Reason for edit: Detect when the user's cloud speech API key matches the chosen AI chat provider (Groq or OpenAI) so we can offer 1-tap key reuse per contract 05 §6 item 6
    fun matchingSpeechKeyProviderName(): String? {
        if (apiKey.isBlank() || apiKey == cleanupChatKey) return null
        val chatLower = cleanupChatUrl.trim().lowercase()
        return when {
            (providerPreset == ProviderPreset.GROQ || baseUrl.lowercase().contains("groq.com")) &&
                chatLower.contains("groq.com") -> "Groq"
            (providerPreset == ProviderPreset.OPENAI || baseUrl.lowercase().contains("openai.com")) &&
                chatLower.contains("openai.com") -> "OpenAI"
            else -> null
        }
    }

    var selectedOnDeviceModelId: String
        get() = getPlainString("selected_on_device_model_id", "parakeet-tdt-110m-en-int8")
        set(value) = putPlainString("selected_on_device_model_id", value)

    var downloadWifiOnly: Boolean
        get() = prefs.getBoolean("download_wifi_only", true)
        set(value) = prefs.edit().putBoolean("download_wifi_only", value).apply()

    fun queueVocabularyAddition(word: String) {
        val clean = word.trim()
        if (clean.isNotEmpty() && clean.length <= 60 && !clean.contains(',') && !clean.contains('\n')) {
            val current = pendingVocabularyQueue.toMutableSet()
            current.add(clean)
            pendingVocabularyQueue = current
        }
    }

    fun clearPendingVocabulary(wordsToRemove: Collection<String>) {
        val current = pendingVocabularyQueue.toMutableSet()
        current.removeAll(wordsToRemove.toSet())
        pendingVocabularyQueue = current
    }

    /**
     * Validates and parses the QR pairing JSON payload according to contract F-12.
     * Delegates to Companion.parseAndValidateQrPayload.
     */
    fun parseAndValidateQrPayload(jsonStr: String): QrPayload? = Companion.parseAndValidateQrPayload(jsonStr)

    /**
     * Applies a validated QrPayload to persistent configuration per contract F-12.
     */
    fun applyQrPayload(payload: QrPayload) {
        baseUrl = payload.baseUrl
        altBaseUrls = payload.altBaseUrls
        lastWorkingBaseUrl = payload.baseUrl
        payload.apiKey?.let { apiKey = it }
        payload.model?.let { modelName = it }
        serverCertSha256 = payload.certSha256
        providerPreset = ProviderPreset.SELF_HOSTED
        // Reason for edit: Reset transcriptionTarget to PC when pairing via QR so mic tap and Type pill agree on self-hosted PC mode per F-73
        transcriptionTarget = TranscriptionTarget.PC.id
        isServerVerified = true
    }

    /**
     * Imports configuration from the QR payload generated by the Desktop server installer.
     * Schema: { "v": 1, "base_url": "http://100.x.y.z:5000/v1", "api_key": "...", "model": "...", "name": "Head PC" }
     * Returns true if parsed and imported successfully.
     */
    fun importQrPayload(jsonStr: String): Boolean {
        val payload = parseAndValidateQrPayload(jsonStr) ?: return false
        applyQrPayload(payload)
        return true
    }

    /**
     * Account-free deletion of all locally stored app data (preferences, encrypted keys,
     * cached vocabulary/skills, downloaded on-device models, and cached audio clips) per F-64 §5.
     */
    fun clearAllLocalData(context: Context) {
        prefs.edit().clear().apply()
        try {
            context.getSharedPreferences("WhisperRemotePrefs", Context.MODE_PRIVATE).edit().clear().apply()
        } catch (_: Exception) {}
        try {
            context.getSharedPreferences("WhisperRemoteSecurePrefs", Context.MODE_PRIVATE).edit().clear().apply()
        } catch (_: Exception) {}
        try {
            java.io.File(context.filesDir, "models").deleteRecursively()
        } catch (_: Exception) {}
        try {
            context.cacheDir?.listFiles()?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {}
        try {
            context.stopService(android.content.Intent(context, com.example.whisperremote.FloatingButtonService::class.java))
        } catch (_: Exception) {}
    }
}
