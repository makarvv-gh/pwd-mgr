# AGENT_HANDOFF — MyKlyuchik2 (Android password notebook)
# CURRENT STATE — 2026-12-09 (authoritative; supersedes anything below that conflicts)

## Completed
- Step 0/0b: audits -> docs/PROJECT_FACTS.md
- Step 1: JUnit bootstrap + session types (VaultSession, SecretKeyHolder). NOT yet
  used for key custody.
- Plaintext logging removed.
- Step 1.5: fail-closed vault open. No silent deletion anywhere. Blocking recovery
  screen; Exit preserves the file; Delete-and-start-fresh requires a second
  confirmation. Smoke-tested end to end (8 checks + empty-file variant).
- Step 2 A/B/C: crypto seam. VaultCrypto = pure JCE core (no android.*);
  CryptoService = Base64/container boundary. Goldens frozen at ea5f51f.
- Step 3a: central write guard (below).

## Write guard — the invariant
- `VaultOpenTracker` (@Volatile, in data/storage/VaultOpen.kt) is the SINGLE source
  of truth for open-state. `MainViewModel.setVaultOpenState()` is the only writer.
  `UiState.vaultOpen` is a READ-ONLY projection; nothing else may copy() it.
- Enforcement: `VaultOpenTracker.requireOpenForWrite(outputFile)` is the first line
  of `SecureStorage.saveEncryptedWithSalt`. `saveEncrypted` is covered by
  delegation; BOTH entry points have tests.
- Semantics: Opened -> allow; NotOpened AND file absent -> allow;
  NotOpened AND file exists -> refuse; Blocked(any reason) -> refuse.
- Refusal throws `VaultWriteRefusedException` BEFORE any crypto or file write.
  The file is left byte-identical.

## Crypto — FROZEN
No algorithm, constant, iteration-count, salt-lifecycle or container-format change
without an explicit step. Base64 is `URL_SAFE or NO_WRAP`, one application per
field, confined to CryptoService with one documented decode-only exception in
`SecureStorage.saveEncrypted`. See docs/CRYPTO_SPEC.md.

## Tests — 66 JVM / 10 device
Split policy: `SecureStorage` reaches `android.util.Base64` via CryptoService, so
JVM tests may assert ONLY the refusal path (throws before crypto). Every allow-path
assertion must be instrumented. Goldens must never be regenerated to make a test
pass.

## CI
`.github/workflows/ci.yml` runs on push to ANY branch: JDK 21, runner's preinstalled
Android SDK, `assembleDebug` + `testDebugUnitTest`. Merge only when CI is green on
the correct commit. Device tests are manual (emulator, PIN set).

## Agent workflow
The coding agent is cloud-based and CANNOT build or test (no Android SDK in its
sandbox). CI is the verifier. Tasks must be small enough to finish inside the
tool-call quota. **Commit before publishing** — Publish pushes committed state
only; uncommitted sandbox work is lost. Agent works on its own branch; never push
to extended_ver5; no force-push, no history rewriting.

## Named debts
1. 2026-12-07 — Two parallel state machines (VaultOpenState vs VaultState) plus a
   duplicated file-existence check. Step 3b folds open-state into VaultSession and
   retires the tracker's writable half.
2. 2026-12-07 — changePassword atomicity: a crash between encryptAndStorePassword
   and the vault re-encrypt can leave a new password with old ciphertext. The guard
   removes refusal-induced mismatch only.
3. Full i18n audit — many hardcoded literals remain; out of scope so far.
4. Backup rules: "reinstall = fresh start" is policy but not yet enforced via
   allowBackup / dataExtractionRules.
5. ASCII-only master password: decided, NOT implemented. Must validate at
   set/change only, never at unlock.
6. Format v2 (version + iteration count on disk): deferred.
7. saveEncrypted with no existing container produces an unloadable vault; reachable only if a caller uses it for first-entry creation

## Next task — Step 3b
Fold open-state into VaultSession; make the session the sole custodian of the
32-byte combined key; replace the fake password string-comparison with real
derive-and-verify. No biometrics yet (that is Step 4).

### Step 3b progress — 2026-12-11

Tests now 66 JVM / 19 device.

- 3b-1: loadEntries derives the combined key once, opens via loadEncryptedWithKey,
  and hands the verified key to VaultSessionProvider.session.onUnlocked BEFORE
  marking Opened. blockVault locks the session first; confirmVaultReset locks it.
- Gate cleared: PasswordRepository.changePassword reads entries FROM DISK before
  storing the new password, and now succeeds when no vault file exists yet.
- 3b-2a: CryptoService.saltOf + SecureStorage.saveEncryptedWithKey (guard first,
  salt preserved byte-for-byte, fails closed on blank salt). SecureStorage no
  longer imports android.util.Base64 — the CRYPTO_SPEC exception is retired.
- 3b-2b: MainViewModel.saveAndPersist uses the session key when Unlocked, falls
  back to the unchanged password path when Locked, and never publishes entries
  that failed to persist.

Deferred (not blocking Step 4): folding VaultOpenState into VaultState and
retiring VaultOpenTracker's writable half.

Additional debts:
7. saveEncrypted with no existing container derives from an empty salt and writes
   an unloadable vault. Latent: first-entry creation goes through
   EntryViewModel.saveEntryWithNewDataFile, which generates a fresh salt.
8. SecurePasswordStorage still has IV-hex logging and key-info helpers marked
   "TODO: REMOVE IN PRODUCTION". Not key material, but must go before release.

Next: splash derive-and-verify with a sealed result
(Success / WrongPassword / VaultUnopenable / NoVault), routing VaultUnopenable to
the recovery screen — never a bare "wrong password" that traps the user.

## Standing invariants
No secrets in logs. No new dependencies without approval. Plan first, no code
until approved. Verify against real code, never against a report.

Cold-start brief for a new conversation. Read this first, then the audit. Every claim
below was verified against the working tree on 2026-11-25, not copied from the audit
(the audit has stale line numbers and three stale logging claims).

- Repo: `C:\Users\vvmak\AndroidStudioProjects\MyKlyuchik2`, branch `extended_ver5`
- Last commit: `69b1993` — "Removed leaky log lines. Ready for Step 1 (0 and B)"
- Working tree: Step 1 and Step 1.5 changes are **uncommitted** (see §4)
- Shell: PowerShell (there is no `find`/`grep`; `rm` is not delete — use the file tools)

---

## 0. Where things live

| Document | Path | Contents |
|---|---|---|
| **The audit** | [docs/PROJECT_FACTS.md](file:///C:/Users/vvmak/AndroidStudioProjects/MyKlyuchik2/docs/PROJECT_FACTS.md) | 1,620 lines: **21 numbered sections (§0–§21)**, then "Open questions for the human" (15 items), then "Minimal change surface" (a dependency-ordered list of 15 edit sites) |
| This handoff | `docs/AGENT_HANDOFF.md` | Current state + next task |

Audit section index (for targeted reads): §1 master-password persistence, §2 derived key,
§3 unlocked state, §4 decrypted records in memory, §5 app data states, §6 host activity,
§7 navigation, §8 DI, §9 versions, §10 existing security code, §11 lock/timeout, §12 test
infrastructure, §13 secret hygiene, §14 contradictions/risks, §15 CryptoService internals,
§16 salt lifecycle, §17 all call sites, §18 no-data-yet flow, §19 backup, §20 state
ownership, §21 Windows format.

> §13's three "plaintext log" findings are **fixed** (commit `69b1993`); §15–§17 line
> numbers shifted after Step 1.5. Verify a citation before quoting it.

---

## 1. Current architecture facts

### 1.1 Shape and singletons (no DI)

- Kotlin 2.2.10, AGP 9.1.1, Compose BOM 2026.05.01; `minSdk 28`, `targetSdk 36`,
  `compileSdk 37`; JUnit 4.13.2; `kotlinx-coroutines-core 1.9.0` declared explicitly.
  **No** Robolectric, coroutines-test, Turbine, or mocking library.
- No DI framework. Process-wide holders only:
  - `MainViewModel.getInstance(context, assetManager)` — also a `ViewModel.Factory`
  - `SecurePasswordStorage.getInstance(context)`
  - `PasswordRepository.getInstance(context, mainViewModel)`
  - `object SecureStorage`, `object CryptoService`, `object AppInitializer`
  - `object VaultSessionProvider` (`session by lazy`, synchronized) — **not referenced by app code**
- Single Activity: `MainActivity : FragmentActivity` (required by `androidx.biometric`).
  Compose content + `AppNavHost`. The start destination is decided **once** in
  `MainActivity.onCreate` from `AppInitializer.determineDataState()` and
  `SecureLockChecker.isSecureLockEnabled()` → `LaunchDestination`.
- Navigation (`Screen` sealed class): `splash`, `first_time`, `secure_lock_required`,
  `main`, `settings`, `vault_recovery`, `entry/{entryId}?mode=`, `change-password`, `error`.
- `MainViewModel` owns `UiState` (`allEntries`, `filteredEntries`, `filters`, `entryToEdit`,
  `vaultOpen`) and therefore holds **decrypted entries in process memory**. No `onCleared()`.
- CSV import/export are headless ViewModels at Activity scope. Their launchers bypass
  `ActivityResultRegistry` with fixed request codes because `MainActivity` is a
  `FragmentActivity` and androidx.activity generates codes ≥ 0x10000.

### 1.2 Vault file and crypto (FROZEN for now)

`filesDir/passwords.enc` is JSON: `{"salt": "<b64>", "encrypted_data": "<b64>"}`, both
Base64 `URL_SAFE or NO_WRAP`. There is **no version field and no iteration field** in the
container.

`CryptoService` (`data/encryption/CryptoService.kt`, 190 lines) — Fernet-*shaped* token,
non-Fernet KDF:

1. `mainKey  = PBKDF2WithHmacSHA256(password, fileSalt, 100_000, 32 bytes)`
2. `hmacKey  = PBKDF2WithHmacSHA256(password, "HMAC_KEY_SALT_0123456789", 100_000, 32 bytes)`
   — *fixed* ASCII salt, unrelated to the file salt
3. `combinedKey[i] = mainKey[i] XOR hmacKey[i % 32]` → 32 bytes
4. `encKey = combinedKey[0..15]` (AES-128), `signKey = combinedKey[16..31]` (HMAC key)
5. Token = `version(1 byte, 0x80) | timestamp(8, big-endian, wall-clock seconds) | IV(16, random) | AES/CBC/PKCS5Padding ciphertext | HMAC-SHA256(payload)(32)`
6. Decrypt: length/version checks → HMAC verify (constant-time, custom `verifyHmac`) → AES-CBC decrypt → UTF-8. `TTL_SECONDS = 0`, so the timestamp is written but never validated.
7. Salt is 16 bytes from `SecureRandom`, created **at the first vault write**
   (`EntryViewModel.saveEntryWithNewDataFile`, `CsvImportHost`), never at password setup.

Quirks that the Windows rewrite must reproduce verbatim: the fixed HMAC salt, the XOR
schedule, the 0x80 length-extension byte, the unused timestamp, Base64 URL-safe/no-wrap,
and the fact that `PBKDF2` receives `password.toCharArray()` (non-ASCII encoding is
**unverified** — audit Q13).

`android.util.Base64` is used in `CryptoService`, `SecureStorage`, `SecurePasswordStorage`,
`EntryViewModel`, `CsvImportHost`, `PasswordRepository` — so anything touching Base64 is
**not** JVM-unit-testable in this project.

### 1.3 Master-password storage (not auth-bound)

`SecurePasswordStorage`: the master password is stored **reversibly** in
`shared_prefs/secure_password_prefs.xml` (`encrypted_password`, `password_iv`), encrypted
with AES-256/GCM/NoPadding under AndroidKeyStore alias **`master_password_key`** created
with `setUserAuthenticationRequired(false)`. `decryptPassword()` is the only function that
returns the master password. `getOrCreateKey()` (new) recreates the alias lazily;
`resetStoredPassword()` (new) clears prefs then deletes the alias and does **not**
regenerate.

The splash screen compares a typed password with the decrypted stored one — a UI gate,
not a cryptographic one. Changing that is a later step.

### 1.4 Data-state machine

`DataState { SpuriousData, FirstTimeUse, NormalUse, NoDataYet }` in
`data/storage/SecureStorage.kt`; marker file `noBackupFilesDir/1st_install_marker`.
`AppInitializer.determineDataState()` is now **side-effect free** (it used to delete the
vault and/or the marker). A structurally malformed container still reports `NormalUse`; the
load path is what blocks. `isPasswordSet()` (prefs) is still unlinked from `DataState`.

### 1.5 Vault-open state and write gate (added in Step 1.5)

- `VaultOpenState { NotOpened, Opened, Blocked(reason) }`, `VaultBlockReason { OPEN_FAILED, ORPHANED_VAULT }`, `VaultOpenException` — pure Kotlin, in `data/storage/VaultOpen.kt`.
- `VaultWriteGuard.mayWrite(state, vaultFileExists)`: `Opened` → true; `Blocked` → false; `NotOpened` → only when the file is absent.
- `MainViewModel.loadEntries()` publishes `NotOpened` (no file) / `Opened` (success) / `Blocked(OPEN_FAILED)` (any failure, including "stored password unavailable"), and `blockVault()` clears the entry lists and `entryToEdit`.
- Guards: `addEntry`, `deleteEntry`, `saveAndPersist`, `saveAndReload`, `getDecryptedPassword()` (returns `Result.failure(VaultOpenException())` while blocked), `EntryViewModel.saveEntry`, `CsvImportHost.importCsv`/`persistEntries`, `CsvExportHost.exportCsv` (requires `Opened`), `PasswordRepository.changePassword`.
- `SecureStorage.loadEncrypted` returns `emptyList()` **only** when the file does not exist; an existing file either parses or throws `VaultOpenException`.
- Recovery: one shared `VaultRecoveryScreen` (back consumed, non-dismissable) with exactly two actions — **Exit** (file kept, next launch shows the same screen) and **Delete and start fresh** (second confirmation → `LocalVaultReset`). Hosts: in place in `MainScreen` (short-circuits before composing editable UI or effects) and the dedicated `vault_recovery` route for the orphan case.
- `LocalVaultReset.resetAll()` is the **only** deletion path: `passwords.enc` → install marker → stored password (prefs + alias), each step verified, no key regeneration.

### 1.6 Session package (Step 1, unused)

`com.example.myklyuchik2.session`:
`Clock` / `AndroidClock`, `SecretKeyHolder` (owns the array, zeroizes on `close()`, not a
data class), `UnlockMethod { MASTER_PASSWORD, CONVENIENCE }`,
`LockReason { MANUAL, PROCESS_START, BACKGROUND_TIMEOUT, INVALIDATED }`,
`VaultState { Locked, Unlocked(key, method, unlockedAtElapsed) }`,
`VaultSession(clock)` with `state: StateFlow<VaultState>`, `lastLockReason`
(initial `PROCESS_START`, excluded from `VaultState`), `onUnlocked`, `lock(reason)`,
`onBackgrounded()` / `onForegrounded()` (timestamps only, no timeout),
`VaultSessionProvider.session by lazy`.

Nothing in the app references it yet. Do not wire it until a step explicitly says so.

---

## 2. Completed work

### 2.1 Log removal (commit `69b1993`)

Removed the three plaintext log statements the audit flagged: the master password in
`SecurePasswordStorage`, the decrypted password in `SplashScreen`, the decrypted JSON in
`SecureStorage`. Leftovers still present (deferred, see §5): IV hex logging in
`CryptoService.decrypt` and `SecurePasswordStorage`, plus the `//TODO: REMOVE IN PRODUCTION`
key-info helpers.

### 2.2 Step 1 — session/lock-state foundation (Phases 0 + A)

JUnit 4 bootstrap + explicit `kotlinx-coroutines-core 1.9.0` declaration, then the session
package and 18 tests. Additive only: no `Application` subclass, no manifest change, no
biometric/Keystore code added, `SecurePasswordStorage.kt` untouched, `MainViewModel` not
refactored.

### 2.3 Step 1.5 — fail closed + explicit recovery

The whole of §1.5 above: three-way load outcome, blocking recovery UI for both the
open-failure and orphan cases, removal of every silent deletion (including the "regenerate
the salt" fallbacks in CSV import and change-password), and central write guards.

---

## 3. Decisions already made — do not re-litigate

| Decision | Consequence |
|---|---|
| **Android is authoritative.** The Windows companion will be rewritten. | Android-compatible output is the requirement; do not bend the Android format to fit the old Windows code. |
| **Reinstall / restore = fresh start.** There is no "adopt existing vault" escape hatch. | Both recovery reasons offer only Exit or Delete-and-start-fresh. Do not add adoption, re-marking the install marker, or "retry". |
| **No silent deletion, ever.** | `determineDataState` stays side-effect free. `LocalVaultReset.resetAll()` (confirmed dialog only) is the sole deletion path. No "repair", no auto-wipe, no marker creation to make a file look expected. |
| **Fail closed on vault-open failure.** | An existing vault that cannot be opened never yields an empty list and never accepts a write. `emptyList()` only for "no file" or a genuinely empty vault after a successful open. |
| **Keys are never auth-bound.** | `setUserAuthenticationRequired(false)` stays; alias `master_password_key` and its spec stay; lazy regeneration after a confirmed reset; no immediate regeneration. |
| **No biometric wiring yet.** | `BiometricAuthManager` and the inline prompt in `ChangePasswordScreen` stay byte-identical. Reconciling the two implementations is a later task. |
| **`VaultSession` exists but is unused.** | It must not be wired in, and its API must not be changed "to fit" another step, until a step says so. |
| **Crypto and container format are frozen for now.** | No algorithm, layout, salt-lifecycle, iteration-count or Keystore changes. Any change needs a migration plan + the Windows rewrite, not an opportunistic edit. |
| **Deferred issues in §5 stay deferred** unless a step names them. | Do not "fix while you're there". |

---

## 4. Files changed, tests added, manual checks owed

### 4.1 Step 1.5 — 7 new files, 14 modified

New: `data/storage/VaultOpen.kt`, `data/storage/LocalVaultReset.kt`,
`ui/vaultrecovery/VaultRecoveryScreen.kt`, plus 4 test classes (§4.3).

Modified: `data/storage/SecureStorage.kt`, `data/storage/SecurePasswordStorage.kt`,
`ui/main/model/UiState.kt`, `ui/main/MainViewModel.kt`, `ui/main/MainScreen.kt`,
`ui/navigation/AppNavHost.kt`, `MainActivity.kt`, `utils/AppInitializer.kt`,
`ui/entry/EntryViewModel.kt`, `ui/csvimport/CsvImportHost.kt`,
`ui/csvexport/CsvExportHost.kt`, `data/repository/PasswordRepository.kt`,
`ui/settings/SettingsScreen.kt`, `res/values/strings.xml`.

Step 1 files (still untracked/modified from that step): the six `session/*.kt` files, three
`test/session/*.kt` files, `app/build.gradle`, `gradle/libs.versions.toml`.

### 4.2 Test suite — 46 tests, all green

`.\gradlew.bat :app:testDebugUnitTest` and `.\gradlew.bat :app:assembleDebug` both pass.

| Suite | Tests | Covers |
|---|---|---|
| `ExampleUnitTest` | 1 | bootstrap |
| `session.SecretKeyHolderTest` | 5 | ownership, zeroize, `withKey` after close, `toString` |
| `session.VaultSessionTest` | 12 | state transitions, `lastLockReason`, double lock, timestamps |
| `data.storage.VaultOpenReaderTest` | 10 | success/empty, exception mapping, message never leaks the cause |
| `data.storage.VaultWriteGuardTest` | 5 | the write-gate truth table |
| `data.storage.SecureStorageLoadEncryptedTest` | 8 | missing vs blank vs malformed container; file never deleted/rewritten |
| `ui.main.model.UiStateVaultOpenTest` | 5 | `isVaultBlocked` / `vaultBlockReason` / cleared lists |

### 4.3 Manual checks still owed (needs a device; nothing here is automated)

1. Legit empty vault: fresh install → setup → empty Main → first entry creates file + marker.
2. Corrupted ciphertext / wrong password → blocking screen, back does nothing, no Settings/entry reachable, file byte-identical afterwards, relaunch → same screen.
3. Orphan (delete `noBackupFilesDir/1st_install_marker`) → recovery route directly, file preserved.
4. Exit on both hosts → app closes; relaunch → same screen.
5. Delete and start fresh: Cancel deletes nothing; Confirm → app closes, relaunch → first-time setup, and the alias is recreated lazily on the first password save.
6. Logcat during 2–5 contains no password, key material, or decrypted entries.
7. Rotation / process death with the vault blocked → still blocked (the state is recomputed, not remembered).

Not unit-tested because of Android dependencies: `MainViewModel` guards,
`LocalVaultReset`, real wrong-password/corrupted-token decryption, and both Compose hosts.

---

## 5. Known deferred issues (do not fix opportunistically)

| # | Issue | Where | Notes |
|---|---|---|---|
| 1 | **Backup rules** — `allowBackup` is `true` and both rule files contain no rules | `AndroidManifest.xml`, `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml` | `passwords.enc` and `secure_password_prefs` may be backed up and restored onto a fresh install — this is exactly how an orphaned vault appears. Audit §19. |
| 2 | **Salt lifecycle** — salt created at the first vault write, not at password setup; no salt exists in the "password set, no data" state | `EntryViewModel.saveEntryWithNewDataFile:359` + `:331-339`, `CsvImportHost:210`, `SecureStorage.saveEncrypted:71-82` | Step 1.5 removed the two *silent regeneration* fallbacks (CSV import, change-password) — they now refuse. Two unguarded paths remain: `appendEntryToExistingFile` and `saveEncrypted` decode a blank container salt to an empty `ByteArray` and save with it. Audit §16, Q14. |
| 3 | **Container version / iteration count** — the container stores only `salt` + `encrypted_data`; the token has an untested `0x80` version byte and an unused timestamp | `SecureStorage.StorageContainer`, `CryptoService` | Raising iterations or changing the derivation silently breaks every existing vault; a version/iterations field needs a migration. Audit §15.6, Q9. |
| 4 | **Duplicate biometric implementations** — `BiometricAuthManager` (empty callbacks, never called) vs the inline `BiometricPrompt` in `ChangePasswordScreen` | `BiometricAuthManager.kt`, `ChangePasswordScreen.kt` | Deliberately untouched. Audit §10, Q10. |
| 5 | **CSV export gating** — exports every password in cleartext to a user-chosen file with no prompt | `CsvExportHost.exportCsv` | Step 1.5 only blocks it while the vault is blocked. Audit Q15. |
| 6 | **`MainViewModel` singleton state** — process-wide owner of decrypted entries, no `onCleared()`, no lock/timeout; `VaultSession` is the eventual replacement | `MainViewModel.kt` | Not to be refactored inside a feature step. Audit §20, Q6. |
| 7 | **Authoritative data-state machine** — `DataState` (files) vs `isPasswordSet()` (prefs) are unlinked; `isDataValid()` reports `false` for `NoDataYet` | `AppInitializer`, `SecurePasswordStorage` | Audit §5, Q4. |

Also noted while working (not on the user's list): IV hex logging in
`CryptoService.decrypt` and `SecurePasswordStorage`, `//TODO: REMOVE IN PRODUCTION`
key-info helpers, and the splash screen still comparing strings instead of attempting a
vault decrypt.

---

## 6. Next task — Step 2: crypto seam refactor (behaviour-preserving)

### Goal

Expose the existing key derivation and key-based encrypt/decrypt operations so later steps
can cache the 32-byte combined key in `VaultSession` and stop re-deriving it on every
load/save. **No cryptographic behaviour change.**

### Scope

1. **Capture the baseline before touching the seam, and commit it** — this is the
   no-behaviour-change proof:
   - (a) `deriveKey` known answer: fixed ASCII password + fixed 16-byte salt → the 32-byte
     `combinedKey` as hex;
   - (b) a golden token produced by the current code (fixed key + fixed salt + fixed
     plaintext) together with the exact bytes it must keep producing;
   - (c) a real Android-written `passwords.enc` container JSON plus the plaintext it must
     still decrypt to.
2. Inspect `CryptoService` and `SecureStorage`.
3. Make the private `deriveKeyBytes` logic public/internal, e.g.
   `deriveKey(password: String, salt: ByteArray): ByteArray`, returning the existing 32-byte
   `combinedKey`. Preserve the two-PBKDF2 + XOR schedule **exactly**.
4. Add key-based encrypt/decrypt containing the current logic minus derivation, e.g.
   `encryptWithKey(plaintext, combinedKey)` / `decryptWithKey(tokenBytes, combinedKey)`.
   The core is **`ByteArray` in / `ByteArray` out** (token bytes), never Base64 strings.
5. Put Base64 in a **container-facing layer shared by both entry points** — one private
   container encode/decode helper used by the password-based *and* the key-based paths,
   because Step 3 will hand a cached session key to the same container layer. Keep the exact
   flags `android.util.Base64.URL_SAFE or NO_WRAP`. Do not swap in `java.util.Base64` in
   this step.
6. Keep the password-based APIs working as wrappers: derive the key, then delegate.
7. Tests:
   - the KAT above; round-trip; wrong key or wrong password fails the HMAC; a corrupted token
     fails; the golden container still decrypts; an existing vault file still opens through
     `SecureStorage.loadEncrypted`;
   - a structural assertion on the token layout: `0x80 | 8-byte BE timestamp | 16-byte IV |
     ciphertext | 32-byte HMAC` (`TTL_SECONDS = 0`, so golden tokens never expire);
   - **one instrumented test running the same KAT vector on a device**, to prove the JVM and
     the Android provider agree.
8. Document the **actual current** Android format in `docs/CRYPTO_SPEC.md` for the Windows
   rewrite, including every quirk. Do not "fix" quirks in this step.

### Non-goals

No container version field, iteration-count field, Argon2id, HKDF, AES-GCM, XOR-schedule
simplification, or any algorithm/format change. No salt-at-setup change. No
`SecurePasswordStorage` / Keystore alias changes. No biometric prompt changes. No
`VaultSession` wiring. No recovery/reset behaviour changes. No Windows compatibility work.
No password charset validation. No IV/clock injection parameters. No `java.util.Base64` and
no Base64 flag change.

### Acceptance

- The baseline (KAT hex, golden token, real container + plaintext) is captured and committed
  **before** the refactor, and is byte-identical after it.
- All existing Android-written vaults still open; the golden container decrypts to the same
  plaintext.
- Password-based and key-based paths are equivalent; the JVM KAT and the instrumented KAT
  produce the identical 32-byte key.
- Tests pass; debug build passes.
- `git diff` limited to the crypto seam, tests (JVM + one instrumented), and docs.

### Implementation notes for whoever picks this up

- **The Base64 boundary, precisely.** `android.util.Base64` is unavailable on the JVM, so the
  encrypt/decrypt core must be pure `ByteArray` in/out to stay unit-testable without
  Robolectric (not in this project). Base64 belongs to the **container-facing layer that both
  the password-based and the key-based entry points go through** — a private
  container-decode/encode helper used by both, not a password-wrapper-only concern, because
  Step 3's session-key path needs the same layer. Keep `URL_SAFE or NO_WRAP` exactly:
  `DEFAULT` wraps lines every 76 characters, which changes the on-disk bytes and would force
  every reader (including the future Windows app) to tolerate embedded line breaks. Do not
  introduce `java.util.Base64` here — the flags would have to be re-derived
  (`getUrlEncoder().withoutPadding()`) and the boundary bytes must not change in this step.
- **ASCII KAT — the reason is cross-provider validity**, not merely our unverified encoding:
  the same vector must be reproducible on the JVM, on Android, and later in .NET. Add no
  password charset validation in this step; record "ASCII-only passwords for test vectors" as
  a decision in `CRYPTO_SPEC.md`. Run the same vector as one instrumented test
  (`app/src/androidTest/...`; `androidx.test.runner.AndroidJUnitRunner` is already
  configured) and report that the JVM and device results matched. That test needs a
  device/emulator (`:app:connectedDebugAndroidTest`), so it is not part of the default JVM
  gate.
- **Do not inject the IV or the clock.** Both stay inside the encrypt path. Verify them
  structurally (token-layout assertion) plus the golden token and a round-trip, not by
  parameterising production code.
- Do not touch `SecureStorage`'s signatures, `SecurePasswordStorage`, `VaultSession`, or the
  recovery code. `SecureStorage.loadEncrypted` keeps calling the password-based wrapper.
- `docs/CRYPTO_SPEC.md` must state, at minimum: container JSON field names (`salt`,
  `encrypted_data`) and the exact Base64 flags; both PBKDF2 runs with their salts, counts and
  output lengths; the XOR combination; the 32-byte split (**16 AES / 16 HMAC**, so the HMAC
  key is **128-bit**); the token layout with the `0x80` byte and the big-endian seconds
  timestamp; the salt sits **outside** the MAC (the MAC covers
  `version | timestamp | IV | ciphertext` only); encrypt-then-MAC with verify-before-decrypt;
  the hand-rolled constant-time `verifyHmac`; `TTL_SECONDS = 0` (timestamp written, never
  validated); UTF-8 plaintext; the `password.toCharArray()` charset ambiguity; the ASCII-only
  test-vector policy; and the quirks list (Fernet-shaped token but non-Fernet KDF, fixed HMAC
  salt, `hmacKey[i % hmacKey.size]`, no version or iteration field on disk).

---

## 7. Working agreements for the next agent

- Verify audit claims against the code before citing them; the document predates Step 1
  and Step 1.5.
- Never put a password, key, plaintext entry, or decrypted vault content in logs,
  `toString`, `equals`/`hashCode`, `SavedStateHandle`, or Compose saved state.
- Hardcoded user-visible strings go to `res/values/strings.xml` (Russian UI).
- Keep the existing idioms: tabs in `.kt` files, `object` holders instead of DI, KDoc on
  new public surface, no reformatting of untouched code.
- Verify with `.\gradlew.bat :app:testDebugUnitTest` and `.\gradlew.bat :app:assembleDebug`.
- Finish every task with: files changed, tests added/run, deviations from the spec, and the
  manual verification still owed.
