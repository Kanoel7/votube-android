package com.votube.app

import android.content.SharedPreferences
import com.votube.app.bridge.VotStorage
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VotStorageTest {

    private class InMemoryPrefs : SharedPreferences {
        val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                removals.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    @Test
    fun seedsSensibleRussianDefaultsOnFirstLaunch() {
        val storage = VotStorage(InMemoryPrefs())
        assertEquals("ru", storage.getStringValue(VotStorage.KEY_RESPONSE_LANGUAGE, "en"))
        assertEquals(100, storage.getIntValue(VotStorage.KEY_DEFAULT_VOLUME, 0))
        assertEquals(15, storage.getIntValue(VotStorage.KEY_AUTO_VOLUME, 100))
        assertTrue(storage.getBooleanValue(VotStorage.KEY_ENABLED_SMART_DUCKING, false))
        assertTrue(storage.getBooleanValue(VotStorage.KEY_USE_AUDIO_DOWNLOAD, false))
        assertEquals(0, storage.getIntValue(VotStorage.KEY_TRANSLATE_PROXY_ENABLED, -1))
        assertFalse(storage.getBooleanValue(VotStorage.KEY_SB_ENABLED, true))
        assertTrue(storage.getBooleanValue(VotStorage.KEY_SB_CAT_SPONSOR, false))
        assertFalse(storage.getBooleanValue(VotStorage.KEY_HIGHLIGHT_SKIP, true))
        assertFalse(storage.getBooleanValue(VotStorage.KEY_SB_AUTO_SKIP, true))
        assertTrue(storage.backgroundAudioEnabled)
        assertFalse(storage.getBooleanValue(VotStorage.KEY_AUTO_TRANSLATE, true))
        assertFalse(storage.getBooleanValue(VotStorage.KEY_SEND_ERROR_REPORTS, true))
    }

    @Test
    fun supportsTypedRoundTripDeleteAndListWithoutAppInternalKeys() {
        val storage = VotStorage(InMemoryPrefs())
        storage.pipEnabled = false
        assertFalse(storage.pipEnabled)

        val (oldVal, newVal) = storage.setTypedValue("responseLanguage", "uk")
        assertTrue(oldVal!!.contains("ru"))
        assertTrue(newVal.contains("uk"))
        assertEquals("uk", storage.getStringValue("responseLanguage", "ru"))

        val keys = JSONArray(storage.listKeysJson())
        val keyList = (0 until keys.length()).map { keys.getString(it) }
        assertTrue(keyList.contains("responseLanguage"))
        assertFalse(keyList.any { it.startsWith("app:") })

        storage.delete("responseLanguage")
        assertNull(storage.getRaw("responseLanguage"))
    }
}
