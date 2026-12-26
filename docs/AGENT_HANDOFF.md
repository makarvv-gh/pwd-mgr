# Agent Handoff — pwd-mgr (Android)

- Repo: `C:\Users\vvmak\AndroidStudioProjects\MyKlyuchik2`, branch `extended_ver5`.
- State as of 2026-12-26: session policy complete; "remove the reversible master password" arc
  COMPLETE through C6a (C6b housekeeping deferred, fully specified in §9). Verify CI is green on the
  tip before new work.
- Tests: **106 JVM + 45 device**, green at merge. CI (`.github/workflows/ci.yml`) runs
  `assembleDebug testDebugUnitTest` only (JVM). Device suite runs locally:
  `.\gradlew.bat :app:connectedDebugAndroidTest` (emulator/device; platform-tools on PATH for manual adb).
- Shell: PowerShell (no `find`/`grep`; `rm` is not delete — use the file tools).

## 0. Where things live

| Document | Path | Contents |
|---|---|---|
| The audit | `docs/PROJECT_FACTS.md` | 1,620-line audit (§0–§21 + open questions + minimal change surface). Predates Steps 1.5+; verify any citation against code before quoting. |
| Crypto spec | `docs/CRYPTO_SPEC.md` | Frozen, as-implemented vault format — authoritative for the future Windows rewrite. |
| This handoff | `docs/AGENT_HANDOFF.md` | Current state + next task. |

## 1. Current architecture facts

### 1.1 Shape and singletons (no DI)
- Kotlin 2.2.10, AGP 9.1.1, Compose BOM 2026.05.01; `minSdk 28`, `targetSdk 36`, `compileSdk 37`;
  JUnit 4.13.2; `kotlinx-coroutines-core 1.9.0`. **No** Robolectric / coroutines-test / Turbine / mocking.
- No DI. Process-wide holders: `MainViewModel.getInstance(context, assetManager)` (also a `ViewModel.Factory`),
  `SecurePasswordStorage.getInstance(context)`, `PasswordRepository.getInstance(context, mainViewModel)`,
  `object SecureStorage / CryptoService / AppInitializer / VaultSessionProvider` (`session by lazy`, synchronized — **wired**, see §1.6).
- Single Activity `MainActivity : FragmentActivity` (androidx.biometric). Compose + `AppNavHost`.
  Start destination decided once in `onCreate` from `AppInitializer.determineDataState()` + `SecureLockChecker` → `LaunchDestination`.
- `Screen` routes: `splash`, `first_time`, `secure_lock_required`, `main`, `settings`, `vault_recovery`,
  `entry/{entryId}?mode=`, `change-password`, `error`.
- `MainViewModel` owns `UiState` (`allEntries`, `filteredEntries`, `filters`, `entryToEdit`, `vaultOpen`) →
  decrypted entries in process memory. No `onCleared()`.
- CSV import/export: headless Activity-scope ViewModels; launchers bypass `ActivityResultRegistry` with fixed
  request codes (FragmentActivity 16-bit limit).

### 1.2 Vault file and crypto — FROZEN
See `docs/CRYPTO_SPEC.md` (authoritative). Summary: `filesDir/passwords.enc` = JSON `{"salt","encrypted_data"}`,
both Base64 `URL_SAFE or NO_WRAP`. `VaultCrypto` = pure JCE core (no `android.*`): `deriveKey`
(2× PBKDF2WithHmacSHA256 100k + XOR), `encryptWithKey`/`decryptWithKey`
(`0x80 | BE timestamp | IV | AES-128-CBC | HMAC-SHA256`), constant-time `verifyHmac`.
`CryptoService` = the ONLY class applying Base64 to vault fields (one `encodeForContainer`/`decodeFromContainer`
pair; password + key entry points; `deriveKeyForContainer`; `saltOf`). No version/iteration field on disk.
Goldens (`CryptoTestVectors` JVM, `golden_vault.json` device) captured pre-refactor — **never regenerate** to pass a test.

### 1.3 Master-password storage (not auth-bound)
`SecurePasswordStorage`: master password stored **reversibly** in `shared_prefs/secure_password_prefs.xml`
(`encrypted_password`, `password_iv`), AES-256/GCM under AndroidKeyStore alias `master_password_key`,
`setUserAuthenticationRequired(false)`. `decryptPassword()` is the only function returning it
(`runBlocking(IO)`; null on failure). `getOrCreateKey()` lazy (re)creation; `resetStoredPassword()` clears prefs +
deletes alias, no regeneration. Removing reversible storage is a later step (needs migration).

### 1.4 Data-state machine
`DataState { SpuriousData, FirstTimeUse, NormalUse, NoDataYet }` (`SecureStorage.kt`); marker
`noBackupFilesDir/1st_install_marker`. `determineDataState()` side-effect free. `isPasswordSet()` (prefs) still
unlinked from `DataState` (deferred #7).

### 1.5 Vault-open state + write gate (source of truth)
- `VaultOpenTracker` (`@Volatile`, `data/storage/VaultOpen.kt`) is the process-wide source of truth.
  `VaultOpenState { NotOpened, Opened, Blocked(reason) }`; `VaultBlockReason { OPEN_FAILED, ORPHANED_VAULT }`.
- `MainViewModel.setVaultOpenState` (private) is the **sole writer** of tracker + `UiState.vaultOpen` (read-only
  projection). Public `markVaultBlocked(reason)` is the defensive entry (splash VaultUnopenable routing + orphan check).
- Write gate: `SecureStorage.saveEncryptedWithSalt` **and** `saveEncryptedWithKey` call
  `VaultOpenTracker.requireOpenForWrite(path)` BEFORE any crypto/write; refusal throws `VaultWriteRefusedException`,
  file byte-identical. `VaultWriteGuard.mayWrite`: `Opened`→true; `Blocked`→false; `NotOpened`→only if file absent.
- Fail-closed load: one `openVault` parse shared by `loadEncrypted` (password) and `loadEncryptedWithKey` (key).
  Missing file → `emptyList`; existing file → every failure becomes `VaultOpenException` (`VaultOpenReader`).
  Opening never rewrites; deletion only via confirmed `LocalVaultReset.resetAll()`.
- Recovery: one shared `VaultRecoveryScreen`, two hosts — `MainScreen` in-place short-circuit (runs BEFORE any
  editable UI or load effect) and the `vault_recovery` route (orphan only). Two actions: Exit (file kept) /
  Delete-and-start-fresh (second confirmation → `LocalVaultReset`). Back consumed.

### 1.6 Session — WIRED (Step 3b-2b)
- `VaultSessionProvider.session` holds the verified 32-byte combined key while open. `VaultSession.onUnlocked(key, method)`
  takes ownership and zeroizes any previous key; `lock(reason)` idempotent, zeroizes.
- `MainViewModel.loadEntries` is the ONLY caller of `session.onUnlocked`: derive key once
  (`CryptoService.deriveKeyForContainer` from container salt + stored password) → `SecureStorage.loadEncryptedWithKey`
  → `onUnlocked(key, MASTER_PASSWORD)` BEFORE `setVaultOpenState(Opened)` → publish. Any failure / stored-password-null
  → `blockVault(OPEN_FAILED)` + `session.lock(INVALIDATED)`.
- `blockVault` and `confirmVaultReset` lock/zeroize the session. `saveAndPersist`: session `Unlocked` →
  `SecureStorage.saveEncryptedWithKey` (original container salt preserved); else the unchanged password path.
- `VaultSession` has `onBackgrounded`/`onForegrounded` timestamps but **no timeout locking yet**. `lastLockReason` initial `PROCESS_START`.

### 1.7 Splash gate (Step 3b-3)
- `ui/splash/SplashAuth.kt`: sealed `SplashResult { Success, WrongPassword, VaultUnopenable, NoVault }`.
  `classifySplash(typed, stored, vaultExists, probeVault)` = pure decision table (JVM-testable):
  stored null → VaultUnopenable; typed blank or constant-time mismatch → WrongPassword; match+absent → NoVault;
  match+present → probe (Success / VaultUnopenable). `deriveAndVerify(typed, stored, vaultPath)` blocking (call on
  `Dispatchers.IO`), READ-ONLY: never writes file/tracker/UiState, never hands the key to the session; zeroizes its
  temp key in `finally`. Probe derives from the TYPED password.
- `SplashScreen`: `isChecking` disables the login button during the check (double-tap guard); `withContext(IO)` fetches
  stored (`runCatching`→null) then `deriveAndVerify`; Success/NoVault → `onAuthenticated` (Main); WrongPassword → error;
  VaultUnopenable → `onVaultUnopenable`.
- `AppNavHost` splash composable: `onVaultUnopenable` → `mainViewModel.markVaultBlocked(OPEN_FAILED)` → navigate Main
  (`popUpTo` splash inclusive) → MainScreen in-place recovery. `vault_recovery` route stays orphan-only. No SplashViewModel.
- Accepted cost: startup derives twice (splash probe + loadEntries). Removing that is a later step (touches key custody).

## 2. Completed work (verified in code)
- Log removal (`69b1993`); Step 1 session foundation; Step 1.5 fail-closed + recovery + write guards.
- Step 2: Phase A goldens (`ea5f51f`), Phase B seam split (`d0146f3`) — VaultCrypto/CryptoService; CRYPTO_SPEC.md written.
- Step 3b-1: `deriveKeyForContainer` + `loadEncryptedWithKey`; loadEntries captures key custody.
- Step 3b-2a: `CryptoService.saltOf`. Step 3b-2b: `VaultOpenTracker` source of truth + `saveEncryptedWithKey` +
  saveAndPersist session-key path; blockVault/confirmVaultReset zeroize.
- Step 3b-3: splash derive-and-verify. 5 files: `SplashAuth.kt` (new), `SplashScreen.kt`, `AppNavHost.kt`,
  `SplashDecisionTest.kt` (new, 11 JVM), `SplashDeriveVerifyDeviceTest.kt` (new, 10 device). Coder commit `784e1a9`
    + a follow-up test-fix commit (corruptedToken byte-capture order), merged into `extended_ver5`.
- Backup hardening: `android:allowBackup="false"` + whole-domain excludes (`file` and `sharedpref`,
  `path="."`) in `data_extraction_rules.xml` (cloud-backup AND device-transfer) and `backup_rules.xml`
  (API 28-30). Config-only, 3 files, no Kotlin. Removes the reinstall/restore stale-vault vector;
  orphan guard kept as defense-in-depth. Verified on device: reinstall -> first-time launch, no stale
  vault. (Coder `de15d02` + align merge `e7bc76e`, merged into `extended_ver5`; test counts unchanged.)
- Rekey hotfix: `MainViewModel.rekeyAfterPasswordChange(newPassword)` derives a key from the
  container salt + new password, VERIFIES it via `loadEncryptedWithKey`, then adopts it into the
  session; on any failure it LOCKS the session so `saveAndPersist` falls back to the password path
  (which reads the new stored password and writes correctly). Called from BOTH ChangePasswordScreen
  success branches (biometric callback + non-biometric fallback). Fixes a CONFIRMED data-loss bug:
  after a password change the session kept the OLD key, and `saveEncryptedWithKey` never verifies
  the key, so the next entry save silently produced a vault the new password could not open
  (change password -> edit entry -> relaunch = bricked vault). 2 production files +
  `RekeyInvariantDeviceTest` (2 device tests). Verified: 36/36 device; manual biometric-path
  sequence passes on a real device. 
- `PasswordRepository.changePassword` reads entries FROM DISK before storing the new password (unchanged).

## 3. Decisions already made — do not re-litigate

| Decision | Consequence |
|---|---|
| Android is authoritative; Windows rewritten | Android-compatible output is the requirement. |
| Reinstall / restore = fresh start | Recovery offers only Exit / Delete-and-start-fresh; no adoption, re-marking, or retry. |
| No silent deletion, ever | `determineDataState` side-effect free; `LocalVaultReset.resetAll()` (confirmed) sole deletion path. |
| Fail closed on vault-open failure | An unopenable existing vault never yields an empty list / accepts a write; `emptyList()` only for no-file or genuinely empty after success. |
| Keys never auth-bound | `setUserAuthenticationRequired(false)`; alias/spec stay; lazy regen after confirmed reset. |
| No biometric wiring yet | `BiometricAuthManager` + `ChangePasswordScreen` prompt byte-identical. |
| Session IS wired (3b-2b); custody fixed | `loadEntries` sole `onUnlocked`; splash never takes custody; blockVault/confirmVaultReset zeroize. Don't move custody without an explicit step. |
| Crypto / container FROZEN | No algorithm/layout/salt-lifecycle/iteration/Keystore change without migration + Windows rewrite. |
| Deferred issues stay deferred | Unless a step names them. |

## 4. Tests + manual checks
- Totals: **94 JVM + 36 device** (green at 3b-3 merge). JVM may assert only refusal/decision paths
  (`android.util.Base64` is a stub); ALL allow-path coverage is instrumented (`androidTest`, AndroidJUnit4).
- New in 3b-3: `SplashDecisionTest` (11) — decision table + probe-invocation counts;
  `SplashDeriveVerifyDeviceTest` (10) — real temp vaults, ASCII passwords, never `setForTesting(Opened)`, never
  `VaultSessionProvider`, fresh writes under NotOpened+absent, tracker-unchanged + byte-identical assertions.
- Earlier suites (names; see code for counts): `ExampleUnitTest`, `session.SecretKeyHolderTest`, `session.VaultSessionTest`,
  `data.storage.VaultOpenReaderTest / VaultWriteGuardTest / SecureStorageLoadEncryptedTest`,
  `ui.main.model.UiStateVaultOpenTest`, `data.encryption.CryptoKeyDerivationKatTest / VaultCryptoTokenTest`;
  device: `CryptoDeviceVectorsTest`, `VaultKeyCaptureDeviceTest`, `VaultKeyWriteDeviceTest`, `VaultWriteGuardDeviceTest`, `ExampleInstrumentedTest`.
- Manual checks DONE on device (2026-12-12, 3b-3): wrong password stays on splash + button re-enables;
  corrupted vault / stored-unavailable → in-place recovery (no Main UI reachable); Exit keeps file + relaunch reproduces;
  confirmed reset wipes; password-set-no-vault → empty Main; first entry saves/persists/editable; double-tap guarded (correct + wrong).
- NON-biometric fallback branch (optional — same rekey call, plus a state-only saveAndReload; exercise on an emulator with no biometrics enrolled).
  Carry forward any earlier-step manual checks not yet run.

## 5. Known deferred issues (do not fix opportunistically)
1. 1. ~~Backup rules~~ — **DONE** (backup hardening): `allowBackup=false` + whole-domain excludes in both rule files. Reinstall no longer restores a stale vault (verified on device). Orphan guard retained for D2D/adb/OEM/manual-copy orphans and pre-existing cloud copies.
2. **Salt lifecycle** — salt created at first write, not setup; blank-salt decode → empty array in `appendEntryToExistingFile` / legacy `saveEncrypted`.
3. **Container version / iteration fields** — needs migration.
4. **Duplicate biometric implementations** — `BiometricAuthManager` vs inline `ChangePasswordScreen` prompt. Also decide whether the password-change biometric step-up should exist at all: it falls back to password-only when biometrics are unavailable, so it is not a consistent security boundary — the typed old master password is the real authentication.
5. **CSV export gating** — cleartext export, no prompt; only blocked while vault blocked.
6. **MainViewModel singleton state** — no `onCleared()`/lock/timeout; `VaultSession` eventual replacement.
7. **DataState vs isPasswordSet unlinked.**

Also noted:
- `SecurePasswordStorage` IV hex logging + `TODO: REMOVE IN PRODUCTION` key-info helpers STILL present.
  (`CryptoService` IV logging was removed in Step 2B; `data/encryption` has no logging.)
- `CRYPTO_SPEC` §1 read-flow diagram + §5 fail-fast note predate 3b-1's `loadEncrypted` composition:
  `deriveKeyForContainer` evaluates before the token decode, so a malformed token Base64 with a valid salt now fails
  AFTER PBKDF2 on that path (`CryptoService.decrypt` retains the frozen order). Error-path timing only; fail-closed
  unchanged. Refresh in a dedicated spec pass.
- Startup double derivation (splash probe + loadEntries) — accepted in 3b-3; optimize later.

## 6. Next task
Optional next step: **C6b housekeeping** — §9 contains a complete, executable spec including two
migration traps and the replacement device coverage. It is pure deletion plus four new tests.
Beyond that, a roadmap choice: cloud sync design (needs Windows parity first), biometric
reconciliation, or the deferred UI items in §8/§9. Human chooses; do not start unrelated work.

## 7. Working agreements
- Verify claims against CODE before citing; docs may predate recent steps.
- Never put password/key/plaintext/decrypted vault in logs, `toString`, `equals`/`hashCode`, `SavedStateHandle`, Compose saved state.
- Hardcoded user-visible strings → `res/values/strings.xml` (Russian UI).
- Keep idioms: tabs in `.kt`; `object` holders (no DI); KDoc on new public surface; no reformatting untouched code.
- Kotlin block comments NEST — never put `/*` inside a comment.
- Instrumented tests → `androidTest` (not `test`); JVM tests must not import `android.*`.
- Coder is cloud-based, cannot compile/test, small tool quota; keep tasks ~3 files; CI is the verifier; commit BEFORE
  publishing; merge only when CI green on the right commit. Git: network via IDE, local via terminal; Update Project before local work.
- Verify: `.\gradlew.bat :app:testDebugUnitTest` and `:app:assembleDebug` (JVM gate); `:app:connectedDebugAndroidTest` for device.
- Finish every task with: files changed, tests added/run, deviations, manual verification still owed.

## 8. Session policy — COMPLETE (commits 1-4 + three follow-up fixes)

### Landed
- Commit 1 (`b0a5277`): `session/LoadGate.kt` — pure, no Android, no I/O:
  `mayAttemptLoad(state, lastLockReason, vaultFileExists) =
   state is Unlocked || lastLockReason == PROCESS_START || !vaultFileExists`.
  Wired as the FIRST statement of `loadEntries()`, BEFORE `viewModelScope.launch`, so a refusal is
  silent. `LoadGateTest` = 6 JVM tests.
- Commit 2 (`6a4bed6`): session-key load path + `unlockWithKey(key, method): Boolean` (Blocked ->
  zeroize + false; otherwise adopt then Opened). File-private `SessionLockedException`;
  `IllegalStateException` converts to it ONLY when `key.isClosed`, otherwise rethrown.
  `SessionKeyLoadDeviceTest` = 4 device tests.
- Commit 3: `SplashOutcome` — `Unlocked` is a PLAIN class carrying the live key, secret-free toString,
  identity equality. `classifySplashOutcome` wraps the UNCHANGED `classifySplash` via a capturing
  probe, so row order and probe counts hold and `SplashDecisionTest` is untouched. `probeVault`
  returns `ByteArray?` and zeroizes only when NOT handed over. SplashScreen captures the key INSIDE
  the IO block with try/finally so cancellation still zeroizes. AppNavHost hands the key to
  `unlockWithKey`. NET: startup derives ONCE. `SplashOutcomeTest` (6 JVM);
  `SplashDeriveVerifyDeviceTest` retyped + 1 new (11 device).
- Commit 4: `LoadGate.nextOpenState` (sticky-Blocked, 5 JVM tests — LoadGateTest now 11);
  `lockVaultForScreenOff()` / private `lockVaultIfUnlocked(reason)`; dedicated BUFFERED
  `Channel<LockReason>` + `lockEvents`; precedence-guarded `setVaultOpenState`;
  `publishIfStillCurrent` in BOTH load paths; D8 refusal in `getDecryptedPassword`; MainActivity's
  ACTION_SCREEN_OFF receiver (onCreate/onDestroy); AppNavHost collects `lockEvents` above NavHost.
  Screen-off reuses `LockReason.BACKGROUND_TIMEOUT` (KDoc records the naming caveat).
- This SUPERSEDES the §1.6 claim that `loadEntries` is the only `session.onUnlocked` caller:
  `unlockWithKey` and `rekeyAfterPasswordChange` also call it.

### Policy invariants now enforced (do not regress)
- Screen-off lock is EDGE-ONLY: returns immediately unless the session is Unlocked. A Locked or
  Blocked vault gets no notice and no churn.
- Blocked is STICKY via `LoadGate.nextOpenState`; UiState always projects the ACTUAL tracker value.
  `confirmVaultReset`'s direct `VaultOpenTracker.reset()` deliberately bypasses the rule.
- Lock order: session.lock (zeroize) -> tracker NotOpened -> clear decrypted UI state -> emit notice.
- The notice uses a DEDICATED `Channel<LockReason>(BUFFERED)`. Rendezvous would drop `trySend` when
  no collector is suspended. MainScreen's `events` channel is untouched.
- Lock navigation clears the WHOLE back stack: `popUpTo(0) { inclusive = true }`.
- `publishIfStillCurrent` in BOTH load paths, pre-check AND post-join identity re-check.
- `getDecryptedPassword` refuses when the session is not Unlocked AND the vault file exists.
- Receiver registered in onCreate, unregistered in onDestroy. onDestroy MUST NOT lock (rotation).
- CSV import reports success ONLY when `persistEntries` returns true.
- A confirmed reset locks with `PROCESS_START`, never `MANUAL` (see defects below).

### Fixed defects found by MANUAL testing (2026-12-13) — CI could not see any of these
1. Lock navigation used `popUpTo(Screen.Main.route){inclusive=true}`. When that pop did not match,
   the stack became [Main, Splash] and Back revealed an (empty) Main — app functionality reachable
   without authentication. Fixed with `popUpTo(0)`.
2. `CsvImportHost.persistEntries` returned Unit while having five refusal paths that notify an error
   and return; `importCsv` then unconditionally called `notifySuccess`, so a refused import reported
   "N entries imported". Pre-existing, exposed by the new lock. Fixed: returns Boolean, success gated.
3. `confirmVaultReset` locked with `MANUAL`. Because `finishAffinity` does not kill the process, that
   reason survived; once the first CSV import created the vault file, all three LoadGate terms were
   false, so `loadEntries` refused FOREVER in that process — "N imported" with an empty list, and
   every later write blocked until the process died. Fresh installs were unaffected (PROCESS_START).
   Fixed: reset locks with `PROCESS_START`, the genuine first-use condition, already pinned by
   `LoadGateTest.allowedOnColdStart`. Discriminator: force-stopping after Reset made it work.

### Deferred backlog (not fixed)
- Auto-retry a CSV import after re-authentication: the refusal is correct, but the user's intent is
  lost and the message does not say to re-run it.
- The Main FAB stays tappable under a snackbar (an accidental tap opened the entry screen).
- Splash in landscape: the fixed 300.dp logo pushes the login button off-screen; no scroll.
- After `finishAffinity` the process may survive, so the session key can linger until relaunch or
  process death.
- Background-only lock, foreground inactivity timer, configurable timeout UI, and
  `UnlockMethod.CONVENIENCE` remain deferred.
- The splash password field uses `remember`, not `rememberSaveable`, so it clears on rotation.
  CORRECT BY DESIGN — retaining it would write a plaintext password into saved state. Do NOT fix.

### Manual checks done on device
- Commit 2: install -> first-launch splash; CSV import / new entry / change password, each followed by
  exit -> relaunch -> edit; corrupt vault -> recovery -> Exit -> recovery -> Reset -> first launch.
- Commit 3: correct password opens Main; wrong password keeps the error; change password then edit;
  corrupt vault -> recovery -> Reset; rotation during the check then re-enter and log in.
- Commit 4: screen off -> on -> splash -> Back exits via the double-back toast (never Main); rotation,
  notification shade, app switch with screen on, and long CSV-picker dwell all do NOT lock; screen-off
  while backgrounded locks and re-auth restores; normal CSV import imports and reports success;
  import after a lock shows ONLY the refusal; corrupt vault -> recovery -> Exit -> Reset -> first launch.
- Post-reset fix: Reset -> relaunch -> set password -> first CSV import shows entries immediately ->
  second CSV import succeeds and appends; screen-off lock and fresh-install import still behave.
- NOT explicitly exercised: screen-off while on the recovery screen. Protected by construction
  (edge-only lock, plus the splash probe re-blocking a corrupt vault) and the JVM precedence tests.
- Automated: 94 JVM, 36/36 device.

### Process lessons
- **The Publish button snapshots the DIRTY WORKING TREE.** It does not use Coder's shell git, which
  has no remote and no credentials. Instruct Coder NOT to commit. If it commits, the tree is clean and
  the button goes inactive — that is what stranded commit 3. A grayed-out button after a read-only
  Phase 0 is correct; after an implementation phase it means the tree is clean.
- **`finishAffinity` does not kill the process.** Process-wide session state survives — both the key
  and `lastLockReason`. Two separate issues came from assuming otherwise.
- Manual device testing found three defects that CI and the full automated suite could not see.
  Always run the manual matrix before pushing.
- One phase per chat; long Coder chats degrade into invented APIs and call sites.
- CI runs JVM only and never compiles androidTest — always run
  `.\gradlew.bat :app:connectedDebugAndroidTest` locally before pushing.
- CI "could not resolve plugin artifact" with unchanged build config is transient: RE-RUN the job.
- IDE GitHub OAuth can fail while GitHub is fine; terminal push uses Git Credential Manager. Minimal
  classic PAT scope for this public repo is `public_repo` (+ `workflow` only if editing CI files).

## 9. Remove the reversible master password — COMPLETE through C6a (C6b deferred)

### What changed and why
The app used to keep a RECOVERABLE copy of the master password (Keystore-GCM in SharedPreferences,
key NOT auth-bound), which let it re-derive the vault key without asking the user. That copy is GONE.
The vault key can now only come from a typed password verified against a ONE-WAY record, and every
write goes through the session key. Android only; container format and KDF FROZEN; the separate
Windows app and its vault are untouched.

### Invariants (do not regress)
- The verifier record owns ONE salt. check = HMAC-SHA256(signKey, INFO) with INFO =
  "mk2-verifier-check-v1". Hex fields in SharedPreferences "master_verifier_prefs"
  (verifier_salt / verifier_check). One-way; guessing costs the same 2x100k PBKDF2 as attacking the
  vault token. The encryption half never leaves the KDF.
- KEY LAYOUT: combinedKey is 32 bytes; encKey = [0,16), signKey = [16,32). An earlier report claimed
  64 bytes — it was wrong. The verifier HMAC uses [16,32).
- SETUP CREATES AN EMPTY VAULT with record.salt, so container.salt == record.salt for the install's
  lifetime. ANTI-LOCKOUT INVARIANT: a verifier derived from one salt must never meet a vault written
  with another.
- Splash: verifier present -> verifier path; absent -> VaultUnopenable (recovery). Blank submit ->
  WrongPassword before any crypto. At most ONE derivation and ONE probe per attempt. Wrong password
  and unopenable vault stay distinguishable.
- withSessionKey is NON-SUSPEND and its block MUST NOT suspend: SecretKeyHolder.withKey is
  @Synchronized, so suspending inside it holds the monitor across a suspension and blocks the lock
  path. Put withContext(Dispatchers.IO) OUTSIDE withSessionKey.
- A refusal (no key / locked) must never write, publish entries, or mark the vault blocked, and must
  clear isLoading so the UI cannot hang.
- changePassword: verify old against the record; derive the new key with the SAME salt; re-encrypt;
  READ BACK under the new key; write the verifier LAST; any failure in write/read-back/verifier
  restores the vault with the still-live old key; if the rollback fails, markVaultBlocked(OPEN_FAILED).
- CSV import reports success ONLY when persistEntries returns true.
- LocalVaultReset has THREE steps: vault file, install marker, verifier record. Each fails closed.
- All session-policy invariants in §8 still hold.

### Landed
- C1 (additive, nothing wired): MasterPasswordVerifier (Record, hex codec, prefs, createAndDerive,
  deriveAndCheck, replaceForPassword); CryptoService.deriveKeyForSalt; SecureStorage
  .createEncryptedWithKey + readContainer null guard; LocalVaultReset verifier step.
- C2: verifier splash path (classifyVerifierSplash / classifyVerifierOutcome /
  deriveAndVerifyWithVerifier); SplashScreen verifier-or-legacy; setup TRANSITIONAL DUAL WRITE,
  empty vault with record.salt, key adopted via AppNavHost.
- C3: all writers to the session key. MainViewModel.withSessionKey added; saveAndPersist's password
  fallback deleted; EntryViewModel.saveEntry lost its password parameter; EntryScreen call site
  updated; CsvImportHost.persistEntries key-based. Both direct Base64 salt decodes removed.
- C4: changePassword on the verifier with restore-on-failure; stored password no longer updated.
- C5: CUT the legacy read path — SplashScreen verifier-only; MainViewModel's stored-password load
  branch and getDecryptedPassword deleted; setup stopped storing the password.
- C6a: SecurePasswordStorage.kt DELETED (266 lines); LocalVaultReset Step.STORED_PASSWORD and its
  step removed; PasswordRepository's field and isPasswordSet removed; ChangePasswordScreen's dead
  SecurePasswordStorage import removed. Also gone: raw-IV logging and the app's last runBlocking.

### Fixed defects (found by manual testing or CI — never by a design report)
1. C2: changePassword re-encrypted under the new password but never updated the verifier, so after a
   change NEITHER password worked at splash (new -> check mismatch; old -> check matched, probe
   failed -> recovery). Fixed with replaceForPassword after the vault re-encrypt.
2. C2: setup registered the key for zeroization AFTER markAppInitialized, which can throw, leaving a
   live key unwinding. Fixed by moving pendingKey = derivedKey above the marker write.
3. C3: saveAndReload (suspend) was placed INSIDE the non-suspend withSessionKey block -> compile
   error. Fixed by returning the updated list from the block and publishing outside it.
4. C3: the withContext(Dispatchers.IO) wrappers were dropped along with the password fetch, moving
   all vault I/O onto the main thread. Fixed by wrapping withSessionKey from outside.
5. C4: a read-back failure after a successful re-encrypt returned false WITHOUT rolling back, leaving
   vault=new / verifier=old. File.writeText is non-atomic, so a partial write is the likeliest trigger
   — and rollback would repair it. Fixed: any failure in write/read-back/verifier rolls back.

### Accepted consequences (NOT bugs)
- Empty-state pictogram gone: setup yields NormalUse instead of NoDataYet, and MainScreen draws the
  illustration only for NoDataYet. Deferred UI item.
- Setup/splash password fields clear on rotation: remember, not rememberSaveable. CORRECT BY DESIGN.
- changePassword has a millisecond crash-between-writes window (vault new, record old) -> recovery.
  Accepted; two-phase commit explicitly out of scope.
- An install with NO verifier record cannot unlock or change its password; it lands on recovery and
  only a confirmed Reset returns it to first use. Intended.
- Reset no longer clears secure_password_prefs. Verified empty (<map />) before C6a; nothing creates
  it again.
- File.writeText is non-atomic (pre-existing). Deferred.
- unlockWithKey performs NO verification; callers must hand it only verified keys.
- A legacy install with a marker but no vault (NoDataYet) gets no key at splash, so its first entry
  save refuses. Unreachable on the target install; gone after any Reset.

### C6b — HOUSEKEEPING, NOT DONE (executable spec)
A sandbox attempt corrupted SecureStorage.kt with a brace-matching script and was abandoned; the
local repo was never affected. Do these deletions in the IDE, NOT with a script.

Dead symbols to delete:
- ui/splash/SplashAuth.kt: classifySplash, classifySplashOutcome, deriveAndVerify, private probeVault,
  private constantTimeCompare, SplashResult.NoVault, SplashOutcome.NoVault. The CryptoService import
  becomes unused. KEEP the three other SplashResult objects, the plain-class Unlocked, the two other
  SplashOutcome objects, classifyVerifierSplash, classifyVerifierOutcome, deriveAndVerifyWithVerifier.
- ui/splash/SplashScreen.kt: the `SplashOutcome.NoVault -> onAuthenticated(null)` arm (unreachable).
  The `when` is a statement, so it stays valid without it.
- data/storage/SecureStorage.kt: saveEncrypted — the 13-line block that reads the container, calls
  CryptoService.saltOf and delegates to saveEncryptedWithSalt. KEEP saveEncryptedWithSalt.
- ui/main/MainViewModel.kt: COMMENT ONLY. The init{} note still explains a historical
  decryptPassword() failure mode. Rewrite: loadEntries() is not eager because splash must adopt the
  session key first, and the no-key path clears isLoading so the UI cannot hang.
- ui/settings/ChangePasswordScreen.kt: seven verified-unused imports — Base64, KeyGenParameterSpec,
  Cipher, GCMParameterSpec, KeyProperties, SecretKey, Build. KEEP Log (used).

Tests to delete: SplashDecisionTest.kt (11), SplashOutcomeTest.kt (6), and
SplashDeriveVerifyDeviceTest.kt (11) — the last calls deriveAndVerify 11x and references
SplashOutcome.NoVault, so it CANNOT survive the deletion. Do NOT touch VerifierSplashDecisionTest (6).

TWO TRAPS — do not rediscover these:
1. CryptoDeviceVectorsTest.containerJsonRoundTripsThroughSecureStorageAndKeItsSalt depends on
   saveEncrypted's SALT-PRESERVING behaviour. Passing CryptoService.saltOf(the same container) makes
   the assertion TAUTOLOGICAL. Correct migration — re-save through the writer that reads the salt
   internally:
   val c = SecureStorage.readContainer(path)
   val key = CryptoService.deriveKeyForContainer(
   CryptoService.EncryptedContainer(c.salt, c.encrypted_data), password)
   SecureStorage.saveEncryptedWithKey(entries, key, path)
   key.fill(0)
   Keep BOTH assertions: salt field still equals the frozen goldenSaltB64, and entries round-trip.
2. VaultWriteGuardDeviceTest.blockedRefuses_saveEncrypted_delegation would duplicate test #1 if
   swapped to saveEncryptedWithSalt. Retarget at saveEncryptedWithKey and rename to
   blockedRefuses_saveEncryptedWithKey; same assertions (VaultWriteRefusedException + byte-identical
   file). The guard runs before the blank-salt IllegalStateException, so refusal still fires first.

REPLACEMENT coverage — the verifier path currently has NO end-to-end real-crypto test.
NEW app/src/androidTest/.../ui/splash/VerifierDeriveDeviceTest.kt, four tests. Build the fixture the
way setup does, so the salts are unified:
val (record, key) = verifier.createAndDerive(PW)!!
SecureStorage.createEncryptedWithKey(entries, key, tempPath, record.salt)
key.fill(0)
1. correct password + vault -> Unlocked; loadEncryptedWithKey(tempPath, outcome.key) returns the
   entries; zeroize outcome.key
2. wrong password -> WrongPassword
3. correct password, NO vault -> Unlocked with a non-null key; zeroize it
4. corrupt vault + correct password -> VaultUnopenable
   Hygiene: temp file in cacheDir; VaultOpenTracker.reset() in @Before AND @After; verifier.clear() in a
   finally; ASCII passwords; every returned key zeroized; never filesDir/passwords.enc or
   VaultSessionProvider.

Comment-only fixes: five androidTest KDocs still name the deleted SecurePasswordStorage —
SetupSaltUnification:23, CreateEncryptedWithKey:20, MasterPasswordVerifier:18, RekeyInvariant:24,
SessionKeyLoad:30.

Counts after C6b: JVM 89 (106-11-6), device 38 (45-11+4).
Suggested split: (1) production deletions + JVM test deletions + the two fixture migrations;
(2) the new VerifierDeriveDeviceTest + the five KDoc fixes. Each step compiles and tests.

### Manual checks done on device
- C2: fresh setup, CSV import, change password + immediate edit, corrupted vault, rotation. Screen-off
  re-auth FAILED -> defect 1.
- C3: full matrix clean after the two fixes.
- C4: change -> immediate edit / screen-off re-auth with NEW / relaunch with NEW; OLD -> "wrong
  password"; change twice; WRONG old password left the vault BYTE-IDENTICAL (sha256 verified); CSV
  import after a change; change on a fresh empty vault; corrupted vault -> recovery -> Reset.
- C5: existing install unlocks; fresh setup creates no secure_password_prefs; Reset on an install
  that never stored a password succeeds; rest of the matrix clean.
- C6a: fresh setup -> Reset -> setup leaves ONLY master_verifier_prefs.xml; full matrix clean.
- Automated at C6a: 106 JVM, 45 device.

### Process lessons (this arc)
- Per-commit "fresh / legacy functional" columns are NOT enough. Also ask: does every state-changing
  operation keep ALL artifacts consistent AT THIS COMMIT? Defect 1 was a cross-commit interaction.
- A caller audit must cover androidTest too, not just main and JVM tests. Two misses: EntryScreen
  (C3 plan) and SplashDeriveVerifyDeviceTest (C6b plan).
- Coder's fact-finding is unreliable. It fabricated file contents (AppInitializer "178 lines /
  klyuchik_initialized", LocalVaultReset "85 lines / reordered reset") contradicting both the real
  files and its own earlier reads, and contradicted itself on MainViewModel:394. Verify against real
  files; supply exact code rather than asking it to discover facts.
- Do NOT let Coder do bulk deletions with scripts — it truncated SecureStorage.kt. Delete in the IDE.
- The sandbox is separate from the local repo. A corrupted sandbox tree costs nothing if unpublished.
- Every real defect in this arc was found by manual device testing; CI found one (the suspend call).
- git fetch does not change the working tree. After Publish, merge-and-push is often a zero-object
  push ("Total 0") — the ref-update line is the proof of success.
- Test expectations can be wrong: "no secure_password_prefs.xml" was too strict, because
  clear().commit() creates an empty file. Assert on CONTENTS, not existence.

### Counts
106 JVM, 45 device.