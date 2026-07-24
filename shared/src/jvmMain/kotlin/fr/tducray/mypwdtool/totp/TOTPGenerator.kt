package fr.tducray.mypwdtool.totp

import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.pow

/** RFC 6238 TOTP / RFC 4226 HOTP, byte-for-byte port of `Services/TOTPGenerator.swift`. */
object TOTPGenerator {

    fun generate(base32Secret: String, digits: Int = 6, period: Long = 30): String? {
        val secretData = decodeBase32(base32Secret) ?: return null
        val counter = System.currentTimeMillis() / 1000L / period
        return hotp(secretData, counter, digits)
    }

    fun secondsRemaining(period: Long = 30): Int {
        val now = System.currentTimeMillis() / 1000L
        return (period - now % period).toInt()
    }

    fun progress(period: Long = 30): Double {
        val now = System.currentTimeMillis() / 1000L
        return (now % period).toDouble() / period
    }

    fun hotp(secret: ByteArray, counter: Long, digits: Int = 6): String {
        val counterData = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret, "HmacSHA1"))
        val hmac = mac.doFinal(counterData)

        val offset = (hmac[hmac.size - 1].toInt() and 0x0f)
        val truncated = ((hmac[offset].toInt() and 0x7f) shl 24) or
            ((hmac[offset + 1].toInt() and 0xff) shl 16) or
            ((hmac[offset + 2].toInt() and 0xff) shl 8) or
            (hmac[offset + 3].toInt() and 0xff)
        val divisor = 10.0.pow(digits).toInt()
        val code = truncated % divisor
        return code.toString().padStart(digits, '0')
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun decodeBase32(input: String): ByteArray? {
        val clean = input.uppercase().replace(" ", "").replace("-", "").replace("=", "")

        var bits = 0
        var value = 0
        val output = mutableListOf<Byte>()

        for (char in clean) {
            val idx = ALPHABET.indexOf(char)
            if (idx < 0) return null
            value = (value shl 5) or idx
            bits += 5
            if (bits >= 8) {
                bits -= 8
                output.add(((value shr bits) and 0xff).toByte())
            }
        }
        return if (output.isEmpty()) null else output.toByteArray()
    }
}
