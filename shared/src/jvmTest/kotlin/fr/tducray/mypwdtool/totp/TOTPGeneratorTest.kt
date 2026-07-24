package fr.tducray.mypwdtool.totp

import kotlin.test.Test
import kotlin.test.assertEquals

/** RFC 6238 Appendix B test vector (SHA1, T=59s → counter=1), secret = ASCII "12345678901234567890". */
class TOTPGeneratorTest {
    @Test
    fun hotpMatchesRfc6238Vector() {
        val secret = "12345678901234567890".toByteArray()
        assertEquals("287082", TOTPGenerator.hotp(secret, counter = 1, digits = 6))
    }

    @Test
    fun base32RoundTripsAndGeneratesSixDigits() {
        val base32Secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        val code = TOTPGenerator.generate(base32Secret)
        assertEquals(6, code?.length)
    }

    @Test
    fun invalidBase32ReturnsNull() {
        assertEquals(null, TOTPGenerator.decodeBase32("not-valid-base32!!!"))
    }
}
