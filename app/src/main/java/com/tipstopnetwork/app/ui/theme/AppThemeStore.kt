package com.tipstopnetwork.app.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * App design style. Since the 2026-12-10 single-design overhaul there is
 * exactly ONE design (Hiddify-5-style); the former CLASSIC / NEON /
 * SOLARIS / VIVID / AURORA / ORBITAL entries are removed, and any stored
 * or backed-up legacy value resolves to [HIDDIFY].
 */
enum class AppTheme {
    HIDDIFY,
}

/**
 * Light/dark appearance mode. Independent of the [AppTheme] style (which
 * is now a single design): LIGHT selects the design's light palette,
 * DARK its dark palette. SYSTEM is accepted for compatibility but
 * coerces to DARK, as before.
 */
enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM,
}

internal data class SavedAppTheme(
    val id: String,
    val name: String,
    val base: AppTheme,
    val tokens: NeonTokens,
)

class AppThemeStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val theme: StateFlow<AppTheme> = mutable.asStateFlow()
    private val mutableMode = MutableStateFlow(readMode())
    val mode: StateFlow<ThemeMode> = mutableMode.asStateFlow()
    private val mutableSaved = MutableStateFlow(readSaved())
    internal val savedThemes = mutableSaved.asStateFlow()
    private val mutableSelectedId = MutableStateFlow(prefs.getString(SAVED_ID, null)?.let { id ->
        mutableSaved.value.firstOrNull { it.id == id && it.base == mutable.value }?.id
    })
    internal val selectedId = mutableSelectedId.asStateFlow()

    fun set(theme: AppTheme) {
        // Single design: every caller (including legacy backup restores)
        // coerces to HIDDIFY.
        val effective = AppTheme.HIDDIFY
        prefs.edit().putString(KEY, effective.name).remove(SAVED_ID).apply()
        applySelection(effective, null)
    }

    /** Persists the light/dark [ThemeMode] and applies it immediately (no restart). */
    fun setMode(mode: ThemeMode) {
        val effective = if (mode == ThemeMode.SYSTEM) ThemeMode.DARK else mode
        prefs.edit().putString(KEY_MODE, effective.name).apply()
        mutableMode.value = effective
        UacThemeState.mode = effective
    }

    internal fun selectSaved(id: String) {
        val saved = mutableSaved.value.firstOrNull { it.id == id } ?: return
        prefs.edit().putString(KEY, saved.base.name).putString(SAVED_ID, saved.id).apply()
        applySelection(saved.base, saved)
    }

    internal fun saveTheme(name: String, base: AppTheme, tokens: NeonTokens): Boolean {
        // Dormant saved-theme machinery (kept compiling for the retired
        // Neon tuner): the base always coerces to the single design.
        val title = name.trim()
        if (title.isBlank() || title.length > MAX_NAME_LENGTH ||
            mutableSaved.value.any { it.name.equals(title, ignoreCase = true) }
        ) return false
        val saved = SavedAppTheme(UUID.randomUUID().toString(), title, AppTheme.HIDDIFY, tokens)
        saveThemes(mutableSaved.value + saved, saved)
        return true
    }

    internal fun updateSelectedTheme(tokens: NeonTokens) {
        val current = mutableSaved.value.firstOrNull { it.id == mutableSelectedId.value } ?: return
        val updated = current.copy(tokens = tokens)
        saveThemes(mutableSaved.value.map { if (it.id == updated.id) updated else it }, updated)
    }

    private fun saveThemes(themes: List<SavedAppTheme>, selected: SavedAppTheme) {
        val json = JSONArray()
        for (item in themes) {
            json.put(JSONObject().put("id", item.id).put("name", item.name)
                .put("base", item.base.name).put("tokens", ThemeTokenCodec.encode(item.tokens)))
        }
        prefs.edit().putString(SAVED_THEMES, json.toString())
            .putString(KEY, selected.base.name).putString(SAVED_ID, selected.id).apply()
        mutableSaved.value = themes
        applySelection(selected.base, selected)
    }

    private fun applySelection(theme: AppTheme, saved: SavedAppTheme?) {
        // Single design: a dormant saved theme's tokens feed NeonLive only;
        // paletteFor never reads them, so they have no visual effect.
        if (saved != null) NeonLive.tokens = saved.tokens
        mutable.value = theme
        mutableSelectedId.value = saved?.id
        UacThemeState.theme = theme
    }

    private fun readSaved(): List<SavedAppTheme> {
        val json = runCatching { JSONArray(prefs.getString(SAVED_THEMES, "[]")) }.getOrNull()
            ?: return emptyList()
        return (0 until json.length()).mapNotNull { index ->
            val item = json.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            // Any legacy base (NEON / SOLARIS / ...) migrates to the
            // single design; tokens decode against the neutral defaults.
            val tokens = item.optJSONObject("tokens") ?: return@mapNotNull null
            SavedAppTheme(id, name, AppTheme.HIDDIFY, ThemeTokenCodec.decode(tokens, NeonTokens()))
        }
    }

    private fun read(): AppTheme {
        // Single design: any stored value (including every retired style
        // name) resolves to HIDDIFY.
        return AppTheme.HIDDIFY
    }

    private fun readMode(): ThemeMode {
        // Only DARK and LIGHT remain (2026-12-08); a stored SYSTEM falls back to DARK.
        val stored = prefs.getString(KEY_MODE, ThemeMode.DARK.name)
        val parsed = ThemeMode.entries.firstOrNull { it.name == stored } ?: ThemeMode.DARK
        return if (parsed == ThemeMode.SYSTEM) ThemeMode.DARK else parsed
    }

    companion object {
        private const val PREFS = "uac_app_theme"
        private const val KEY = "theme"
        private const val KEY_MODE = "theme_mode"
        private const val SAVED_THEMES = "saved_themes"
        private const val SAVED_ID = "saved_theme_id"
        internal const val MAX_NAME_LENGTH = 48

        @Volatile
        private var instance: AppThemeStore? = null

        fun get(context: Context): AppThemeStore {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: AppThemeStore(context.applicationContext).also {
                    it.applySelection(it.theme.value, it.savedThemes.value.firstOrNull { saved ->
                        saved.id == it.selectedId.value
                    })
                    UacThemeState.mode = it.mode.value
                    instance = it
                }
            }
        }
    }
}

