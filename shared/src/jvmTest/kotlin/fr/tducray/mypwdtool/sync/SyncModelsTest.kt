package fr.tducray.mypwdtool.sync

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Regression test for a real bug caught by a live cross-device test (2026-07-24): Swift's
 * `var schema: Int = 1` has a default at the property level, but its auto-synthesized
 * `Decodable` still requires the `"schema"` key present in JSON regardless of that default.
 * `kotlinx.serialization`'s own default (`encodeDefaults = false`) silently omitted `schema`
 * from every outbound message since it always equaled its default value — every message Kotlin
 * sent was rejected by Swift with `keyNotFound: schema`, acked (to clear it from the relay) but
 * never actually applied, so a joined device never showed up as a peer. Fixed with
 * `@EncodeDefault(EncodeDefault.Mode.ALWAYS)` on `schema`; this test would have caught it.
 */
class SyncModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun schemaFieldIsAlwaysPresentInEncodedJson() {
        val payload = SyncPayload(
            eventId = "e1",
            senderDeviceId = "d1",
            senderCounter = 1,
            op = SyncOp.HEARTBEAT.rawValue,
        )
        val encoded = json.encodeToString(SyncPayload.serializer(), payload)
        assertTrue(encoded.contains("\"schema\":1"), "encoded payload must include \"schema\":1, got: $encoded")
    }
}
