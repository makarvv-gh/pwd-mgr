# Agent Handoff — pwd-mgr (Android)

- Repo: `C:\Users\vvmak\AndroidStudioProjects\MyKlyuchik2`, branch `extended_ver5`.
- State as of 2026-12-13: Step 3b-3 + backup hardening + rekey hotfix + session policy commits 1-3
  merged into `extended_ver5`. Verify CI is green on the tip before new work (`git log --oneline -1`).
- Tests: **89 JVM + 36 device**, green at merge. CI (`.github/workflows/ci.yml`) runs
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
- Totals: **89 JVM + 36 device** (green at 3b-3 merge). JVM may assert only refusal/decision paths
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
Session policy **commit 4** (screen-off lock, navigation, triggers). See §8 "Remaining work" for the
full must-include list. Do not start unrelated work.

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

## 8. Session policy — in progress (commits 1-3 landed)

### Landed
- Commit 1 (`b0a5277`): `session/LoadGate.kt` — pure, no Android, no I/O:
  `mayAttemptLoad(state, lastLockReason, vaultFileExists) =
   state is Unlocked || lastLockReason == PROCESS_START || !vaultFileExists`.
  Wired as the FIRST statement of `loadEntries()`, BEFORE `viewModelScope.launch`, so a refusal
  is silent: no isLoading, no event, no tracker write. `LoadGateTest` = 6 JVM tests.
- Commit 2 (`6a4bed6`): session-key load path + sole unlock entry point.
  `loadEntries()` order is now: gate -> launch -> isLoading -> absent-file early return ->
  SESSION-KEY BRANCH (when Unlocked) -> unchanged stored-password path.
  Session-key branch rules: `IllegalStateException` converts to the file-private
  `SessionLockedException` ONLY when `key.isClosed` (otherwise rethrown, so real errors still
  fail closed); the `=== sessionState` identity re-check guards BOTH `setVaultOpenState(Opened)`
  AND `publishEntries`; isLoading is cleared on every non-publishing exit; genuine open failures
  still map to `blockVault(OPEN_FAILED)`.
  `fun unlockWithKey(key, method): Boolean` — Blocked -> zeroize + false; otherwise
  `session.onUnlocked` then `setVaultOpenState(Opened)` then clear error. No I/O, no suspension.
  CURRENTLY UNUSED: commit 3 wires it. `SessionKeyLoadDeviceTest` = 4 device tests.
- Commit 3 ("Session policy commit 3: splash key handoff"): `SplashOutcome` added — `Unlocked` is a
  PLAIN class carrying the live key with a secret-free toString and identity equality; the other
  three are data objects. `classifySplashOutcome` wraps the UNCHANGED `classifySplash` through a
  capturing probe, so row order and probe counts are preserved and `SplashDecisionTest` is
  untouched. `deriveAndVerify` now returns `SplashOutcome`; `probeVault` returns `ByteArray?` and
  zeroizes only when the key was NOT handed over. `SplashScreen.onAuthenticated` is
  `(ByteArray?) -> Unit`, and the key is captured INSIDE the IO block with a try/finally so a
  cancellation on resume still zeroizes it. AppNavHost hands a non-null key to
  `mainViewModel.unlockWithKey(key, MASTER_PASSWORD)` (adopts or zeroizes) before navigating.
  NET EFFECT: startup derives ONCE; Main's `loadEntries` uses the session key. `unlockWithKey` is
  now actually used. Tests: `SplashOutcomeTest` (6 JVM); `SplashDeriveVerifyDeviceTest` retyped to
  SplashOutcome + 1 new test (11 device). 
- This SUPERSEDES the §1.6 claim that `loadEntries` is the only `session.onUnlocked` caller:
  `unlockWithKey` and `rekeyAfterPasswordChange` also call it.

### Fixed decisions (do not re-litigate)
- v1 locks on ACTION_SCREEN_OFF ONLY, IMMEDIATELY. Background-only locking and any grace period
  are deferred. No grace constant, no timestamp math.
- Reuse `VaultOpenState.NotOpened` + session Locked as "needs re-auth"; write-guard truth table
  unchanged. Reuse the existing splash route; no new route, no new strings.
- Lock -> navigation via an OBSERVED EVENT (Channel) collected in AppNavHost. Never store a
  NavController or nav lambda on the process-wide singleton ViewModel.
- Total key ownership: every key array is ADOPTED by `session.onUnlocked` or ZEROIZED — never
  both, never neither. `withKey` passes the LIVE array; `close()` zeroizes it.
- `classifySplash` row order and probe counts (0 rows 1-3, exactly 1 rows 4-5) preserved; the 11
  `SplashDecisionTest` cases keep their meaning.

### Remaining work
- Commit 4 (the last one) MUST include all of: `lockVaultForScreenOff` (reuse
  `LockReason.BACKGROUND_TIMEOUT`, KDoc the naming caveat); the Blocked-precedence guard in
  `setVaultOpenState` (must not break `confirmVaultReset`'s direct `VaultOpenTracker.reset()`);
  `Channel<LockReason>` + AppNavHost collection navigating with
  `popUpTo(Screen.Main.route){inclusive=true}`; MainActivity's ACTION_SCREEN_OFF receiver registered
  in onCreate / unregistered in onDestroy (NOT onResume/onPause, and never lock in onDestroy —
  rotation); D8 `getDecryptedPassword` refusal when the session is Locked AND the file exists;
  and the PUBLISH-RACE guard — `publishEntries` joins, so re-check session identity AFTER
  publishing and clear if a lock landed meanwhile.

### Known limitations (recorded, not fixed)
- After `finishAffinity` the receiver is unregistered while the process may survive, so the key can
  linger until relaunch or process death.
- Background-only lock, foreground inactivity timer, configurable timeout UI, and
  `UnlockMethod.CONVENIENCE` are all deferred.
- Splash in landscape: the fixed 300.dp logo pushes the login button off-screen and the Column does
  not scroll. Pre-existing UI bug, deferred.
- The splash password field uses `remember`, not `rememberSaveable`, so it clears on rotation.
  This is CORRECT BY DESIGN: retaining it would write a plaintext password into the saved-state
  bundle, which the secrets rule forbids. Do NOT "fix" this.

### Manual checks done on device
- Commit 2 (2026-12-13): install -> first-launch splash; CSV import -> exit -> relaunch -> edit;
  new entry -> exit -> relaunch -> edit; change password -> exit -> relaunch -> edit; corrupt vault
  via run-as -> recovery -> Exit -> recovery again -> Reset -> first-launch splash.
- Commit 3 (2026-12-13): correct password opens Main with entries; wrong password stays with the
  error; change password then edit an entry; corrupt vault -> recovery -> Exit -> recovery -> Reset
  -> first-time launch; rotation during the password check then re-enter and log in (password field
  clears by design; landscape button placement is the deferred UI bug above).
- Automated at commit 3: 89 JVM, 36/36 device.

### Process lessons
- **"Publish to GitHub" must be clicked in Coder.** Text in its reply is NOT a push. A grayed-out
  button is correct for Phase 0 (no files changed) but means unpublished work otherwise.
- One phase per chat; long Coder chats degrade into invented APIs and call sites.
- CI runs JVM only. It never compiles androidTest — always run
  `.\gradlew.bat :app:connectedDebugAndroidTest` locally before pushing.
- CI "could not resolve plugin artifact" with unchanged build config is transient: RE-RUN the
  job. Never edit the plugin version to chase it.
- IDE GitHub OAuth can fail while GitHub itself is fine. Terminal `git push` uses Git Credential
  Manager — a separate auth path. Minimal classic PAT scope for this public repo is `public_repo`
  (add `workflow` only if a step edits `.github/workflows/`). If push keeps failing, remove the
  cached `git:https://github.com` entry in Windows Credential Manager and retry.
- When Coder cannot push (its sandbox may have no remote and no credentials), apply the prompt's
  exact code locally and let CI verify. Do not wait on the agent.