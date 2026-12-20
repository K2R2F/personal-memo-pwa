package com.k2r2f.personalmemo.data.local

import android.content.Context
import android.content.SharedPreferences

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var gasApiUrl: String
        get() = prefs.getString(KEY_API_URL, DEFAULT_GAS_API_URL).orEmpty().ifBlank { DEFAULT_GAS_API_URL }
        set(value) = prefs.edit().putString(KEY_API_URL, value.trim()).apply()

    var activeUserId: String
        get() = prefs.getString(KEY_ACTIVE_USER_ID, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_ACTIVE_USER_ID, value).apply()

    var autoSyncEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SYNC, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SYNC, value).apply()

    var wifiOnlySync: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, false)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    var darkTheme: Boolean?
        get() = if (prefs.contains(KEY_DARK_THEME)) prefs.getBoolean(KEY_DARK_THEME, false) else null
        set(value) {
            if (value == null) prefs.edit().remove(KEY_DARK_THEME).apply()
            else prefs.edit().putBoolean(KEY_DARK_THEME, value).apply()
        }

    var lastSyncAt: String
        get() = prefs.getString(KEY_LAST_SYNC_AT, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_LAST_SYNC_AT, value).apply()

    var lastSyncMessage: String
        get() = prefs.getString(KEY_LAST_SYNC_MSG, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_LAST_SYNC_MSG, value).apply()

    var lastSyncTrigger: String
        get() = prefs.getString(KEY_LAST_SYNC_TRIGGER, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_LAST_SYNC_TRIGGER, value).apply()

    companion object {
        private const val PREFS_NAME = "personal_memo_prefs"
        private const val KEY_API_URL = "gas_api_url"
        private const val KEY_ACTIVE_USER_ID = "active_user_id"
        private const val KEY_AUTO_SYNC = "auto_sync_enabled"
        private const val KEY_WIFI_ONLY = "wifi_only_sync"
        private const val KEY_DARK_THEME = "dark_theme"
        private const val KEY_LAST_SYNC_AT = "last_sync_at"
        private const val KEY_LAST_SYNC_MSG = "last_sync_message"
        private const val KEY_LAST_SYNC_TRIGGER = "last_sync_trigger"

        const val DEFAULT_GAS_API_URL =
            "https://script.google.com/macros/s/AKfycbwQaqgUaebwzvpDjNkKcwwqFNskophfSB0UcVOq742wLaM3yqXtG2lAjg6MU7DKHIypFg/exec"
    }
}
