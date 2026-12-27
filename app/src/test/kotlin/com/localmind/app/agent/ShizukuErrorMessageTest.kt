package com.localmind.app.agent

import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuErrorMessageTest {
    @Test
    fun `each Shizuku state is told apart, and none invites a retry`() {
        val messages = listOf(
            ShizukuState.NOT_INSTALLED,
            ShizukuState.NOT_RUNNING,
            ShizukuState.NO_PERMISSION,
        ).map { shizukuErrorMessage(it) }
        assertTrue(messages.distinct().size == messages.size)
        for (message in messages) assertTrue(message, "Tell the user" in message && "Do not retry" in message)
    }
}
