package com.example.myklyuchik2.data.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.fail

/**
 * Pure-JVM coverage for [VerifierMath]: the hex codec, the HMAC check value and the
 * constant-time comparison. No Android types are involved, so this runs on the host.
 */
class VerifierMathTest {

	private fun key32(): ByteArray = ByteArray(32) { (it * 7 + 3).toByte() }

	@Test
	fun hexRoundTrip() {
		val bytes = ByteArray(32) { (it * 11 + 5).toByte() }

		val hex = VerifierMath.bytesToHex(bytes)
		val back = VerifierMath.hexToBytes(hex)

		assertEquals(bytes.size * 2, hex.length)
		assertNotNull(back)
		assertArrayEquals(bytes, back!!)
	}

	@Test
	fun hexRejectsOddLengthAndNonHex() {
		assertNull(VerifierMath.hexToBytes("abc"))
		assertNull(VerifierMath.hexToBytes("0g"))
	}

	@Test
	fun computeCheckIsDeterministic() {
		val first = VerifierMath.computeCheck(key32())
		val second = VerifierMath.computeCheck(key32())

		assertTrue(first.isNotEmpty())
		assertArrayEquals(first, second)
	}

	@Test
	fun computeCheckUsesSignHalfOnly() {
		val base = key32()
		val reference = VerifierMath.computeCheck(base)

		val flippedEncryptHalf = base.copyOf().also { it[4] = (it[4] + 1).toByte() }
		assertArrayEquals(reference, VerifierMath.computeCheck(flippedEncryptHalf))

		val flippedSignHalf = base.copyOf().also { it[20] = (it[20] + 1).toByte() }
		assertFalse(VerifierMath.constantTimeEquals(reference, VerifierMath.computeCheck(flippedSignHalf)))
	}

	@Test
	fun constantTimeEqualsRejectsDifferentLengths() {
		assertFalse(VerifierMath.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2)))
		assertTrue(VerifierMath.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2)))
	}

	@Test
	fun computeCheckRejectsWrongKeyLength() {
		try {
			VerifierMath.computeCheck(ByteArray(16))
			fail("computeCheck must reject a key that is not 32 bytes")
		} catch (expected: IllegalArgumentException) {
			// require() fired as documented.
		}
	}
}
