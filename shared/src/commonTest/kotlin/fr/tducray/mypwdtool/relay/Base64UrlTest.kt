package fr.tducray.mypwdtool.relay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Base64UrlTest {

    @Test
    fun roundTrips() {
        val bytes = "hello world, this needs padding!".encodeToByteArray()
        val encoded = Base64Url.encode(bytes)
        assertEquals(bytes.toList(), Base64Url.decode(encoded)?.toList())
    }

    @Test
    fun encodedFormHasNoPaddingOrUnsafeCharacters() {
        val encoded = Base64Url.encode(ByteArray(32) { it.toByte() })
        assert(!encoded.contains('=')) { "should have no padding" }
        assert(!encoded.contains('+') && !encoded.contains('/')) { "should use url-safe alphabet" }
    }

    @Test
    fun decodeRejectsInvalidInput() {
        assertNull(Base64Url.decode("not valid base64url!!!"))
    }

    /** Cross-checked against the real Swift `base64urlEncode`/`base64urlDecode` helpers. */
    @Test
    fun crossCompatibilityWithSwift() {
        val bytes = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15)
        // Swift: base64urlEncode(Data([0,1,...,15])) == "AAECAwQFBgcICQoLDA0ODw"
        assertEquals("AAECAwQFBgcICQoLDA0ODw", Base64Url.encode(bytes))
        assertEquals(bytes.toList(), Base64Url.decode("AAECAwQFBgcICQoLDA0ODw")?.toList())
    }
}
