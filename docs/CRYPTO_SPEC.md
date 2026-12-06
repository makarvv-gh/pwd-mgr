# Vault Crypto Specification (actual current format)

Status: describes the **frozen, as-implemented** on-disk format of the Android app on
branch `extended_ver5`, after Step 2 Phase A (goldens, `ea5f51f`) and Phase B (seam split,
`d0146f3`). Nothing here is a proposal. A future Windows implementation must reproduce
these bytes exactly; every quirk listed below is part of the format and must not be
"fixed" without a format-version bump.

## 1. Class map

| Layer | File | Responsibility | Android dependencies |
| --- | --- | --- | --- |
| Pure crypto core | `app/src/main/java/com/example/myklyuchik2/data/encryption/VaultCrypto.kt` | Key schedule (`deriveKey`), token construction (`encryptWithKey`), token verification/decryption (`decryptWithKey`), constant-time `verifyHmac`, layout constants | **none** (JCE only: `javax.crypto.*`, `java.security.*`) |
| Container boundary | `app/src/main/java/com/example/myklyuchik2/data/encryption/CryptoService.kt` | The single Base64 encode/decode pair for both container fields; password-based entry points (`encryptWithSalt`, `decrypt`); key-based entry points (`encryptToContainer`, `decryptFromContainer`); nested `EncryptedContainer` | `android.util.Base64` (the only `android.*` import in the crypto package) |
| Vault file storage | `app/src/main/java/com/example/myklyuchik2/data/storage/SecureStorage.kt` | Gson container JSON, file I/O, fail-closed load, legacy re-save path | Gson, `java.io.File`; its legacy salt decode uses the same Base64 flags |
| Master-password store | `app/src/main/java/com/example/myklyuchik2/data/storage/SecurePasswordStorage.kt` | Stores the master password itself, encrypted with an AndroidKeyStore AES-256-GCM key, in `SharedPreferences` | AndroidKeyStore, `Base64.DEFAULT` — **not** part of the vault container format |
| Callers | `ui/main/MainViewModel.kt`, `ui/entry/EntryViewModel.kt`, `ui/csvimport/CsvImportHost.kt`, `data/repository/PasswordRepository.kt` | Choose when to save/open; always go through `SecureStorage` | — |

Rules that keep the map valid:

- `VaultCrypto` must never import `android.*`; it takes and returns raw `ByteArray`s so the
  whole algorithm stays JVM-unit-testable.
- 'CryptoService' owns the single URL_SAFE or NO_WRAP encode/decode pair and is the only class that may apply Base64 to vault fields.
Documented exception (legacy): SecureStorage.saveEncrypted — live caller MainViewModel.saveAndPersist() — decodes the container's salt itself, using identical flags (URL_SAFE or NO_WRAP), decode-only. It was left in place during Step 2 to preserve the signature freeze. No other class applies Base64 to container fields.
New code must not add Base64 outside CryptoService. The legacy exception should be folded into CryptoService when that re-save path is next refactored — not as part of Step 2.
- `SecureStorage` holds no cryptographic logic; it calls the password-based wrappers.

Call flows:

```
write (password path):
  caller → SecureStorage.saveEncryptedWithSalt(entries, password, file, salt)
         → CryptoService.encryptWithSalt(json, password, salt)
             → VaultCrypto.deriveKey(password, salt)
             → VaultCrypto.encryptWithKey(json, combinedKey)      // raw token
             → encodeForContainer(salt), encodeForContainer(token) // URL_SAFE|NO_WRAP
         → Gson → file

read (password path, locked):
  caller → SecureStorage.loadEncrypted(file, password)
         → Gson parse → CryptoService.decrypt(container, password)
             → decodeFromContainer(salt)   // step 1
             → decodeFromContainer(token)  // step 2
             → VaultCrypto.deriveKey(password, salt)              // step 3
             → VaultCrypto.decryptWithKey(token, combinedKey)     // step 4
         → Gson parse → entries

key path (reserved for a cached session key):
  CryptoService.encryptToContainer(data, combinedKey, salt)
  CryptoService.decryptFromContainer(container, combinedKey)         // no derivation
```

## 2. Container on disk

The vault file is a UTF-8 JSON object, Gson serialization of `SecureStorage.StorageContainer`:

```json
{"salt":"<base64>","encrypted_data":"<base64>"}
```

- Field names are exactly `salt` and `encrypted_data` (snake_case). There is no version,
  iteration-count or algorithm field anywhere on disk.
- `salt` is the 16-byte file salt, Base64-encoded.
- `encrypted_data` is the raw token (section 4), Base64-encoded.

### 2.1 Base64 flags (frozen)

Both fields use `android.util.Base64` with **`Base64.URL_SAFE or Base64.NO_WRAP`**:

- URL-safe alphabet (`-` and `_` instead of `+` and `/`),
- padding `=` kept,
- no line wrapping (`DEFAULT` would insert a newline every 76 characters and change the
  bytes on disk).

Audit of every pre-refactor site (commit `ea5f51f`):

| Direction | Field | Original site | Flags |
| --- | --- | --- | --- |
| encode | salt | `CryptoService.encryptWithSalt` | `URL_SAFE or NO_WRAP` |
| encode | token | `CryptoService.encryptWithSalt` | `URL_SAFE or NO_WRAP` |
| decode | salt | `CryptoService.decrypt` | `URL_SAFE or NO_WRAP` |
| decode | token | `CryptoService.decrypt` | `URL_SAFE or NO_WRAP` |
| decode | salt (legacy re-save) | `SecureStorage.saveEncrypted` | `URL_SAFE or NO_WRAP` |

All five sites were identical, so Phase B consolidated the four crypto-layer sites into one
private `encodeForContainer` / `decodeFromContainer` pair in `CryptoService`. The fifth site
(`SecureStorage.saveEncrypted`, used by the legacy save path in `MainViewModel`) still
decodes the existing salt directly and uses the same flags.

There is exactly **one Base64 application per field per direction**; the format has no
double encoding. New writes are pinned on-device by
`CryptoDeviceVectorsTest.containerWrittenNowEncodesTheGoldenSaltExactlyLikeTheFixture`,
which compares the written `salt` string character-for-character against
`app/src/androidTest/assets/golden_vault.json`. Because both fields share the one encoder,
that pin covers the token field's encoding as well.

`SecurePasswordStorage` uses `Base64.DEFAULT` for its own `SharedPreferences` values. Those
are unrelated to the vault container and must not be conflated with the flags above.

## 3. Key schedule

`VaultCrypto.deriveKey(password: String, salt: ByteArray): ByteArray` returns the 32-byte
combined key.

1. `PBKDF2WithHmacSHA256`, 100 000 iterations, 256-bit output, salt = **file salt**
   (16 bytes): `k1`.
2. `PBKDF2WithHmacSHA256`, 100 000 iterations, 256-bit output, salt = the fixed public ASCII
   string `HMAC_KEY_SALT_0123456789` (24 bytes): `k2`. This salt is unrelated to the file
   salt and never changes.
3. XOR combination, byte by byte:

   ```
   combinedKey[i] = k1[i] XOR k2[i % k2.size]     // i in 0..31
   ```

4. Split for use:
   - AES key = `combinedKey[0..15]` → **AES-128**,
   - HMAC key = `combinedKey[16..31]` → **128-bit** HMAC-SHA256 key.

Changing the file salt changes `k1` and therefore the whole combined key (both halves),
even though `k2` is constant.

## 4. Token layout (raw bytes, before Base64)

```
offset 0           1 byte    version, always 0x80
offset 1..8        8 bytes   Unix timestamp, seconds, big-endian int64
offset 9..24      16 bytes   IV, random per encryption (SecureRandom)
offset 25..n-33    m bytes   AES-128-CBC(PKCS5Padding) ciphertext of UTF-8 plaintext
offset n-32..n-1  32 bytes   HMAC-SHA256 over bytes 0..n-33
```

- Minimum token size is 57 bytes (`1 + 8 + 16 + 16 + 32`); the ciphertext is always a
  whole number of AES blocks (PKCS#5 padding, so even an empty plaintext yields 16 bytes).
- The **salt is not in the token and is not covered by the MAC**. The MAC covers
  `version | timestamp | IV | ciphertext` only.
- The timestamp is `System.currentTimeMillis() / 1000`; `TTL_SECONDS = 0` means it is
  written but **never validated**, so stored vaults never expire.

## 5. Encrypt and decrypt order

Encrypt (encrypt-then-MAC):

1. derive or accept the combined key,
2. generate a random 16-byte IV (`SecureRandom`, inside the encrypt path — not injectable),
3. encrypt the UTF-8 plaintext with AES-128-CBC/PKCS5,
4. build the payload and compute the HMAC-SHA256 tag,
5. concatenate payload + tag, Base64-encode in the container layer.

Decrypt order (frozen, fail-fast):

1. Base64-decode `salt`,
2. Base64-decode `encrypted_data`,
3. `deriveKey`,
4. core: length check → version check → recompute HMAC → constant-time compare →
   AES-CBC decrypt.

Malformed Base64 therefore fails **before** the two 100 000-iteration PBKDF2 runs. No
plaintext is returned, and no partial result is exposed, before the MAC matches.

## 6. HMAC verification

`VaultCrypto.verifyHmac(received, computed)` is a hand-rolled constant-time comparison:

- size mismatch → `false`;
- otherwise XOR-accumulate every byte pair and return `result == 0`.

It is deliberately **not** `MessageDigest.isEqual`; the body was moved verbatim in Phase B
and must stay that way. Do not replace it with an early-exit comparison.

## 7. Quirks that are part of the format

| Quirk | Consequence |
| --- | --- |
| Fernet-shaped token, non-Fernet KDF | `0x80 | timestamp | IV | ciphertext | HMAC` looks like Fernet, but the key comes from two PBKDF2 runs XORed, not Fernet's HKDF split. A standard Fernet library cannot open these files. |
| Fixed public HMAC salt | `k2` depends only on the password. The file salt only affects `k1`. |
| `hmacKey[i % hmacKey.size]` | The modulo is redundant at 32/32 bytes; kept verbatim. |
| No on-disk version / iteration / salt-length fields | Readers must hardcode `0x80`, 100 000 iterations, 16-byte salt, 32-byte tag. |
| Salt outside the MAC | Tampering with the salt produces a wrong key and therefore an HMAC failure, not a distinct error. |
| `password.toCharArray()` charset ambiguity | `PBEKeySpec`'s `char[]` → octets conversion is provider-defined; only ASCII passwords are guaranteed to reproduce identically across providers. |
| `TTL_SECONDS = 0` | The timestamp is written but never checked. |
| UTF-8 plaintext | Vault JSON and test vectors are encoded UTF-8. |
| One Base64 application per field | `URL_SAFE or NO_WRAP`, no double encoding. |

## 8. Storage-layer contract (fail closed)

- File absent → legitimate "no data yet": `loadEncrypted` returns an empty list.
- File exists but cannot be read, parsed, or decrypted → `VaultOpenException`; the caller
  must not write anything afterwards.
- Opening an existing vault never rewrites it.
- Deleting the vault file is reserved for an explicit, user-confirmed local reset.

## 9. Golden fixtures and test policy

- `CryptoTestVectors` (JVM) and `golden_vault.json` (device assets) were captured from the
  **unmodified** pre-refactor code and must never be regenerated to make a test pass.
- JVM: `CryptoKeyDerivationKatTest` (combined-key hex), `VaultCryptoTokenTest` (golden token,
  recorded tag recompute, frozen layout, mutation matrix, same-provider round trip).
- Device: `CryptoDeviceVectorsTest` (device-written token, golden container opens through
  `SecureStorage`, forward-encoding pin, container round trip, wrong-password failure).
- Test-vector passwords are ASCII-only on purpose; that policy does not validate or
  restrict real user passwords.
- Neither the IV nor the clock is injectable; both are verified structurally and through
  the goldens.

## 10. Logging policy

The pre-refactor `CryptoService.decrypt` emitted
`Log.d("CryptoService", "Extracted IV: ...")`. It was removed in Step 2 Phase B: the
`data/encryption` package now has no logging at all, and `VaultCrypto` has no `android.*`
import. Do not reintroduce logs containing key material, plaintext, decrypted vault
content, or per-open IV values anywhere in the crypto path.

## 11. Frozen vs. out of scope for Step 2

Frozen: everything in sections 2–7. Out of scope for Step 2 (no format change was made):
container version field, iteration-count field, Argon2id, HKDF, AES-GCM, XOR-schedule
simplification, salt rotation at setup, `java.util.Base64`, Base64 flag changes, IV/clock
injection, password charset validation, and Windows compatibility work.
