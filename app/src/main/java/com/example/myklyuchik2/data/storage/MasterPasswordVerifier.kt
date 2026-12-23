package com.example.myklyuchik2.data.storage

import android.content.Context
import com.example.myklyuchik2.data.encryption.CryptoService
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One-way master-password verifier. Stores a KDF salt and an HMAC check value, both hex, in
 * MODE_PRIVATE SharedPreferences (shared_prefs). Nothing here can recover the password.
 *
 * Backup: the manifest sets allowBackup="false" and both backup rule files exclude the whole
 * sharedpref domain, so this artifact is backup-excluded by construction.
 *
 * The salt is owned by this record. First-time setup creates the vault with THIS salt, so the
 * container salt and the record salt are the same bytes for the install's lifetime.
 */
class MasterPasswordVerifier private constructor(context: Context) {

	/** Immutable record. Plain class: no generated equals/hashCode/toString over the arrays. */
	class Record(val salt: ByteArray, val check: ByteArray) {
		override fun toString(): String = "Record(redacted)"
	}

	companion object {
		private const val PREFS_NAME = "master_verifier_prefs"
		private const val KEY_SALT = "verifier_salt"
		private const val KEY_CHECK = "verifier_check"

		@Volatile private var instance: MasterPasswordVerifier? = null

		fun getInstance(context: Context): MasterPasswordVerifier =
			instance ?: synchronized(this) {
				instance ?: MasterPasswordVerifier(context.applicationContext).also { instance = it }
			}
	}

	private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	fun isSet(): Boolean = prefs.contains(KEY_SALT) && prefs.contains(KEY_CHECK)

	/** Null when absent, blank or unparseable — never throws. */
	fun load(): Record? {
		val salt = VerifierMath.hexToBytes(prefs.getString(KEY_SALT, null) ?: return null) ?: return null
		val check = VerifierMath.hexToBytes(prefs.getString(KEY_CHECK, null) ?: return null) ?: return null
		if (salt.isEmpty() || check.isEmpty()) return null
		return Record(salt, check)
	}

	/** Synchronous commit so callers can react to a failed write. */
	fun save(record: Record): Boolean =
		prefs.edit()
			.putString(KEY_SALT, VerifierMath.bytesToHex(record.salt))
			.putString(KEY_CHECK, VerifierMath.bytesToHex(record.check))
			.commit()

	fun clear(): Boolean = prefs.edit().clear().commit()

	/**
	 * Re-derives the check value for [password] under an EXISTING [salt] and persists it.
	 * Used when the master password changes: the salt must NOT change, or the record's key would
	 * diverge from the vault's key. The derived key is never handed over and is zeroized here.
	 */
	fun replaceForPassword(password: String, salt: ByteArray): Boolean {
		val key = CryptoService.deriveKeyForSalt(password, salt)
		val record = Record(salt, VerifierMath.computeCheck(key))
		val saved = save(record)
		key.fill(0)
		return saved
	}
	/**
	 * Creates a record with a FRESH salt and returns it with the LIVE derived key.
	 * Total ownership: the caller must ADOPT the key into the session or ZEROIZE it.
	 * Returns null when the record could not be persisted; the key is zeroized here in that case.
	 */
	fun createAndDerive(password: String): Pair<Record, ByteArray>? {
		val salt = CryptoService.generateSalt()
		val key = CryptoService.deriveKeyForSalt(password, salt)
		val record = Record(salt, VerifierMath.computeCheck(key))
		if (!save(record)) {
			key.fill(0)
			return null
		}
		return record to key
	}

	/**
	 * ONE derivation. On a match the caller owns the returned array (adopt or zeroize); on a
	 * mismatch it is zeroized here and null is returned.
	 */
	fun deriveAndCheck(password: String, record: Record): Pair<Boolean, ByteArray?> {
		val key = CryptoService.deriveKeyForSalt(password, record.salt)
		val computed = VerifierMath.computeCheck(key)
		if (VerifierMath.constantTimeEquals(computed, record.check)) return true to key
		key.fill(0)
		return false to null
	}
}

/** Pure maths and hex codec: no Android types, JVM-testable. */
internal object VerifierMath {

	private val INFO = "mk2-verifier-check-v1".toByteArray(Charsets.US_ASCII)
	private const val HEX = "0123456789abcdef"

	/**
	 * check = HMAC-SHA256(signKey, INFO) where signKey = combinedKey[16..32).
	 * The encryption half [0..16) never leaves the KDF, so the check cannot decrypt anything.
	 */
	fun computeCheck(combinedKey: ByteArray): ByteArray {
		require(combinedKey.size == 32) { "combined key must be 32 bytes" }
		val mac = Mac.getInstance("HmacSHA256")
		mac.init(SecretKeySpec(combinedKey.copyOfRange(16, 32), "HmacSHA256"))
		return mac.doFinal(INFO)
	}

	fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
		if (a.size != b.size) return false
		var diff = 0
		for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
		return diff == 0
	}

	fun bytesToHex(bytes: ByteArray): String {
		val sb = StringBuilder(bytes.size * 2)
		for (b in bytes) {
			val v = b.toInt() and 0xFF
			sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
		}
		return sb.toString()
	}

	fun hexToBytes(hex: String): ByteArray? {
		if (hex.length % 2 != 0) return null
		val out = ByteArray(hex.length / 2)
		for (i in out.indices) {
			val hi = Character.digit(hex[i * 2], 16)
			val lo = Character.digit(hex[i * 2 + 1], 16)
			if (hi < 0 || lo < 0) return null
			out[i] = ((hi shl 4) or lo).toByte()
		}
		return out
	}
}
