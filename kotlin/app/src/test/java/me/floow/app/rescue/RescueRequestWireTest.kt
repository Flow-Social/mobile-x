package me.floow.app.rescue

import org.junit.Assert.assertEquals
import org.junit.Test

class RescueRequestWireTest {
    @Test
    fun productionHttpBodyMatchesGoHandlerFixture() {
        val body = encodeRescueRequest(
            RescueProfilePayload("42", name = "Old profile", bio = "Old bio", totalLikesReceived = 99L),
            listOf(
                RescuePostPayload("10", "42", description = "Old post", category = "MEMES", createdAt = 1L, likesCount = 99),
                RescuePostPayload("11", "42", description = "Recovered missing", category = "MEMES", createdAt = 2L,
                    imageUrls = listOf("https://example.test/restore")),
            ),
        )
        val fixture = checkNotNull(javaClass.getResourceAsStream("/rescue_android_v2.json"))
            .bufferedReader().use { it.readText().trim() }
        assertEquals(fixture, body)
        assertEquals("""{"contract_version":2}""", encodeRescueRequest(null, emptyList()))
    }
}
