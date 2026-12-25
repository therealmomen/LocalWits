package com.localmind.data.settings

import com.localmind.engine.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelSettingsTest {
    @Test
    fun `a model's own settings win, and gaps come from the settings for all models`() {
        val all = ModelSettings(systemPrompt = "Be brief.", temperature = 0.5f, thinkingLevel = ThinkingLevel.HIGH)
        val own = ModelSettings(systemPrompt = "", thinkingLevel = ThinkingLevel.OFF, topK = 20)
        assertEquals(ModelSettings(systemPrompt = "", temperature = 0.5f, thinkingLevel = ThinkingLevel.OFF, topK = 20), own.over(all))
    }

    @Test
    fun `settings survive being stored, and damaged ones count as none`() {
        val settings = ModelSettings(systemPrompt = "Line\n\"two\"", seed = 42, contextSize = 8192, compressContext = true)
        assertEquals(settings, ModelSettings.fromJson(settings.toJson()))
        assertEquals(ModelSettings(), ModelSettings.fromJson("{broken"))
        assertEquals(ModelSettings(), ModelSettings.fromJson(null))
    }
}
