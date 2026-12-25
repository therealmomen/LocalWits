package com.localmind.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `appearance starts with defaults and keeps changes`() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            File(folder.root, "settings.preferences_pb")
        }
        val settings = SettingsRepository(store)
        assertEquals(AppearanceSettings(), settings.appearance.first())

        settings.setThemeMode(ThemeMode.DARK)
        settings.setAmoled(true)
        settings.setDynamicColor(false)

        assertEquals(AppearanceSettings(ThemeMode.DARK, amoled = true, dynamicColor = false), settings.appearance.first())
    }
}
