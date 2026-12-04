package com.example.myklyuchik2.data.encryption

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Token-level tests for the Android-free core: the golden token still opens, a token
 * produced now still has the frozen layout, and every mutation that the MAC is supposed to
 * catch is caught.
 *
 * This is the JVM half of the Step 2 proof. The device half (Base64 container, real vault
 * file) lives in `app/src/androidTest/.../CryptoDeviceVectorsTest.kt`.
 */
class VaultCryptoTokenTest {

	companion object {
		private const val HEADER_SIZE = 1 + 8
		private const val VERSION_OFFSET = 0
		private const val TIMESTAMP_OFFSET = 1

		private val key: ByteArray by lazy {
			VaultCrypto.deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX.toHexBytes())
		}

		private val goldenToken: ByteArray by lazy { CryptoTestVectors.TOKEN_HEX.toHexBytes() }
	}

	@Test
	fun `the golden token still decrypts to its recorded plaintext`() {
		assertEquals(CryptoTestVectors.TOKEN_PLAINTEXT, VaultCrypto.decryptWithKey(goldenToken, key))
	}

	/**
	 * The requested independent tag check: the HMAC recomputed over everything but the
	 * trailing 32 bytes must equal those bytes. A matching keyed tag proves the payload was
	 * produced by this exact key schedule and cipher, which is what pins the format.
	 */
	@Test
	fun `the golden token still carries its recorded tag`() {
		val payload = goldenToken.copyOfRange(0, goldenToken.size - VaultCrypto.HMAC_SIZE_BYTES)
		val recordedTag = goldenToken.copyOfRange(goldenToken.size - VaultCrypto.HMAC_SIZE_BYTES, goldenToken.size)
		val recomputedTag = hmacSha256(payload, key.copyOfRange(16, 32))

		assertEquals(CryptoTestVectors.TOKEN_TIMESTAMP_SECONDS, timestampOf(goldenToken))
		assertArrayEquals(recomputedTag, recordedTag)
	}

	@Test
	fun `a token produced now has the frozen layout`() {
		val notBefore = System.currentTimeMillis() / 1000L
		val token = VaultCrypto.encryptWithKey(CryptoTestVectors.TOKEN_PLAINTEXT, key)
		val notAfter = System.currentTimeMillis() / 1000L

		assertEquals(VaultCrypto.FERNET_VERSION, token[VERSION_OFFSET])

		val ciphertextSize = token.size - HEADER_SIZE - VaultCrypto.IV_SIZE_BYTES - VaultCrypto.HMAC_SIZE_BYTES
		assertTrue("ciphertext must be present", ciphertextSize > 0)
		assertEquals("ciphertext must be whole AES blocks", 0, ciphertextSize % 16)

		val timestamp = timestampOf(token)
		assertTrue(
			"timestamp $timestamp must be within the test window",
			timestamp >= notBefore - 60 && timestamp <= notAfter + 60
		)

		val payload = token.copyOfRange(0, token.size - VaultCrypto.HMAC_SIZE_BYTES)
		val recordedTag = token.copyOfRange(token.size - VaultCrypto.HMAC_SIZE_BYTES, token.size)
		assertArrayEquals("trailing bytes must be HMAC-SHA256 over the payload", hmacSha256(payload, key.copyOfRange(16, 32)), recordedTag)
	}

	/**
	 * Same-provider round trip only: it proves this code path reproduces non-ASCII UTF-8
	 * plaintext through its own encrypt/decrypt pair. It is **not** cross-platform or
	 * cross-provider proof; that is what the device-side KAT is for.
	 */
	@Test
	fun `same provider round trip covers ascii cyrillic and empty plaintexts`() {
		listOf("ASCII plaintext 2026", "Пароль и заметки 2026", "").forEach { plaintext ->
			val token = VaultCrypto.encryptWithKey(plaintext, key)

			assertEquals("round trip failed for <$plaintext>", plaintext, VaultCrypto.decryptWithKey(token, key))
		}
	}

	@Test
	fun `a wrong key fails the hmac`() {
		val wrongKey = VaultCrypto.deriveKey(CryptoTestVectors.WRONG_PASSWORD, CryptoTestVectors.SALT_HEX.toHexBytes())

		assertThrows(SecurityException::class.java) {
			VaultCrypto.decryptWithKey(goldenToken, wrongKey)
		}
	}

	@Test
	fun `a tampered ciphertext fails the hmac`() {
		val tampered = goldenToken.copyOf()
		val firstCiphertextByte = HEADER_SIZE + VaultCrypto.IV_SIZE_BYTES
		tampered[firstCiphertextByte] = (tampered[firstCiphertextByte].toInt() xor 0x01).toByte()

		assertThrows(SecurityException::class.java) {
			VaultCrypto.decryptWithKey(tampered, key)
		}
	}

	@Test
	fun `a tampered timestamp fails the hmac`() {
		val tampered = goldenToken.copyOf()
		tampered[TIMESTAMP_OFFSET + 4] = (tampered[TIMESTAMP_OFFSET + 4].toInt() xor 0x01).toByte()

		assertThrows(SecurityException::class.java) {
			VaultCrypto.decryptWithKey(tampered, key)
		}
	}

	@Test
	fun `a token shorter than one IV and one tag is rejected`() {
		val tooShort = ByteArray(1 + 8 + VaultCrypto.IV_SIZE_BYTES + VaultCrypto.HMAC_SIZE_BYTES - 1)

		assertThrows(IllegalArgumentException::class.java) {
			VaultCrypto.decryptWithKey(tooShort, key)
		}
	}

	@Test
	fun `a token with an unknown version byte is rejected`() {
		val wrongVersion = goldenToken.copyOf()
		wrongVersion[VERSION_OFFSET] = 0x81.toByte()

		assertThrows(IllegalArgumentException::class.java) {
			VaultCrypto.decryptWithKey(wrongVersion, key)
		}
	}

	@Test
	fun `verify hmac accepts identical tags and rejects any difference`() {
		val tag = ByteArray(VaultCrypto.HMAC_SIZE_BYTES) { 0x5A }

		assertTrue(VaultCrypto.verifyHmac(tag, tag.copyOf()))

		val flippedBit = tag.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 0x01).toByte() }
		assertFalse(VaultCrypto.verifyHmac(tag, flippedBit))
	}

	@Test
	fun `verify hmac rejects a truncated tag`() {
		assertFalse(
			VaultCrypto.verifyHmac(
				ByteArray(VaultCrypto.HMAC_SIZE_BYTES - 1),
				ByteArray(VaultCrypto.HMAC_SIZE_BYTES)
			)
		)
	}

	private fun timestampOf(token: ByteArray): Long {
		var timestamp = 0L
		for (i in 0 until 8) {
			timestamp = timestamp or ((token[TIMESTAMP_OFFSET + i].toLong() and 0xFF) shl (56 - i * 8))
		}
		return timestamp
	}

	private fun hmacSha256(payload: ByteArray, signingKey: ByteArray): ByteArray {
		val mac = Mac.getInstance("HmacSHA256")
		mac.init(SecretKeySpec(signingKey, "HmacSHA256"))
		return mac.doFinal(payload)
	}
}
