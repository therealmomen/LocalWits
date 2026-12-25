package com.localmind.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.localmind.data.agent.AgentSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppearanceSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val amoled: Boolean = false,
    val dynamicColor: Boolean = true,
)

@Serializable
data class PromptTemplate(val name: String, val text: String)

@Singleton
class SettingsRepository @Inject constructor(private val store: DataStore<Preferences>) {

    val appearance: Flow<AppearanceSettings> = store.data.map { prefs ->
        val defaults = AppearanceSettings()
        AppearanceSettings(
            themeMode = ThemeMode.entries.find { it.name == prefs[THEME_MODE] } ?: defaults.themeMode,
            amoled = prefs[AMOLED] ?: defaults.amoled,
            dynamicColor = prefs[DYNAMIC_COLOR] ?: defaults.dynamicColor,
        )
    }

    /** The model that was loaded last, to offer it again. */
    val lastModelId: Flow<Long?> = store.data.map { it[LAST_MODEL] }

    suspend fun setLastModelId(id: Long) {
        store.edit { it[LAST_MODEL] = id }
    }

    /** Whether downloads wait for a connection that costs nothing. */
    val downloadOnWifiOnly: Flow<Boolean> = store.data.map { it[WIFI_ONLY] ?: true }

    suspend fun setDownloadOnWifiOnly(enabled: Boolean) {
        store.edit { it[WIFI_ONLY] = enabled }
    }

    /** The folder for new models; null for the storage inside the app. */
    val modelFolder: Flow<String?> = store.data.map { it[MODEL_FOLDER] }

    suspend fun setModelFolder(path: String?) {
        store.edit { if (path == null) it.remove(MODEL_FOLDER) else it[MODEL_FOLDER] = path }
    }

    /** The settings for all models. */
    val modelSettings: Flow<ModelSettings> = store.data.map { ModelSettings.fromJson(it[MODEL_SETTINGS]) }

    suspend fun setModelSettings(settings: ModelSettings) {
        store.edit { it[MODEL_SETTINGS] = settings.toJson() }
    }

    /** Instructions the user has kept to use again. */
    val templates: Flow<List<PromptTemplate>> = store.data.map { prefs ->
        try {
            prefs[TEMPLATES]?.let { Json.decodeFromString<List<PromptTemplate>>(it) }.orEmpty()
        } catch (_: SerializationException) {
            emptyList()
        }
    }

    suspend fun setTemplates(templates: List<PromptTemplate>) {
        store.edit { it[TEMPLATES] = Json.encodeToString(templates) }
    }

    val agent: Flow<AgentSettings> = store.data.map { AgentSettings.fromJson(it[AGENT]) }

    suspend fun changeAgent(change: (AgentSettings) -> AgentSettings) {
        store.edit { it[AGENT] = change(AgentSettings.fromJson(it[AGENT])).toJson() }
    }

    val options: Flow<AppOptions> = store.data.map { AppOptions.fromJson(it[OPTIONS]) }

    suspend fun changeOptions(change: (AppOptions) -> AppOptions) {
        store.edit { it[OPTIONS] = change(AppOptions.fromJson(it[OPTIONS])).toJson() }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        store.edit { it[THEME_MODE] = mode.name }
    }

    suspend fun setAmoled(enabled: Boolean) {
        store.edit { it[AMOLED] = enabled }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        store.edit { it[DYNAMIC_COLOR] = enabled }
    }

    private companion object {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val OPTIONS = stringPreferencesKey("options")
        val AGENT = stringPreferencesKey("agent")
        val AMOLED = booleanPreferencesKey("amoled")
        val MODEL_SETTINGS = stringPreferencesKey("model_settings")
        val WIFI_ONLY = booleanPreferencesKey("download_wifi_only")
        val MODEL_FOLDER = stringPreferencesKey("model_folder")
        val TEMPLATES = stringPreferencesKey("prompt_templates")
        val LAST_MODEL = longPreferencesKey("last_model")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
    }
}
