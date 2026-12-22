package com.example.myklyuchik2.data.encryption

import android.util.Base64

/**
 * Container-facing crypto layer: the only place that knows how salt and token are encoded
 * into the vault file.
 *
 * The algorithm itself lives in [VaultCrypto], which is Android-free and takes raw bytes.
 * This object adds the Base64 boundary and exposes two equivalent entry points:
 *
 * - password-based ([encryptWithSalt], [decrypt]) — derives the key, then delegates;
 * - key-based ([encryptToContainer], [decryptFromContainer]) — for a caller that already
 *   holds the 32-byte key produced by [VaultCrypto.deriveKey] (a cached session key).
 *
 * Both paths go through the same [encodeForContainer] / [decodeFromContainer] pair, so the
 * on-disk encoding cannot drift between them.
 */
object CryptoService {

	data class EncryptedContainer(
		val salt: String,      // Base64 URL-safe, no-wrap
		val encryptedData: String  // Fernet token, Base64 URL-safe
	)

	fun generateSalt(): ByteArray = VaultCrypto.generateSalt()

	// ---- container boundary -------------------------------------------------------

	/**
	 * The single encoder for both container fields. `URL_SAFE or NO_WRAP` is frozen:
	 * `DEFAULT` would wrap lines every 76 characters and change the bytes on disk.
	 */
	private fun encodeForContainer(bytes: ByteArray): String =
		Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP)

	/** The single decoder for both container fields; flags must match the encoder. */
	private fun decodeFromContainer(encoded: String): ByteArray =
		Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP)

	// ---- password-based entry point ------------------------------------------------

	/**
	 * Encrypts [data] with a key derived from [password] and the given [salt], and returns
	 * the two Base64 fields of the vault container.
	 */
	fun encryptWithSalt(data: String, password: String, salt: ByteArray): EncryptedContainer {
		val combinedKey = VaultCrypto.deriveKey(password, salt)
		return encryptToContainer(data, combinedKey, salt)
	}

	/**
	 * Decrypts [container] with a key derived from [password] and the container's salt.
	 *
	 * @throws IllegalArgumentException malformed container or token
	 * @throws SecurityException wrong password or tampered token
	 */
	fun decrypt(container: EncryptedContainer, password: String): String {
		// Decode both fields before the expensive derivation: malformed Base64 fails fast.
		val salt = decodeFromContainer(container.salt)
		val token = decodeFromContainer(container.encryptedData)
		val combinedKey = VaultCrypto.deriveKey(password, salt)
		return VaultCrypto.decryptWithKey(token, combinedKey)
	}

	// ---- key-based entry point -----------------------------------------------------

	/**
	 * Encrypts [data] with an already derived [combinedKey] and wraps the token in the
	 * container encoding. The caller still supplies the [salt] because it is stored in the
	 * file: a key-based caller that keeps the key must keep writing the original salt, or
	 * the password-based path would derive a different key later.
	 */
	fun encryptToContainer(
		data: String,
		combinedKey: ByteArray,
		salt: ByteArray
	): EncryptedContainer {
		val token = VaultCrypto.encryptWithKey(data, combinedKey)
		return EncryptedContainer(
			salt = encodeForContainer(salt),
			encryptedData = encodeForContainer(token)
		)
	}

	/**
	 * Decrypts [container] with an already derived [combinedKey]; the salt field is ignored
	 * because the key is supplied, not derived.
	 */
	fun decryptFromContainer(container: EncryptedContainer, combinedKey: ByteArray): String {
		val token = decodeFromContainer(container.encryptedData)
		return VaultCrypto.decryptWithKey(token, combinedKey)
	}

	// ---- key capture (Step 3b-1) -----------------------------------------------------------

	/**
	 * Derives the 32-byte combined vault key for [password] from the salt stored in [container].
	 *
	 * Added by Step 3b-1 so a caller that holds a container and a password can obtain the key
	 * ONCE and hand it to the session. Base64 stays confined to this object (CRYPTO_SPEC rule):
	 * The session package must never touch encodings, which also keeps it Android-free and JVM-testable.
	 *
	 * This performs no verification of its own: the returned key equals exactly what the
	 * password-based path would derive. Verification happens implicitly when the token's HMAC is
	 * checked — [decryptFromContainer] throws [SecurityException] on a wrong key. A malformed
	 * salt field fails fast with [IllegalArgumentException], before the expensive derivation,
	 * exactly as in [decrypt].
	 */
	fun deriveKeyForContainer(container: EncryptedContainer, password: String): ByteArray {
		val salt = decodeFromContainer(container.salt)
		return VaultCrypto.deriveKey(password, salt)
	}

	/**
	 * Derives the 32-byte combined vault key from [password] and RAW [salt] bytes, using the same
	 * schedule as the container-based helpers. For callers holding the salt outside a container
	 * (the master-password verifier). Adds no encoding: Base64 stays confined to this object.
	 */
	fun deriveKeyForSalt(password: String, salt: ByteArray): ByteArray =
		VaultCrypto.deriveKey(password, salt)

	// ---- salt access (Step 3b-2a) --------------------------------------------------

	/**
	 * Returns the raw salt bytes stored in [container].
	 *
	 * Added so a key-based writer can re-save with the ORIGINAL salt without touching
	 * Base64 itself. Encoding stays confined to this object; the session package must
	 * never see encodings. Flags are the frozen URL_SAFE or NO_WRAP pair.
	 */
	fun saltOf(container: EncryptedContainer): ByteArray =
		decodeFromContainer(container.salt)
}
