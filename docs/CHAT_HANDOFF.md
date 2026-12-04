# CHAT_HANDOFF — decisions, roadmap and working method
Snapshot: 2026-11-30. Complements `docs/AGENT_HANDOFF.md` (code facts) and
`docs/PROJECT_FACTS.md` (21-question audit) and `docs/CRYPTO_SPEC.md` (format).
This file records what was DECIDED and WHY, plus current state and next steps.
Items marked UNVERIFIED must be checked against the repo before acting.

## 1. Project facts
- Android app: Kotlin + Compose password notebook ("paper notebook replacement").
  Package `com.example.myklyuchik2`. Project: `C:\Users\vvmak\AndroidStudioProjects\MyKlyuchik2`
- Git remote: github.com/makarvv-gh/pwd-mgr. Working branch: `extended_ver5`.
- minSdk 28, targetSdk 36, compileSdk 37. Gradle 9.3.1.
  (A stale comment in `utils/SecureLockChecker.kt` says minSdk 26 — ignore.)
- Windows companion app exists, has its own local data file. **No cloud sync.**
  Interchange = CSV export/import, plus encrypted-file portability as a goal.
- **Android is now the authoritative implementation.** The Windows app's crypto
  diverged (a Python port drifted from its spec, incl. Base64 applied twice) and
  will be REWRITTEN against `CRYPTO_SPEC.md`. Do not preserve Windows compat.
- Dev machine: Windows, PowerShell terminal in Android Studio.
  adb: `C:\Users\vvmak\AppData\Local\Android\Sdk\platform-tools` (not on PATH by default;
  `$env:Path += ";C:\Users\vvmak\AppData\Local\Android\Sdk\platform-tools"`).
- Test device: Honor 50 (Class 3 fingerprint). Emulator: `Klyuchik_Test_API_36`
  (aka Medium_Phone_API_36.1). Real data lives in the Windows app; Android uses a
  dummy CSV. A backup of the real vault exists off-device.
- Owner is a novice Android developer. Explain plainly; provide paste-ready agent
  prompts rather than assuming Kotlin fluency.
- Tooling: the Qoder agent was lost mid-project. `.lingma/` may hold cached session
  data. The workflow below is tool-agnostic.

## 2. Product goal and security boundary
Add optional biometric "convenience unlock" so the user need not type a long master
password every launch.
- **Must work on Class 2 (weak) biometric devices**, not only Class 3.
- Fallback = the device's existing lock screen credential (PIN/pattern/password).
  The app does NOT choose PIN vs pattern; the system renders whatever is set.
- **Security boundary = "someone who can unlock this phone."** Explicitly NOT
  forensic/root-resistant. This is a deliberate, accepted trade.
- Not a banking/gov app. Convenience matters more than hardware-enforced gating.

## 3. Architecture decisions (settled — do not relitigate)
1. **Two layers.** Layer 1: passphrase → KDF → key → encrypts the container
   (portable, unchanged). Layer 2: a LOCAL cache of the derived key, wrapped by an
   Android Keystore key, released after a prompt. Layer 2 is deletable at any time;
   Layer 1 always works.
2. **The derived key never goes into Android Keystore.** Keystore cannot import a
   symmetric key derived elsewhere. Keystore holds a SEPARATE random AES-256-GCM
   wrapping key; the derived key is a `ByteArray` in RAM, wrapped into a local blob.
3. **No `CryptoObject`, no `setUserAuthenticationRequired(true)`.** Auth-per-use
   Keystore keys require Class 3. Class 2 support therefore requires a
   non-auth-bound wrapping key, with the gate enforced in app logic + BiometricPrompt.
   Consequence accepted: root/code-execution can bypass the prompt; offline
   extraction cannot (hardware-bound key).
4. **Cache the 32-byte `combinedKey`**, not the password and not 16 bytes. Both the
   AES and HMAC halves come from it, so it fully replaces the password for read AND
   write, and skips 200k PBKDF2 iterations per operation.
5. **One prompt configuration for all devices:**
   `BIOMETRIC_WEAK or DEVICE_CREDENTIAL` (WEAK is a superset of STRONG).
   No `setNegativeButtonText` (mutually exclusive with DEVICE_CREDENTIAL).
   No CryptoObject. Query `canAuthenticate` with the SAME authenticator set.
6. **Do NOT build an app-specific PIN.** Device credential gives hardware-backed
   throttling (TEE/Weaver), system UI, and no secret for the app to store.
7. **Do NOT chase biometric-enrollment invalidation.** Enrolling a fingerprint
   requires the device credential, so with credential fallback it is logically
   redundant. Optional "strict mode" (Class 3 + CryptoObject +
   `setInvalidatedByBiometricEnrollment`) may be added later as a user setting.
8. **Auto-lock: grace period, not immediate.** Default 60 s after backgrounding
   (options: immediate/15 s/60 s/5 min/never), immediate on process death, plus
   manual "Lock now". NEVER lock on rotation/config change. Use `elapsedRealtime`.
   Clearing the key from memory is the security property, not hiding the UI.
9. **Reinstall = fresh start** is the product policy, BUT: **never delete or
   overwrite the vault silently.** Deletion only via an explicit, second-confirmed
   user action. Recovery UI is modal in-app (back disabled, no editable UI behind):
   "Exit" (preserves file) or "Delete and start fresh". Orphan case (vault present,
   install marker missing) must NOT silently delete; no "adopt existing vault"
   escape hatch (policy), and its copy must not promise that retrying will help.
   Reset clears: `filesDir/passwords.enc`, install marker, password prefs, Keystore
   alias `master_password_key`, in-memory state. Prefer LAZY key regeneration.
10. **A failed open must never look like an empty vault.** Empty list is valid only
    when no vault exists or a successfully decrypted vault has zero entries.
    Central logic guards (not UI-only) must block every write path after a failed open.
11. **ASCII-only master passwords: DECIDED, NOT IMPLEMENTED.** Rationale is
    cross-platform byte determinism, not "best practice" (NIST actually recommends
    accepting Unicode). Printable ASCII 0x20–0x7E incl. space, min ~12, allow 64+,
    no composition rules. **Validate at set/change ONLY, never at unlock** (would
    lock the user out of an existing vault). Never trim or normalize. Vault CONTENT
    stays Unicode (explicit UTF-8).
12. **Compose/host:** androidx `BiometricPrompt` requires a `FragmentActivity` host.
    Use `androidx.biometric:biometric:1.1.2+`, not the framework class.
13. **No Application subclass / manifest edit** was made for the session; a lazy
    object holder is used instead (`VaultSessionProvider`). Revisit only when a step
    genuinely needs Context/lifecycle.
14. `VaultState.Unlocked` and `SecretKeyHolder` must NOT be data classes (auto
    `toString` leaks key material). No secrets in logs, `toString`, `equals`,
    `SavedStateHandle`, `rememberSaveable`, or Compose saved state.

## 4. Crypto — FROZEN (authoritative detail in CRYPTO_SPEC.md)
- Container JSON: `salt` + `encrypted_data`, Base64 `URL_SAFE or NO_WRAP`, ONE
  application per field per direction. Written to `filesDir/passwords.enc`.
- KDF: TWO PBKDF2-HMAC-SHA256 runs, 100_000 iterations each, 32 bytes each:
  (a) file salt, (b) literal ASCII salt `"HMAC_KEY_SALT_0123456789"`.
  Byte-wise XOR (`hmacKey[i % hmacKey.size]`, a no-op) → 32-byte `combinedKey`,
  split `[0..15]` = AES-128 key, `[16..31]` = HMAC-SHA256 key (128-bit).
- Token: `0x80 | 8-byte big-endian Unix seconds | 16-byte IV | AES-CBC/PKCS5
  ciphertext | 32-byte HMAC-SHA256`. Encrypt-then-MAC; verify-before-decrypt.
  HMAC covers everything except the trailing 32 bytes. Salt is OUTSIDE the MAC
  (authenticated only implicitly via the KDF).
- `verifyHmac`: hand-rolled XOR-accumulate, early length check, no short-circuit.
  Verbatim; deliberately NOT `MessageDigest.isEqual`.
- `TTL_SECONDS = 0` → timestamp parsed but never enforced (golden tokens never expire).
- **NOT Fernet** despite `FERNET_VERSION` and the layout. No standard Fernet library
  will open these files. Never label the format "Fernet".
- Iteration count is HARDCODED and absent from disk → changing it bricks every
  existing vault. No version field. This is the biggest structural backlog item.
- Base64 exception: `SecureStorage.saveEncrypted` decodes the salt itself (same
  flags, decode-only; live caller `MainViewModel`). CRYPTO_SPEC must state this
  exception, not claim "only CryptoService touches Base64".
- Post-Step-2 seam: `data/encryption/VaultCrypto.kt` = pure JCE core, no `android.*`
  (`generateSalt`, `deriveKey`, `encryptWithKey`, `decryptWithKey`, `verifyHmac`,
  public layout constants). `data/encryption/CryptoService.kt` = Android container
  boundary, the only Base64 site in the package; password-path signatures unchanged;
  key-path entry points `encryptToContainer(data, combinedKey, salt)` /
  `decryptFromContainer(container, combinedKey)` added for Step 3.
  IV/timestamp generated INSIDE encrypt; nothing injectable.
  decrypt order: decode salt → decode token → deriveKey → core (fail-fast).

## 5. Current state (as of 2026-11-30)
Commits on `extended_ver5`:
- `69b1993` leaky log lines removed
- `ea5f51f` Step 2 Phase A — goldens frozen from unmodified code
  (`app/src/androidTest/assets/golden_vault.json`, `CryptoTestVectors.kt`,
  `CryptoKeyDerivationKatTest.kt`, `CryptoDeviceVectorsTest.kt`)
- `d0146f3` Step 2 Phase B — VaultCrypto/CryptoService seam split (6 files)

**UNCOMMITTED at snapshot (verify with `git status`):**
- Step 1: `app/src/main/java/.../session/`, `app/src/test/java/.../session/`
- Step 1.5: `data/storage/VaultOpen.kt`, `data/storage/LocalVaultReset.kt`,
  `ui/vaultrecovery/`, `app/src/test/java/.../data/storage/`, `.../ui/`, plus
  modified: MainActivity, PasswordRepository, SecurePasswordStorage, SecureStorage,
  CsvExportHost, CsvImportHost, EntryViewModel, MainScreen, MainViewModel, UiState,
  AppNavHost, SettingsScreen, AppInitializer, strings.xml
- Step 2 Phase C: modified `CryptoDeviceVectorsTest.kt`, `VaultCryptoTokenTest.kt`
- `app/build.gradle`, `gradle/libs.versions.toml` (JUnit/coroutines deps)
- **`docs/` UNTRACKED** — PROJECT_FACTS, AGENT_HANDOFF, CRYPTO_SPEC, this file
- Untracked misc: `app/src/main/assets/` (INSPECT — do not commit real secrets),
  launcher icons, `.gradle/`, `build/`, `.idea/`, `.lingma/` (must be gitignored)

Recovery actions instructed (UNVERIFIED whether done):
1. Fix `.gitignore`: `.gradle/ build/ app/build/ .idea/ .lingma/ local.properties
   captures/ *.jks *.keystore`
2. Inspect `app/src/main/assets/` and `.lingma/`
3. Three commits: gitignore; `docs`; then everything else as a WIP snapshot
4. `git push origin extended_ver5`

Test status: last reported JVM 62/0, device 8/8, assembleDebug green (Phase C).
Phase B commit message records JVM 58/0, device 6/6. A later `testDebugUnitTest`
run reported "24 up-to-date" — **no tests actually ran**, so the count is UNVERIFIED.
Force with `.\gradlew.bat :app:cleanTestDebugUnitTest :app:testDebugUnitTest`
or `--rerun-tasks`, or read `app/build/reports/tests/testDebugUnitTest/index.html`.
62 ⇒ Phase C tests present; 58 ⇒ absent.

## 6. Roadmap and status
- Step 0 / 0b — read-only audits → PROJECT_FACTS.md (21 questions). DONE.
- Log removal (3 plaintext-password log lines). DONE (`69b1993`).
- Step 1 — test bootstrap + `VaultSession` skeleton, ADDITIVE ONLY, not wired. DONE
  (uncommitted). API: `Clock`/`AndroidClock`; `SecretKeyHolder` (owns array,
  `withKey`, `isClosed`, `close` zeroizes); `UnlockMethod{MASTER_PASSWORD,CONVENIENCE}`;
  `LockReason{MANUAL,PROCESS_START,BACKGROUND_TIMEOUT,INVALIDATED}`;
  `VaultState.Locked` (data object) / `Unlocked` (plain class);
  `VaultSession(clock)` with `state: StateFlow`, `onUnlocked`, `lock(reason)`,
  `lastLockReason` (init PROCESS_START), `onBackgrounded/onForegrounded`
  (timestamps ONLY, no timeout logic). Verify against code.
- Step 1.5 — fail-closed vault open + modal recovery + explicit reset. DONE
  (uncommitted). Guard coverage of the legacy re-save path UNVERIFIED.
- Step 2 — crypto seam refactor, behaviour-preserving. Phase A/B committed;
  Phase C (extra tests + CRYPTO_SPEC.md) present but uncommitted.
- **Step 3 — NEXT. Single choke point + real password verification. NO BIOMETRICS.**
  `VaultSession` becomes sole custodian of the 32-byte key; replace
  `if (password == decryptedPassword)` in SplashScreen with derive-and-verify
  (HMAC via the vault, or a verifier when no vault exists); remove
  `storage.decryptPassword()` from `MainViewModel`; every retrieval site routes
  through the session or blocks. Blocker: needs the five audit sections (below).
- Step 4 — capability probe + BiometricPrompt wrapper (`UnlockAuthenticator`
  interface, fakeable; single-flight; error→outcome mapping; reconcile the two
  existing biometric implementations).
- Step 5 — opt-in convenience-unlock enrollment AFTER a successful master-password
  unlock, with plain-language boundary consent text. Setup must never block on
  biometrics. Existing secure-lock gate + terminal abort stay.
- Step 6 — normal launch: unlock screen, auto-prompt once (guarded against
  recreation), "Use master password" secondary; PBKDF2 skipped on quick unlock.
- Step 7 — auto-lock (ProcessLifecycleOwner + elapsedRealtime) + manual lock +
  FLAG_SECURE.
- Step 8 — settings, step-up gating (export / change password / disable quick
  unlock require the master password even when biometric-unlocked).
- Step 9 — invalidation/recovery: one path, keyed on "cannot open vault".
- Step 10 — test harness + device matrix (Class 3, Class 2-only, no biometrics,
  insecure lock screen, oldest/newest API).
- **Stage 2 (later)** — stop storing the password: generate salt at master-password
  setup (touches 4 write sites), add a verifier for the no-vault state, cache the
  32-byte key instead of the password, new alias + blob in `noBackupFilesDir`,
  migrate on first successful password entry, then delete old prefs + alias.
- **Backlog** — container v2 (version field, iterations on disk, authenticated
  header, Argon2id, AES-GCM or keep EtM); backup/restore rules to enforce
  fresh-start; ASCII validation at set/change; CSV export warning + step-up;
  `changePassword` atomicity; unify `DataState` vs `isPasswordSet`.

## 7. Known landmines
- Splash "login" is a STRING COMPARISON against a password the app already read
  freely; `MainViewModel` decrypts independently → two doors, no real gate (today).
- Master password stored REVERSIBLY: plain SharedPreferences
  `secure_password_prefs.xml` (`encrypted_password`, `password_iv`), AES-256-GCM
  under Keystore alias `master_password_key`, `setUserAuthenticationRequired(false)`.
  `PasswordRepository.changePassword` needs the current password — that's why.
- `MainViewModel` is a process-wide singleton owning decrypted entries.
- `loadEncrypted` used to return an empty list on failure → silent overwrite risk.
- Salt is generated LAZILY at first vault write (`EntryViewModel:337`,
  `CsvImportHost:190/213/227`), nowhere before that. It can CHANGE at runtime →
  a cached key must be invalidated when the container salt changes.
- Install marker lives in `noBackupFilesDir/1st_install_marker` → excluded from
  backup → restore produces "orphan" vaults. `allowBackup=true`, rules empty.
- Two competing biometric implementations: `BiometricAuthManager` (empty callbacks)
  and an inline prompt in `ChangePasswordScreen`.
- CSV export writes all passwords in cleartext to a user-chosen file, ungated.
- `DataState` (AppInitializer) and `isPasswordSet()` are unlinked.
- JVM unit tests: `android.util.Base64` is a stub. Keep the core pure ByteArray.
  In JVM test code decode android Base64 with `java.util.Base64.getMimeDecoder()`
  (getDecoder() throws on line terminators). Do NOT swap production Base64.
- PowerShell 5.1 `>` redirection writes UTF-16 and corrupts pulled binary files;
  use cmd or `-AsByteStream` / `-Encoding Byte`.
- Emulator biometrics: enroll a fingerprint, then
  `adb -s emulator-5554 emu finger touch 1`.

## 8. Standing rules for ANY coding agent
- Plan first: output plan + exact file list + questions, NO code. Wait for approval.
- One phase per task; stop and report after each; report `git status` and COMMIT at
  the end of every phase, including docs and build files.
- Explicit NON-GOALS in every prompt; forbid touching unrelated files.
- Capture goldens/test vectors BEFORE any refactor; commit them first.
- No new dependencies without approval. No destructive git commands, `adb pm clear`,
  `adb uninstall`, or dependency additions without explicit approval.
- No secrets in logs/`toString`/data classes/saved state.
- Do not "improve" crypto. The XOR schedule and fixed HMAC salt must be preserved
  bit-for-bit until a deliberate, versioned format change.
- When the agent proposes a sensible simplification, check whether it is missing
  roadmap context before accepting.

## 9. Open items to verify (were requested, not yet supplied)
1. Real JVM test count (58 vs 62).
2. `dir docs` — which documents survived.
3. **Five sections of PROJECT_FACTS.md** (blocker for Step 3):
   "The single chokepoint"; "The six retrieval sites that must handle 'locked'";
   "Forced consequences — without these the gate changes nothing";
   "Independent of the gate, but adjacent"; "What does not need to change".
4. `CRYPTO_SPEC.md` §1 — Base64 rule must acknowledge the
   `SecureStorage.saveEncrypted` exception.
5. `grep -rn "saveEncrypted" app/src/main` — confirm the Step 1.5 guard covers the
   `MainViewModel` → `SecureStorage.saveEncrypted` legacy re-save WRITE path.
6. Manual smoke test on emulator with dummy data: vault opens; corrupt file →
   blocking recovery, no editable UI, file preserved; Exit → relaunch shows same
   screen; Delete-and-start-fresh → confirmation → working first run; rotation on
   Main does not lock.

## 10. How to resume in a fresh conversation
Paste: "Read docs/CHAT_HANDOFF.md, docs/AGENT_HANDOFF.md, docs/PROJECT_FACTS.md and
docs/CRYPTO_SPEC.md. Verify claims against the code; report contradictions; do not
guess. Confirm current git state and test count. Then write the Step 3 spec
(single choke point, real derive-and-verify, no biometrics), plan-first, with an
explicit file allowlist and non-goals."