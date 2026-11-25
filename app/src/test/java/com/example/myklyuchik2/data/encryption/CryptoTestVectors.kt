package com.example.myklyuchik2.data.encryption

/**
 * Golden values captured from the **unmodified** production crypto code on 2026-11-25,
 * before the Step 2 seam refactor, and frozen as the no-behaviour-change proof.
 *
 * [COMBINED_KEY_HEX] is the 32-byte output of the two-PBKDF2 + XOR schedule for
 * [ASCII_PASSWORD] and [SALT_HEX]; the token vector is a real token produced by
 * `CryptoService.encryptWithSalt` on a device (API 36), because the encrypt path uses
 * `android.util.Base64` and therefore cannot run in a plain JVM unit test.
 *
 * The password is **ASCII only** on purpose: the `char[]` -> octets step happens inside
 * the JCE provider (`PBEKeySpec`), so only ASCII input is guaranteed to reproduce the
 * same bytes on the JVM, on Android and in a future .NET implementation.
 *
 * Do not regenerate these values to make a test pass. If one of them stops matching,
 * the on-disk format or the key schedule changed.
 */
object CryptoTestVectors {

	/** ASCII-only master password for every vector below. */
	const val ASCII_PASSWORD = "Klyuchik KAT 2026"

	/** Fixed 16-byte salt: bytes 0x00..0x0f. */
	const val SALT_HEX = "000102030405060708090a0b0c0d0e0f"

	/**
	 * 32-byte combined key: PBKDF2(password, salt) XOR PBKDF2(password, fixed HMAC salt).
	 * Independently reproduced with Python's hashlib.pbkdf2_hmac, so the vector is
	 * provider-independent and usable by the future .NET implementation.
	 */
	const val COMBINED_KEY_HEX = "060d17030344d98008f594ff5873d818d78a21087c17b7fc95852f8766c6a4d2"

	/** Plaintext of the golden token (the token encrypts a string, not the vault JSON). */
	const val TOKEN_PLAINTEXT = "Klyuchik golden token KAT 2026"

	/** Fixed salt encoded exactly as the container layer writes it (URL_SAFE or NO_WRAP). */
	const val TOKEN_SALT_B64 = "AAECAwQFBgcICQoLDA0ODw=="

	/** `encrypted_data` of the golden token, as the container layer writes it. */
	const val TOKEN_B64 =
		"gAAAAABrB0OG66aOYlp2s6eTNYMH3Ejn3V-bINL2GEefHanadc4rS74RDA1bhzPDhaCEnDH3UHdsKrEi8CGG2jKXqpPY8UM1w3k3qyjTAZlLb_gW5shLoEY="

	/** The same token as raw bytes: 0x80 | timestamp | IV | ciphertext | HMAC-SHA256. */
	const val TOKEN_HEX =
		"80000000006b074386eba68e625a76b3a793358307dc48e7dd5f9b20d2f618479f1da9da75ce2b4bbe110c0d5b8733c385a0849c31f750776c2ab122f02186da3297aa93d8f14335c37937ab28d301994b6ff816e6c84ba046"

	/** Big-endian Unix seconds stored at token bytes [1..8]. */
	const val TOKEN_TIMESTAMP_SECONDS = 1795638150L

	/** A password that must never open the vectors above. */
	const val WRONG_PASSWORD = "Klyuchik KAT 2026 wrong"

	/**
	 * A second, independent salt (the same 16 bytes with the last byte incremented),
	 * used to prove that the salt really feeds the derivation.
	 */
	const val OTHER_SALT_HEX = "000102030405060708090a0b0c0d0e10"
}
