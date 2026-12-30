package com.votube.app.bridge

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent typed storage for VOT's GM_getValue / GM_setValue API and native settings UI.
 * Values are stored as JSON envelopes `{"v": <value>}` to preserve exact JS types.
 */
class VotStorage(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    init {
        seedDefaultsIfNeeded()
    }

    private fun seedDefaultsIfNeeded() {
        val editor = prefs.edit()
        if (!prefs.getBoolean(KEY_INITIALIZED, false)) {
            putDefaultIfMissing(editor, KEY_RESPONSE_LANGUAGE, "ru")
            putDefaultIfMissing(editor, KEY_DEFAULT_VOLUME, 100)
            putDefaultIfMissing(editor, KEY_AUTO_TRANSLATE, false)
            putDefaultIfMissing(editor, KEY_ENABLED_AUTO_VOLUME, true)
            putDefaultIfMissing(editor, KEY_AUTO_VOLUME, 15)
            putDefaultIfMissing(editor, KEY_ENABLED_SMART_DUCKING, true)
            putDefaultIfMissing(editor, KEY_USE_LIVELY_VOICE, false)
            putDefaultIfMissing(editor, KEY_SHOW_VIDEO_SLIDER, true)
            putDefaultIfMissing(editor, KEY_SEND_ERROR_REPORTS, false)
            putDefaultIfMissing(editor, KEY_BUTTON_POS, "default")
            putDefaultIfMissing(editor, KEY_USE_AUDIO_DOWNLOAD, true)
            putDefaultIfMissing(editor, KEY_TRANSLATE_PROXY_ENABLED, 0)
            editor.putBoolean(KEY_INITIALIZED, true)
        }
        // Upgrade migration for v1.1+: ensure client audio download is enabled so fresh videos translate
        if (!prefs.getBoolean(KEY_MIGRATED_V11, false)) {
            putDefaultIfMissing(editor, KEY_DEFAULT_VOLUME, 100)
            putDefaultIfMissing(editor, KEY_USE_AUDIO_DOWNLOAD, true)
            putDefaultIfMissing(editor, KEY_TRANSLATE_PROXY_ENABLED, 0)
            editor.putBoolean(KEY_MIGRATED_V11, true)
        }
        // Upgrade migration for v1.2+: SponsorBlock & optional Skip button highlight defaults
        if (!prefs.getBoolean(KEY_MIGRATED_V12, false)) {
            putDefaultIfMissing(editor, KEY_SB_ENABLED, false)
            putDefaultIfMissing(editor, KEY_SB_CAT_SPONSOR, true)
            putDefaultIfMissing(editor, KEY_SB_CAT_SELFPROMO, true)
            putDefaultIfMissing(editor, KEY_SB_CAT_INTERACTION, true)
            putDefaultIfMissing(editor, KEY_SB_CAT_INTRO, true)
            putDefaultIfMissing(editor, KEY_SB_CAT_OUTRO, true)
            putDefaultIfMissing(editor, KEY_SB_AUTO_SKIP, false)
            putDefaultIfMissing(editor, KEY_HIGHLIGHT_SKIP, false)
            editor.putBoolean(KEY_MIGRATED_V12, true)
        }
        editor.apply()
    }

    private fun putDefaultIfMissing(editor: SharedPreferences.Editor, key: String, value: Any) {
        val fullKey = GM_PREFIX + key
        if (!prefs.contains(fullKey)) {
            editor.putString(fullKey, wrapValue(value))
        }
    }

    fun getRaw(key: String): String? = prefs.getString(GM_PREFIX + key, null)

    fun setRaw(key: String, rawJson: String): String? {
        val old = getRaw(key)
        prefs.edit().putString(GM_PREFIX + key, rawJson).apply()
        return old
    }

    fun delete(key: String): String? {
        val old = getRaw(key)
        prefs.edit().remove(GM_PREFIX + key).apply()
        return old
    }

    fun listKeysJson(): String {
        val arr = JSONArray()
        prefs.all.keys
            .filter { it.startsWith(GM_PREFIX) }
            .map { it.removePrefix(GM_PREFIX) }
            .sorted()
            .forEach { arr.put(it) }
        return arr.toString()
    }

    fun getStringValue(key: String, defaultValue: String): String {
        val raw = getRaw(key) ?: return defaultValue
        return runCatching {
            val obj = JSONObject(raw)
            if (obj.isNull("v")) defaultValue else obj.optString("v", defaultValue)
        }.getOrDefault(defaultValue)
    }

    fun getBooleanValue(key: String, defaultValue: Boolean): Boolean {
        val raw = getRaw(key) ?: return defaultValue
        return runCatching {
            val obj = JSONObject(raw)
            if (obj.isNull("v")) defaultValue else obj.optBoolean("v", defaultValue)
        }.getOrDefault(defaultValue)
    }

    fun getIntValue(key: String, defaultValue: Int): Int {
        val raw = getRaw(key) ?: return defaultValue
        return runCatching {
            val obj = JSONObject(raw)
            if (obj.isNull("v")) defaultValue else obj.optInt("v", defaultValue)
        }.getOrDefault(defaultValue)
    }

    fun setTypedValue(key: String, value: Any): Pair<String?, String> {
        val newRaw = wrapValue(value)
        val oldRaw = setRaw(key, newRaw)
        return oldRaw to newRaw
    }

    // App-only preferences (not exposed to GM_listValues)
    var backgroundAudioEnabled: Boolean
        get() = prefs.getBoolean(APP_KEY_BG_AUDIO_ENABLED, true)
        set(value) = prefs.edit().putBoolean(APP_KEY_BG_AUDIO_ENABLED, value).apply()

    var pipEnabled: Boolean
        get() = prefs.getBoolean(APP_KEY_PIP_ENABLED, true)
        set(value) = prefs.edit().putBoolean(APP_KEY_PIP_ENABLED, value).apply()

    /** Mini player position and size as fractions of the free space and width: x, y, width. */
    var miniPlayerPlacement: FloatArray?
        get() = prefs.getString(APP_KEY_MINI_PLAYER, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == 3 && it.all { v -> v.isFinite() && v in 0f..1f } }?.toFloatArray()
        set(value) = prefs.edit().putString(APP_KEY_MINI_PLAYER, value?.joinToString(",")).apply()

    var keepScreenAwakeInVideo: Boolean
        get() = prefs.getBoolean(APP_KEY_KEEP_AWAKE, true)
        set(value) = prefs.edit().putBoolean(APP_KEY_KEEP_AWAKE, value).apply()

    companion object {
        private const val PREFS_NAME = "votube_gm_storage"
        private const val GM_PREFIX = "gm:"
        private const val KEY_INITIALIZED = "app:initialized_v1"
        private const val KEY_MIGRATED_V11 = "app:migrated_v11"
        private const val KEY_MIGRATED_V12 = "app:migrated_v12"
        private const val APP_KEY_BG_AUDIO_ENABLED = "app:bg_audio_enabled"
        private const val APP_KEY_PIP_ENABLED = "app:pip_enabled"
        private const val APP_KEY_MINI_PLAYER = "app:mini_player"
        private const val APP_KEY_KEEP_AWAKE = "app:keep_awake"

        const val KEY_RESPONSE_LANGUAGE = "responseLanguage"
        const val KEY_DEFAULT_VOLUME = "defaultVolume"
        const val KEY_AUTO_TRANSLATE = "autoTranslate"
        const val KEY_ENABLED_AUTO_VOLUME = "enabledAutoVolume"
        const val KEY_AUTO_VOLUME = "autoVolume"
        const val KEY_ENABLED_SMART_DUCKING = "enabledSmartDucking"
        const val KEY_USE_LIVELY_VOICE = "useLivelyVoice"
        const val KEY_SHOW_VIDEO_SLIDER = "showVideoSlider"
        const val KEY_SEND_ERROR_REPORTS = "sendErrorReports"
        const val KEY_BUTTON_POS = "buttonPos"
        const val KEY_USE_AUDIO_DOWNLOAD = "useAudioDownload"
        const val KEY_TRANSLATE_PROXY_ENABLED = "translateProxyEnabled"
        const val KEY_SB_ENABLED = "votube_sb_enabled"
        const val KEY_SB_CAT_SPONSOR = "votube_sb_cat_sponsor"
        const val KEY_SB_CAT_SELFPROMO = "votube_sb_cat_selfpromo"
        const val KEY_SB_CAT_INTERACTION = "votube_sb_cat_interaction"
        const val KEY_SB_CAT_INTRO = "votube_sb_cat_intro"
        const val KEY_SB_CAT_OUTRO = "votube_sb_cat_outro"
        const val KEY_SB_AUTO_SKIP = "votube_sb_auto_skip"
        const val KEY_HIGHLIGHT_SKIP = "votube_highlight_skip"

        fun wrapValue(value: Any?): String {
            val obj = JSONObject()
            obj.put("v", value ?: JSONObject.NULL)
            return obj.toString()
        }
    }
}
