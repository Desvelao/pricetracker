package app.example.pricetracker.protocol

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val change = SyncChange("product", "p1", 10L, null, JsonObject(mapOf("id" to JsonPrimitive("p1"), "name" to JsonPrimitive("Milk"))))

    @Test fun syncChangeRoundTrips() {
        assertEquals(change, json.decodeFromString<SyncChange>(json.encodeToString(change)))
    }

    @Test fun pushAndPullResponsesRoundTrip() {
        val push = PushResponse(accepted = 2, ignored = 1, rejected = listOf("x"), cursor = 7)
        assertEquals(push, json.decodeFromString<PushResponse>(json.encodeToString(push)))
        val pull = PullResponse(listOf(PulledChange(8, "dev", change)), cursor = 8, hasMore = false)
        assertEquals(pull, json.decodeFromString<PullResponse>(json.encodeToString(pull)))
    }

    @Test fun pullFromAnOlderServerHasNoLastSeq() {
        assertNull(json.decodeFromString<PullResponse>("""{"changes":[],"cursor":3,"hasMore":false}""").lastSeq)
    }

    @Test fun defaultedFieldsMayBeMissingFromTheJson() {
        val c = json.decodeFromString<SyncChange>("""{"table":"store","id":"s","updatedAt":1,"row":{}}""")
        assertNull(c.deletedAt)
        val r = json.decodeFromString<PushResponse>("""{"accepted":1,"ignored":0,"cursor":3}""")
        assertTrue(r.rejected.isEmpty())
        assertNull(json.decodeFromString<RegisterRequest>("""{"username":"u","password":"p","deviceName":"d","deviceId":"i"}""").inviteCode)
    }

    @Test fun idRegexAcceptsUuidsAndRejectsOddIds() {
        assertTrue(Protocol.ID_REGEX.matches("3f2b8c1e-aaaa-4bbb-8ccc-0123456789ab"))
        assertTrue(!Protocol.ID_REGEX.matches("../x"))
        assertTrue(!Protocol.ID_REGEX.matches("a".repeat(65)))
    }
}
