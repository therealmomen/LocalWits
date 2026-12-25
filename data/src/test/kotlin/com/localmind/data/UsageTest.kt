package com.localmind.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.localmind.data.model.Usage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsageTest {
    @Test
    fun `adds up what a model does on a day`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LocalMindDatabase::class.java).build()
        val dao = database.usageDao()
        val once = Usage(10, "Groq", "m", requests = 1, promptTokens = 5, replyTokens = 2)
        dao.add(once)
        dao.add(once.copy(cost = 0.5))
        dao.add(once)
        dao.add(once.copy(service = ""))
        dao.add(once.copy(day = 9))
        assertEquals(listOf(once.copy(service = ""), once.copy(requests = 3, promptTokens = 15, replyTokens = 6, cost = 0.5)), dao.observe(10).first().sortedBy { it.service })
        database.close()
    }
}
