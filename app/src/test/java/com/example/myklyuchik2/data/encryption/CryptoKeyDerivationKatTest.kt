package com.example.myklyuchik2.data.encryption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The known-answer test for the frozen key schedule.
 *
 * The golden hex in [CryptoTestVectors] was captured from the pre-refactor code (Phase A)
 * and was **not** regenerated when the derivation moved to [VaultCrypto]: only the accessor
 * changed, from reflection on the private `deriveKeyBytes` to the public [VaultCrypto.deriveKey].
 *
 * 2 x 100_000 PBKDF2 iterations per derivation, so this class is deliberately small.
 */
class CryptoKeyDerivationKatTest {

	@Test
	fun `the fixed ASCII password and the fixed salt derive the golden combined key`() {
		val key = deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX)

		assertEquals(CryptoTestVectors.COMBINED_KEY_HEX, key.toHexString())
	}

	@Test
	fun `the combined key is 32 bytes`() {
		val key = deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX)

		assertEquals(32, key.size)
	}

	@Test
	fun `the same password and salt always derive the same key`() {
		val first = deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX)
		val second = deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX)

		assertEquals(first.toHexString(), second.toHexString())
	}

	@Test
	fun `a different salt derives a different key`() {
		val withGoldenSalt = deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX)
		val withOtherSalt = deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.OTHER_SALT_HEX)

		assertNotEquals(withGoldenSalt.toHexString(), withOtherSalt.toHexString())
	}

	@Test
	fun `a different password derives a different key`() {
		val withGoldenPassword = deriveKey(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX)
		val withWrongPassword = deriveKey(CryptoTestVectors.WRONG_PASSWORD, CryptoTestVectors.SALT_HEX)

		assertNotEquals(withGoldenPassword.toHexString(), withWrongPassword.toHexString())
	}

	private fun deriveKey(password: String, saltHex: String): ByteArray =
		VaultCrypto.deriveKey(password, saltHex.toHexBytes())
}
