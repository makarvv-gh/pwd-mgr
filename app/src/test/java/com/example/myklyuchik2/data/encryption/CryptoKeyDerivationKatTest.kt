package com.example.myklyuchik2.data.encryption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Step 2 Phase A: the known-answer test for the key schedule, written against the
 * **current, unmodified** code.
 *
 * `deriveKeyBytes` is private, so Phase A observes it through reflection — the only way
 * to read the value out of the unmodified production code without an edit. Phase B
 * deletes these accessors and calls the public `deriveKey` instead; the golden hex in
 * [CryptoTestVectors] must not change when that happens.
 *
 * 2 x 100_000 PBKDF2 iterations per derivation, so this class is deliberately small.
 */
class CryptoKeyDerivationKatTest {

	@Test
	fun `the fixed ASCII password and the fixed salt derive the golden combined key`() {
		val key = deriveKeyWithCurrentCode(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX.toBytes())

		assertEquals(CryptoTestVectors.COMBINED_KEY_HEX, key.toHex())
	}

	@Test
	fun `the combined key is 32 bytes`() {
		val key = deriveKeyWithCurrentCode(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX.toBytes())

		assertEquals(32, key.size)
	}

	@Test
	fun `the same password and salt always derive the same key`() {
		val first = deriveKeyWithCurrentCode(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX.toBytes())
		val second = deriveKeyWithCurrentCode(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX.toBytes())

		assertEquals(first.toHex(), second.toHex())
	}

	@Test
	fun `a different salt derives a different key`() {
		val withGoldenSalt = deriveKeyWithCurrentCode(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX.toBytes())
		val withOtherSalt = deriveKeyWithCurrentCode(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.OTHER_SALT_HEX.toBytes())

		assertNotEquals(withGoldenSalt.toHex(), withOtherSalt.toHex())
	}

	@Test
	fun `a different password derives a different key`() {
		val withGoldenPassword = deriveKeyWithCurrentCode(CryptoTestVectors.ASCII_PASSWORD, CryptoTestVectors.SALT_HEX.toBytes())
		val withWrongPassword = deriveKeyWithCurrentCode(CryptoTestVectors.WRONG_PASSWORD, CryptoTestVectors.SALT_HEX.toBytes())

		assertNotEquals(withGoldenPassword.toHex(), withWrongPassword.toHex())
	}

	/**
	 * Phase A accessor: reaches the private `deriveKeyBytes` of the current object.
	 * Deleted in Phase B.
	 */
	private fun deriveKeyWithCurrentCode(password: String, salt: ByteArray): ByteArray {
		val candidates = CryptoService::class.java.declaredMethods.filter {
			it.name.startsWith("deriveKeyBytes") && it.parameterTypes.size == 2
		}
		assertEquals("expected exactly one 2-argument deriveKeyBytes method", 1, candidates.size)
		val method = candidates.single().apply { isAccessible = true }
		val result = method.invoke(CryptoService, password, salt) as ByteArray
		assertTrue("derived key must not be empty", result.isNotEmpty())
		return result
	}

	private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

	private fun String.toBytes(): ByteArray {
		assertEquals("hex fixture must have an even length", 0, length % 2)
		return ByteArray(length / 2) { index ->
			substring(index * 2, index * 2 + 2).toInt(16).toByte()
		}
	}
}
