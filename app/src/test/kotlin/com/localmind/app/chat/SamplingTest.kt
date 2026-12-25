package com.localmind.app.chat

import com.localmind.data.settings.ModelSettings
import com.localmind.engine.RecommendedSampling
import com.localmind.engine.Sampling
import org.junit.Assert.assertEquals
import org.junit.Test

class SamplingTest {
    @Test
    fun `the user's choice comes before the model's recommendation, and that before the defaults`() {
        val result = sampling(ModelSettings(temperature = 0f, seed = 7), RecommendedSampling(temperature = 1f, topK = 64))
        assertEquals(Sampling().copy(temperature = 0f, topK = 64, seed = 7), result)
    }
}
