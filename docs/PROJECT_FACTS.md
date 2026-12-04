# PROJECT_FACTS — MyKlyuchik2 security audit

Read-only audit of the `app` module as of the current working tree.
Every claim cites `path:LINE`. Anything I could not verify from source is marked `UNKNOWN`
with a note on how to verify it.

Legend for evidence: all paths are relative to `app/src/main/java/com/example/myklyuchik2/`
unless the path already starts with `app/`, `gradle/` or `docs/`.

---

## 0. Short answer to the thing that matters most

**Does the user have to prove anything today before the vault is decrypted? No.**

The master password is stored (encrypted) on the device under an AndroidKeyStore key that is
**not** bound to any user authentication, so the app can read the master password at any moment
it is running — with no biometric, PIN or system-credential prompt. The splash password field is
a UI gate, not a cryptographic one: it compares the typed string against a value the app has
already decrypted.

- `data/storage/SecurePasswordStorage.kt:87` — `.setUserAuthenticationRequired(false)`
- `data/storage/SecurePasswordStorage.kt:165-197` — `decryptPassword()` reads the Keystore key and decrypts with no auth step
- `ui/main/MainViewModel.kt:88-96` — `loadEntries()` decrypts the vault using that password, no user input
- `ui/splash/SplashScreen.kt:126-135` — the "login" is `if (password == decryptedPassword)`

---

## 1. MASTER PASSWORD PERSISTENCE

### 1.1 What exactly is stored

The **raw master password string itself** (UTF-8 bytes), AES-encrypted. It is *not* a hash and
*not* the PBKDF2 key.

- `data/storage/SecurePasswordStorage.kt:133-163` — `encryptAndStorePassword(password: String)`
- `data/storage/SecurePasswordStorage.kt:150` — `val encryptedBytes = cipher.doFinal(password.toByteArray())`
- `data/storage/SecurePasswordStorage.kt:57-59` — `initializeWithPassword()` is just a synonym for `encryptAndStorePassword()`, used by first-time setup

`PasswordRepository` does not store anything itself; it delegates:

- `data/repository/PasswordRepository.kt:36` — `private val securePasswordStorage = SecurePasswordStorage.getInstance(context)`
- `data/repository/PasswordRepository.kt:38-40` — `getCurrentPassword()` = `securePasswordStorage.decryptPassword()`
- `data/repository/PasswordRepository.kt:42` — `isPasswordSet()` = `securePasswordStorage.isPasswordSet()`

`SecureStorage` does **not** touch the master password at all. It receives it as a `String`
parameter and uses it only for PBKDF2 on the vault file:

- `data/storage/SecureStorage.kt:56-66` — `saveEncryptedWithSalt(entries, masterPassword, outputFile, salt)`
- `data/storage/SecureStorage.kt:82-112` — `loadEncrypted(inputFile, masterPassword)`

### 1.2 Where

Plain `SharedPreferences`, **not** `EncryptedSharedPreferences`:

- `data/storage/SecurePasswordStorage.kt:24` — `private const val SHARED_PREFS_NAME = "secure_password_prefs"`
- `data/storage/SecurePasswordStorage.kt:29` — `context.getSharedPreferences(SHARED_PREFS_NAME, Context.MODE_PRIVATE)`
- `data/storage/SecurePasswordStorage.kt:25-26` — keys `"encrypted_password"` and `"password_iv"`
- `data/storage/SecurePasswordStorage.kt:10-11` — the `EncryptedSharedPreferences` / `MasterKeys` imports are **commented out**
- `data/storage/SecurePasswordStorage.kt:152-155` — the two values written: Base64 IV and Base64 ciphertext
- `data/storage/SecurePasswordStorage.kt:227-229` — `isPasswordSet()` = `sharedPreferences.contains(PASSWORD_KEY)`

File location: `data/data/com.example.myklyuchik2/shared_prefs/secure_password_prefs.xml`
(standard path for `MODE_PRIVATE` prefs; the exact filename is derived by the framework from
the prefs name at `:24`).

The *vault* file is elsewhere: `app/build.gradle`-independent, plain file IO.

- `ui/main/MainViewModel.kt:59-61` — `File(context.filesDir, "passwords.enc")`
- `data/storage/SecureStorage.kt:65` — `File(outputFile).writeText(gson.toJson(container))`

### 1.3 Encrypted with what

AES-256-GCM under a key that lives in `AndroidKeyStore`, created on demand:

- `data/storage/SecurePasswordStorage.kt:78-88` — the exact spec:

```kotlin
val keyGenSpec = KeyGenParameterSpec.Builder(
    KEY_ALIAS,
    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
)
    .setKeySize(256)
    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
    .setKeyValidityStart(null) // Remove validity start
    .setKeyValidityEnd(null)   // Remove validity end
    .setUserAuthenticationRequired(false)
    .build()
```

- `data/storage/SecurePasswordStorage.kt:23` — `KEY_ALIAS = "master_password_key"`
- `data/storage/SecurePasswordStorage.kt:90-96` — `KeyGenerator.getInstance(KEY_ALGORITHM_AES, "AndroidKeyStore")`
- `data/storage/SecurePasswordStorage.kt:147-150` — `Cipher.getInstance("AES/GCM/NoPadding")`, encrypt
- `data/storage/SecurePasswordStorage.kt:175-195` — same cipher with `GCMParameterSpec(128, iv)` to decrypt

Note the comment at `data/storage/SecurePasswordStorage.kt:63-67` explicitly documents the
intent: the key is deliberately **not** auth-bound so it can be created on PIN-only devices.

### 1.4 Is user authentication required to read it?

**No.** `setUserAuthenticationRequired(false)` (`:87`) and no `setUserAuthenticationParameters(...)`,
no `setInvalidatedByBiometricEnrollment(...)`, no `KeyguardManager` gate around decryption.

The `KeyguardManager` usage that does exist only checks whether the device *has* a lock screen,
and only during first-time setup:

- `utils/SecureLockChecker.kt:25-37` — `isSecureLockEnabled()` wraps `keyguardManager.isDeviceSecure`
- `MainActivity.kt:69-78` — that check only chooses `FirstTimeSetup` vs `SecureLockRequired`
- `utils/SecureLockChecker.kt:32-33` — the comment says "minSdk is 26", but `app/build.gradle:12` says `minSdk 28` (stale comment, no functional impact)

The exception handlers that *imply* auth binding can never fire today:

- `data/storage/SecurePasswordStorage.kt:210-217` — catches `UserNotAuthenticatedException` with the comment "Biometric not authenticated yet"
- `data/storage/SecurePasswordStorage.kt:200-208` — catches `KeyPermanentlyInvalidatedException`

Both are unreachable in practice, because the key is not created with
`setUserAuthenticationRequired(true)` and is therefore never invalidated by lock-credential or
biometric-enrolment changes.

### 1.5 Full normal-launch trace (state: vault file exists)

1. `MainActivity.kt:39-40` — `onCreate` → `super.onCreate`
2. `MainActivity.kt:61` — `val dataState = AppInitializer.determineDataState(this)`
3. `utils/AppInitializer.kt:21-65` — stats `noBackupFilesDir/1st_install_marker` and `filesDir/passwords.enc` (`:13-14`, `:22-23`)
4. `MainActivity.kt:77` — `DataState.NormalUse, DataState.NoDataYet -> LaunchDestination.Splash`
5. `MainActivity.kt:80-95` — `setContent { ... AppNavHost(launchDestination = ...) }`
6. `ui/navigation/AppNavHost.kt:65` + `:120` — `startDestination = "splash"`
7. `ui/navigation/AppNavHost.kt:123-129` — `SplashScreen(onAuthenticated = navigate("main") popUpTo splash inclusive)`
8. `ui/splash/SplashScreen.kt:34` — local `remember { mutableStateOf("") }` holds the typed password
9. `ui/splash/SplashScreen.kt:110-137` — `launchAndAuthenticate(...)`
10. `ui/splash/SplashScreen.kt:127` — `val decryptedPassword = storage.decryptPassword()` ← **the app decrypts the stored master password with no user auth**
11. `ui/splash/SplashScreen.kt:131` — `if (password == decryptedPassword) onAuthenticated()`
12. `ui/main/MainScreen.kt:136-161` — `LaunchedEffect` → `viewModel.loadEntries()` (`:147` or `:157`)
13. `ui/main/MainViewModel.kt:88-96` — `storage.decryptPassword()` again, then `SecureStorage.loadEncrypted(dataPath, decryptedPassword)`
14. `data/storage/SecureStorage.kt:95-98` — `CryptoService.decrypt(container, masterPassword)`
15. `data/encryption/CryptoService.kt:120-176` — PBKDF2 (100 000 iters) → HMAC verify → AES-CBC decrypt
16. `ui/main/MainViewModel.kt:157-169` — `publishEntries()` → `UiState.allEntries`

**Conclusion (plain language):** step 10 already had the vault key material before the user typed
anything. Step 11 compares two strings. Nothing in steps 12-15 re-checks who is holding the
phone. If the process can run, it can open the vault.

---

## 2. DERIVED KEY (PBKDF2 output)

- Algorithm/params: `data/encryption/CryptoService.kt:17` `ITERATIONS = 100_000`,
  `:18` `KEY_LENGTH_BYTES = 32`, `:19` `SALT_SIZE_BYTES = 16`, `:54`
  `SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")`
- Derivation: `data/encryption/CryptoService.kt:39-70` — `deriveKeyBytes(password: String, salt: ByteArray): ByteArray`
- It performs **two** PBKDF2 runs: one with the file salt (`:40-45`), one with a **hard-coded
  salt** `"HMAC_KEY_SALT_0123456789"` (`:47-52`), then XOR-combines them into a 32-byte array
  (`:65-69`)
- Split into an AES key and an HMAC key: `:74-78` (encrypt) and `:152-154` (decrypt).
  Comment at `:18` says "16 for AES + 16 for HMAC" → effectively **AES-128-CBC + HMAC-SHA256**,
  despite the 256-bit size requested from PBKDF2.

**Held in what type / for how long:** local `ByteArray` variables only, alive for the duration of
the call:

- `data/encryption/CryptoService.kt:74` — `val fullKey = deriveKeyBytes(password, salt)`
- `data/encryption/CryptoService.kt:77-78` — `encryptKey`, `signKey` locals
- `data/encryption/CryptoService.kt:152-154` — same on the decrypt path

They are **never** written to a field, never cached, and **never zeroized** (no `Arrays.fill(...)`
anywhere in the module). The password to derive them from is a plain `String`
(`:40`, `:41`, `:48`), which cannot be wiped.

**Recomputed every launch?** Yes — the derived key is recomputed on every read and every write,
because it is only ever a local. A *normal* launch decrypts twice (once in `SplashScreen.kt:127`
for the master password — that path does not use PBKDF2 — and once per `loadEntries()` at
`MainViewModel.kt:96` for the vault, which does). Each vault `loadEncrypted`/`saveEncrypted` costs
2 × 100 000 PBKDF2 iterations.

---

## 3. UNLOCKED STATE

**There is no "unlocked" state variable anywhere in the app.** I searched for
`isUnlocked` / `isLocked` / `lockNow` / `autoLock` / `LOCK_TIMEOUT` — the only hit is the word
"unlocked" inside a comment at `utils/SecureLockChecker.kt:12`.

"Open" is implicit and consists of two independent facts:

1. **Navigation position** — the NavHost is at the `main` destination.
   `ui/navigation/AppNavHost.kt:39` (`object Main : Screen("main")`), `:156` (`composable(Screen.Main.route)`),
   reached only from `:125-128` (splash) and `:133-136` (first-time setup).
2. **`SecurePasswordStorage.decryptPassword()` returning non-null** — e.g. `ui/main/MainViewModel.kt:89`,
   `:140`, `:249`. This is not a stored flag; it is re-evaluated on every call by asking the Keystore.

Consequences:

- It is **not** in a ViewModel, **not** a composable `remember`, **not** a navigation argument,
  **not** `rememberSaveable`, **not** `SavedStateHandle`.
- `MainScreen` never checks it. Its only gate is `LaunchedEffect` calling `loadEntries()`
  (`ui/main/MainScreen.kt:136-161`).
- The typed password lives only in a composable-local `remember` (`ui/splash/SplashScreen.kt:34`) and dies with the composition.

**Rotation:** `MainActivity.onCreate` runs again and recomputes `launchDestination`
(`MainActivity.kt:61-78`), then `rememberNavController()` (`MainActivity.kt:87`) restores the
saved back stack through the NavHost (`AppNavHost.kt:118-122`). Because the graph's
`startDestination` is re-derived but the restored back stack is applied on top, the app very
likely lands back on `main` without asking for the password again — and `MainScreen`'s
`LaunchedEffect` re-decrypts the vault. **That "likely" is framework behaviour I cannot prove
from this source tree; verifying needs a rotation test on a device.** → `UNKNOWN` (needs runtime check).

**Process death:** every "unlock" artefact dies, but nothing at all is required to get it back:
the process-wide singletons are recreated on demand
(`ui/main/MainViewModel.kt:40-50`, `data/storage/SecurePasswordStorage.kt:34-41`,
`data/repository/PasswordRepository.kt:24-33`), and the master password is re-readable from
SharedPreferences (`SecurePasswordStorage.kt:165-197`) the moment the Keystore is available.
Whether the user is dropped straight into `main` or onto `splash` after process death again
depends on the restored nav back stack → `UNKNOWN`.

---

## 4. DECRYPTED RECORDS IN MEMORY

**Owner: `MainViewModel`, a process-wide singleton.**

- `ui/main/MainViewModel.kt:26-29` — `class MainViewModel private constructor(...) : ViewModel()`
- `ui/main/MainViewModel.kt:40-50` — `@Volatile private var instance` + `getInstance(...)`, with a comment at `:32-39` explaining it exists so all screens share one state
- `ui/main/MainViewModel.kt:53-54` — `_uiState = MutableStateFlow(UiState())` / `val uiState: StateFlow<UiState>`
- `ui/main/model/UiState.kt:8-9` — `allEntries: List<PasswordEntry>`, `filteredEntries: List<PasswordEntry>`
- `data/model/PasswordEntry.kt:5-16` — `data class PasswordEntry(... val password: String ...)` — plaintext per-entry password
- `ui/main/MainViewModel.kt:157-169` — `publishEntries()` writes them into `_uiState`

Secondary owners:

- `ui/entry/EntryViewModel.kt:27-47` — `data class EntryFormState` with `password: String` (`:31`), held in `_formState` (`:79-81`)
- `ui/entry/EntryViewModel.kt:124` — `val decryptedPassword = passwordResult.getOrNull()!!` — the master password as a local `String`
- `ui/csvimport/CsvImportHost.kt:184` — `val decryptedPassword = mainViewModel.getDecryptedPassword().getOrThrow()`

**Cached to disk?** No plaintext vault cache is written. The only file written is the encrypted
container (`data/storage/SecureStorage.kt:65`). Two near-misses:

- `data/storage/JsonStorage.kt:12-16` — `saveToJsonFile()` writes **plaintext JSON** of all entries. It is never called; the only reference is an unused import at `ui/main/MainScreen.kt:42`. Latent, not active.
- `ui/main/MainViewModel.kt:63-65` — `tempJsonPath` (`filesDir/temp.json`) is declared and never used anywhere.

**Leaked to logcat** (not disk, but readable): `data/storage/SecureStorage.kt:100` logs the whole
decrypted JSON.

---

## 5. APP DATA STATES

There are **two independent state machines** that are never reconciled.

### A. `DataState` — file-based existence check (4 values)

Declared at `data/storage/SecureStorage.kt:16-42`:

| State | Meaning (per the doc comments) |
|---|---|
| `SpuriousData` (`:21`) | data file exists, marker missing → **file is deleted** |
| `FirstTimeUse` (`:27`) | neither exists |
| `NormalUse` (`:33`) | both exist |
| `NoDataYet` (`:41`) | marker exists, data file missing (master password set, no entries yet) |

Decided in `utils/AppInitializer.kt:21-65`:

- `:13` `installMarkerFileName = "1st_install_marker"`, stored in `context.noBackupFilesDir` (`:22`, `:68`, `:73`, `:81`)
- `:14` `dataFileName = "passwords.enc"`, stored in `context.filesDir` (`:23`)
- `:27-32` `SpuriousData` → calls `SecureStorage.deleteDataFile(...)` **as a side effect of a query function**
- `:48-62` both exist but `hasValidData()` is false → deletes marker **and** data file, returns `FirstTimeUse`
- Consumers: `MainActivity.kt:61,69-78`; `ui/main/MainScreen.kt:130-132, 271`; `ui/entry/EntryViewModel.kt:253-271`; `ui/csvimport/CsvImportHost.kt:186-234`
- `:87-92` — `isDataValid()` is defined but has no call site in the module (dead)

### B. "Master password set" — a boolean in SharedPreferences

`data/storage/SecurePasswordStorage.kt:227-229` — `isPasswordSet()`, surfaced as
`data/repository/PasswordRepository.kt:42`. **No call site exists in the module** — nothing ever
asks whether a master password has been configured.

**Where the launch decision is made:** only machine A, at `MainActivity.kt:69-78`, plus the
system-lock-screen check for the two first-use states (`:71-75`).

The practical implication: if `passwords.enc` + `1st_install_marker` exist but the SharedPreferences
are gone (or the KeyStore key is gone after a backup restore — the Keystore is never backed up),
`determineDataState()` returns `NormalUse`, the app opens `Splash`, and every
`decryptPassword()` call returns `null` — with no dedicated UI path for that condition.

---

## 6. HOST ACTIVITY

`MainActivity.kt:24`:

```kotlin
class MainActivity : FragmentActivity() {
```

Package `com.example.myklyuchik2` (`MainActivity.kt:1`). It extends `FragmentActivity`, not
`ComponentActivity` — chosen for `androidx.biometric` (explained at `AppNavHost.kt:83-101`).
Registered in `app/src/main/AndroidManifest.xml:14-24` with `android:exported="true"` (`:16`) and
`MAIN`/`LAUNCHER` (`:20-22`). No `FLAG_SECURE`, no `onPause`/`onStop` override (`MainActivity.kt`
has only `onActivityResult` `:27-38` and `onCreate` `:39-102`).

---

## 7. NAVIGATION

Routes, `ui/navigation/AppNavHost.kt:35-45`:

```kotlin
sealed class Screen(val route: String) {
	object Splash : Screen("splash")
	object FirstTimeSetup : Screen("first_time")
	object SecureLockRequired : Screen("secure_lock_required")
	object Main : Screen("main")
	object Settings : Screen("settings")
	object Entry : Screen("entry/{entryId}?mode={mode}")
}
```

Start destination, `ui/navigation/AppNavHost.kt:51-55` and `:65`:

```kotlin
enum class LaunchDestination(val route: String) {
	Splash(Screen.Splash.route),
	FirstTimeSetup(Screen.FirstTimeSetup.route),
	SecureLockRequired(Screen.SecureLockRequired.route)
}
...
val startDestination = launchDestination.route
```

Wiring:

- `MainActivity.kt:69-78` — the `when (dataState)` that picks the destination
- `AppNavHost.kt:118-122` — `NavHost(navController, startDestination, modifier)`
- `AppNavHost.kt:123-129` — `"splash"` → on success `navigate("main") { popUpTo("splash") { inclusive = true } }`
- `AppNavHost.kt:131-137` — `"first_time"` → `FirstTimeSetupScreen` → `navigate("main") { popUpTo("first_time") { inclusive = true } }`
- `AppNavHost.kt:139-151` — `"secure_lock_required"` → `onExit = activity.finishAffinity()`, `onSecureLockEnabled` → `"first_time"`
- `AppNavHost.kt:152-154` — `composable("error")` (literal string, and no call site navigates to it — dead route)
- `AppNavHost.kt:156-172` — `"main"`
- `AppNavHost.kt:173-184` — `"settings"`; `:181` and `:186` — `"change-password"` is a raw string route, not declared in `Screen` (inconsistency)
- `AppNavHost.kt:194-220` — `entry/{entryId}?mode={mode}` with defaults `"new"` / `EntryMode.CREATE` (`:197-198`), parsed at `:201-204`

---

## 8. DEPENDENCY INJECTION

**None.** No Hilt, Koin or Dagger: a search for `hilt|Hilt|koin|Koin|dagger|Dagger` across
`*.kt`, `*.gradle` and `*.toml` returns zero matches, and `app/build.gradle:37-68` lists no DI
library.

Objects are constructed manually, mostly as eager/lazy process singletons:

- `ui/main/MainViewModel.kt:40-50` — `@Volatile instance` + `getInstance()`, double-checked locking
- `data/storage/SecurePasswordStorage.kt:34-41` — same pattern
- `data/repository/PasswordRepository.kt:24-33` — same pattern (note: it extends `ViewModel` at `:21` but is created via `PasswordRepository.getInstance(context, mainViewModel)` at `ui/settings/ChangePasswordScreen.kt:58`, i.e. by hand, outside any `ViewModelStore`)
- `data/storage/SecureStorage.kt:47` — `object SecureStorage` (Kotlin object)
- `data/encryption/CryptoService.kt:15` — `object CryptoService`
- `utils/AppInitializer.kt:11` — `object AppInitializer`
- `utils/SecureLockChecker.kt:15` — `object SecureLockChecker`

Explicit `ViewModelProvider.Factory` implementations are used where a `viewModel()` call is needed:

- `ui/main/MainViewModel.kt:257-267`
- `ui/entry/EntryViewModel.kt:375-383`
- `ui/csvimport/CsvImportHost.kt:46-52`
- `ui/csvexport/CsvExportHost.kt:20-26`
- Call sites: `ui/navigation/AppNavHost.kt:79-82`, `:107-110`; `ui/entry/EntryScreen.kt:51-59`

Manual cross-wiring worth knowing about before adding auth: `PasswordRepository` holds a
`MainViewModel` reference (`data/repository/PasswordRepository.kt:20`) and reads its state
directly at `:68`.

---

## 9. VERSIONS

| Item | Value | Declared at |
|---|---|---|
| `minSdk` | 28 | `app/build.gradle:12` |
| `targetSdk` | 36 | `app/build.gradle:13` |
| `compileSdk` | 37 | `app/build.gradle:8` |
| `namespace` / `applicationId` | `com.example.myklyuchik2` | `app/build.gradle:7`, `:11` |
| AGP | 9.1.1 | `gradle/libs.versions.toml:2`; applied `app/build.gradle:2`, `build.gradle:3` |
| Kotlin | 2.2.10 | `gradle/libs.versions.toml:9` (used only via the Compose plugin alias) |
| Compose compiler | Kotlin Compose plugin, same 2.2.10 | `gradle/libs.versions.toml:36`; applied `app/build.gradle:3`, `build.gradle:4` |
| Compose BOM | `2026.05.01` | `gradle/libs.versions.toml:10`; applied `app/build.gradle:41` (and `:64` for androidTest) |
| compose ui (explicit) | 1.12.0 | `gradle/libs.versions.toml:11`, `:32`; `app/build.gradle:60` |
| Gradle wrapper | 9.3.1 | `gradle/wrapper/gradle-wrapper.properties:5` |
| Java source/target | 11 | `app/build.gradle:28-29` |
| versionCode / versionName | 1 / "1.0" | `app/build.gradle:14-15` |
| `minifyEnabled` (release) | false | `app/build.gradle:22` |

Observations about the build file (facts, not fixes):

- The `plugins {}` block at `app/build.gradle:1-4` declares only `android.application` and
  `kotlin.compose` — there is **no** `org.jetbrains.kotlin.android` plugin id anywhere in
  `app/build.gradle`, `build.gradle`, `settings.gradle` or `gradle/libs.versions.toml`. Whether
  Kotlin compilation comes from AGP 9's built-in Kotlin support is `UNKNOWN` from source alone;
  verify with `./gradlew :app:dependencies` or by reading AGP 9 release notes.
- There is **no** `kotlinOptions` / `kotlin { jvmToolchain }` block, so the Kotlin jvmTarget is
  not pinned in this file.
- Mixed version styles: some dependencies come from the version catalog
  (`app/build.gradle:38-49`), others are hard-coded strings (`:52-57`). `material-icons-extended`
  is declared **twice** (`:48-49` and again at `:58-59`), and the catalog carries an unused
  `androidx-compose-foundation-swipetodismiss` alias (`libs.versions.toml:22`) that has no
  declaration in `app/build.gradle`.
- `androidx.lifecycle:lifecycle-viewmodel-compose` and `lifecycle-runtime-compose` are pinned to
  `2.7.0` (`app/build.gradle:53-54`) while `lifecycle-runtime-ktx` resolves from the catalog at
  `2.10.0` (`libs.versions.toml:7`) — a version skew.
- `androidx.datastore:datastore-preferences:1.0.0` (`app/build.gradle:55`) has **no call site** in
  the module. Nothing uses DataStore.
- `androidx.biometric:biometric:1.2.0-alpha04` (`app/build.gradle:57`).

---

## 10. EXISTING SECURITY-RELATED CODE

### `BiometricPrompt`

- `BiometricAuthManager.kt:25-41` — constructed inside `authenticate(fragment: Fragment, ...)`; the callback bodies at `:29-39` are empty
- `BiometricAuthManager.kt:43-48` — `PromptInfo` with `BIOMETRIC_STRONG or DEVICE_CREDENTIAL` (`:47`)
- `ui/settings/ChangePasswordScreen.kt:68-102` — a **second**, independent `BiometricPrompt` built inline
- `ui/settings/ChangePasswordScreen.kt:105-117` — its `PromptInfo`
- `ui/settings/ChangePasswordScreen.kt:271-280` — `biometricPrompt.authenticate(promptInfo)` is actually called

Important: `BiometricAuthManager.authenticate(...)` (`:19-51`) has **no caller**. The only
biometric gate that actually fires is on the *change-password* screen
(`ChangePasswordScreen.kt:222-227`), not on launch.

### `BiometricManager`

- `BiometricAuthManager.kt:14-15` — `canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)`
- `ui/settings/ChangePasswordScreen.kt:223` — `biometricManager.canAuthenticate()`; `:225` branches on `BIOMETRIC_SUCCESS`
- `data/storage/SecurePasswordStorage.kt:68-76` — `canAuthenticate(...)` used **only for logging**; the result does not change key generation

### `AndroidKeyStore`

- `data/storage/SecurePasswordStorage.kt:28` — `KeyStore.getInstance("AndroidKeyStore")`
- `:48-53` — alias existence check in `init`
- `:90-96` — `KeyGenerator.getInstance(KEY_ALGORITHM_AES, "AndroidKeyStore")`
- `:136`, `:178` — `keyStore.getKey(KEY_ALIAS, null)`

### `KeyguardManager`

- `utils/SecureLockChecker.kt:3` (import), `:26` (`getSystemService(Context.KEYGUARD_SERVICE)`), `:34` (`isDeviceSecure`)
- Consumer: `MainActivity.kt:71-75` and `ui/splash/SecureLockRequiredScreen.kt:53-57`

### `EncryptedSharedPreferences`

**None.** The import exists only as a comment: `data/storage/SecurePasswordStorage.kt:10-11`.

### `FLAG_SECURE`

**None.** Zero matches across the module; nothing in `MainActivity.kt` or `ui/theme/Theme.kt`
(`Theme.kt:58-65` only sets the status-bar colour).

### `setUserAuthenticationRequired`

- `data/storage/SecurePasswordStorage.kt:87` — `.setUserAuthenticationRequired(false)` (the only occurrence)

---

## 11. EXISTING LOCK / TIMEOUT BEHAVIOUR

**None.**

- No auto-lock, no idle timeout, no "lock now": zero matches for `lockNow|autoLock|LOCK_TIMEOUT|isLocked` in any `.kt` file
- No `ProcessLifecycleOwner` (zero matches)
- `MainActivity` overrides no lifecycle callbacks other than `onCreate` (`:39`) and `onActivityResult` (`:27`)
- The only lifecycle hook in the app is `LifecycleEventEffect(Lifecycle.Event.ON_RESUME)` at
  `ui/splash/SecureLockRequiredScreen.kt:53`, and it re-checks the **system** lock screen, not the vault
- Consequence (plain language): once `main` is reached, the vault stays open until the process is
  killed by the OS or the user. Backgrounding and returning shows the open list immediately.

---

## 12. TEST INFRASTRUCTURE

Existing source sets:

- `app/src/test/java/com/example/myklyuchik2/ExampleUnitTest.kt:12-17` — template test (`assertEquals(4, 2 + 2)`)
- `app/src/androidTest/java/com/example/myklyuchik2/ExampleInstrumentedTest.kt:16-24` — template test (package name assertion)

Frameworks and dependencies:

- JUnit 4 — `gradle/libs.versions.toml:4` (`junit = "4.13.2"`), applied `app/build.gradle:61`
- AndroidX test ext JUnit — `gradle/libs.versions.toml:5`, `:16`; `app/build.gradle:62`
- Espresso — `gradle/libs.versions.toml:6`, `:17`; `app/build.gradle:63`
- Compose UI test JUnit4 + manifest — `gradle/libs.versions.toml:29-30`; `app/build.gradle:64-65`, `:67`
- `testInstrumentationRunner` — `app/build.gradle:17`

So "no tests exist" is correct in substance: the harness is wired up, but there is no real test.
No mocking framework (MockK/Mockito), no Turbine, no Robolectric, no
`kotlinx-coroutines-test`, no `kotlin("test")`.

### Minimal additions for JVM unit tests of a plain Kotlin class using `StateFlow`

Present already: JUnit 4 (`app/build.gradle:61`) — that is enough to *write* a test.
Missing:

1. `testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:<version>")` — needed for
   `runTest { }`, `TestDispatcher`, `Dispatchers.setMain(...)`. Without it, suspending code and
   `viewModelScope` cannot be driven deterministically.
2. Optionally `testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:<same version>")`
   to pin the version explicitly instead of relying on the transitive one.
3. Optionally `testImplementation("app.cash.turbine:turbine:<version>")` for collecting `StateFlow`.

`kotlinx-coroutines-core` itself is already on the compile classpath transitively through
`lifecycle-runtime-ktx` / Compose, so `StateFlow` types resolve; but the version is not pinned
anywhere in this build, and the exact resolved version is **`UNKNOWN`** until someone runs
`./gradlew :app:dependencies --configuration debugUnitTestRuntimeClasspath`. The
`kotlinx-coroutines-test` version must match that resolved version.

Also note: any JVM unit test touching `SecurePasswordStorage`, `SecureStorage`, `CryptoService`,
`AppInitializer` or `MainViewModel` will hit `android.*` classes (`SharedPreferences`, `Base64`,
`Log`, `KeyStore`, `Context`) and fail on the JVM. Testing those requires Robolectric
(`testImplementation("org.robolectric:robolectric:<version>")` +
`android { testOptions { unitTests.isIncludeAndroidResources = true } }`) — nothing of that exists
today. Pure-Kotlin classes with `StateFlow` (e.g. `PasswordEntry`, `UiState`, `DateFormatter`,
`EntryFormState`) test fine with just items 1-3.

---

## 13. SECRET HYGIENE

### Master password printed to logcat

- `data/storage/SecurePasswordStorage.kt:141` — `Log.d("SecurePasswordStorage", "encryptAndStorePassword called with password: $password")` — **raw master password, every time it is set or changed**
- `ui/splash/SplashScreen.kt:128` — `Log.d("SplashScreen", "decryptedPassword returned password: $decryptedPassword")` — **decrypted master password on every login attempt**

### Whole vault printed to logcat

- `data/storage/SecureStorage.kt:100` — `Log.d("SecureStorage", "Decrypted JSON: $decryptedJson")` — **every entry's plaintext password**

### Crypto material printed to logcat (lower severity, but noise)

- `data/storage/SecurePasswordStorage.kt:149` — encryption IV in hex
- `data/storage/SecurePasswordStorage.kt:183-186` — decryption IV in hex
- `data/encryption/CryptoService.kt:146` — `"Extracted IV: ..."`
- `data/storage/SecurePasswordStorage.kt:100`, `:115`, `:116` — whether the key is in secure hardware / auth-required; `:128-130` — key algorithm, format, encoded length. All by hand-written debug helpers marked `//TODO: REMOVE IN PRODUCTION` (`:102`, `:121`)

### `data class` fields holding secrets

- `data/model/PasswordEntry.kt:5` + `:9` — `data class ... val password: String` → the generated `toString()` prints the plaintext password. **No active call site logs a `PasswordEntry`** (checked: the only interpolation near entries is `entries.size` at `ui/main/MainViewModel.kt:159`), so this is latent.
- `ui/main/model/UiEvent.kt:7` — `data class EditEntry(val entry: PasswordEntry)` — same latent `toString()` risk; and it is never emitted (only handled at `ui/main/MainScreen.kt:180-183`), so the branch is dead.
- `ui/entry/EntryViewModel.kt:27` + `:31` — `data class EntryFormState(... val password: String ...)`, same latent risk.

### Plain `String` retention

- `data/storage/SecurePasswordStorage.kt:197` — `String(decryptedBytes)` — the master password is materialised as an immutable `String` (never wipeable)
- `data/storage/SecurePasswordStorage.kt:133` — `fun encryptAndStorePassword(password: String)`
- `data/storage/SecurePasswordStorage.kt:165` — `fun decryptPassword(): String?`
- `data/repository/PasswordRepository.kt:38-40` — `getCurrentPassword(): String?`
- `ui/main/MainViewModel.kt:246-254` — `getDecryptedPassword(): Result<String>` — hands the master password string to any caller; callers: `ui/entry/EntryScreen.kt:93`, `ui/entry/EntryViewModel.kt:116`, `ui/csvimport/CsvImportHost.kt:184`
- `data/encryption/CryptoService.kt:39-52` — `password.toCharArray()` inside `PBEKeySpec`; the `PBEKeySpec` is never `clearPassword()`-ed and the resulting `ByteArray`s are never zeroized
- `ui/entry/EntryViewModel.kt:124` — `val decryptedPassword = passwordResult.getOrNull()!!` alive for the whole `loadEntryForEdit` body

### `rememberSaveable` / `SavedStateHandle`

**None.** Zero matches in the module. All password text fields use plain `remember`:

- `ui/splash/SplashScreen.kt:34` — `var password by remember { mutableStateOf("") }`
- `ui/splash/FirstTimeSetupScreen.kt:28-29` — `password`, `confirmPassword`
- `ui/settings/ChangePasswordScreen.kt:63-64` — `oldPassword`, `newPassword` (as `TextFieldValue`); `:121` — `confirmPassword`

Good news: those never enter the saved-instance `Bundle`. Bad news: they are unwipeable `String`s
for the lifetime of the composition, and they are lost on rotation (the user retypes).

### Other hygiene notes

- `ui/settings/ChangePasswordScreen.kt:212-220` — plain `String` equality for the new/confirm comparison (fine) — but the old-password comparison is deferred to `PasswordRepository.changePassword` (`data/repository/PasswordRepository.kt:55`), which uses a hand-rolled constant-time compare (`:95-101`) whose loop runs `min(a,b).length` iterations (`:97`), so timing still varies with the shorter input's length
- `ui/splash/SplashScreen.kt:131` — `password == decryptedPassword` is **not** constant-time
- `app/src/main/AndroidManifest.xml:6` — `android:allowBackup="true"`
- `app/src/main/res/xml/backup_rules.xml:8-13` — empty `<full-backup-content>` (all the include/exclude lines are commented out)
- `app/src/main/res/xml/data_extraction_rules.xml:6-19` — empty `<cloud-backup>` / `<device-transfer>`
  → by default both `shared_prefs/` and `files/` (i.e. the encrypted master password and `passwords.enc`) are eligible for cloud backup and device transfer. `noBackupFilesDir` (used for the marker at `utils/AppInitializer.kt:22`) is the only thing excluded by construction.

---

## 14. CONTRADICTIONS / RISKS

### Against your stated description

1. **"the derived key"** — the app does not store a derived key. It stores the **master password
   itself** (`SecurePasswordStorage.kt:150`), and derives a throwaway PBKDF2 key from it for the
   vault file (`CryptoService.kt:39-70`). Those are two different secrets with two different
   lifetimes.
2. **"minSdk 28, targetSdk 36, compileSdk 37"** — confirmed (`app/build.gradle:12`, `:13`, `:8`).
   But `utils/SecureLockChecker.kt:32-33` claims "minSdk is 26" — stale comment.
3. **"No tests exist"** — accurate in substance, but two template tests exist
   (`app/src/test/.../ExampleUnitTest.kt`, `app/src/androidTest/.../ExampleInstrumentedTest.kt`)
   and the test harness is configured (`app/build.gradle:17`, `:61-67`).
4. **Files you listed** — all present. You missed these, which matter for this task:
   `utils/AppInitializer.kt` (the data-state machine), `utils/SecureLockChecker.kt` (the only
   `KeyguardManager` use), `ui/splash/SecureLockRequiredScreen.kt`, `BiometricAuthManager.kt`
   (present but its `authenticate()` is dead), `ui/settings/ChangePasswordScreen.kt` (the only
   place a `BiometricPrompt` actually runs), `ui/entry/EntryViewModel.kt`, `ui/csvimport/CsvImportHost.kt`.
5. **`MainViewModel` does not gate anything.** Its `init` block is deliberately empty
   (`ui/main/MainViewModel.kt:67-74`) with a comment saying loading is "triggered explicitly from
   MainScreen when it becomes visible" — i.e. after the vault is already reachable.

### Top 3 security concerns

**(1) The vault key is available to the app with no user proof, and it is also backed up.**
The Keystore key is created with `setUserAuthenticationRequired(false)`
(`SecurePasswordStorage.kt:87`), so the app decrypts the master password at will
(`SecurePasswordStorage.kt:165-197`). Anyone who can run code in this app's process, or who gets
the unlocked phone at the splash screen and attaches the app, has the vault. `allowBackup="true"`
with empty backup rules (`AndroidManifest.xml:6`, `backup_rules.xml:8-13`,
`data_extraction_rules.xml:6-19`) additionally lets the encrypted master password blob and
`passwords.enc` leave the device via cloud backup / device transfer.

**(2) Plaintext secrets go to logcat.** Raw master password
(`SecurePasswordStorage.kt:141`), decrypted master password on every login
(`SplashScreen.kt:128`), and the entire decrypted vault JSON (`SecureStorage.kt:100`). On Android
≤ 11 these are readable by `READ_LOGS` holders; on any version they are readable over `adb logcat`
on a debuggable build. `minifyEnabled false` (`app/build.gradle:22`) means the strings ship as-is.

**(3) "Unlocked" is a UI position, not a state — and nothing ever re-locks.** There is no
unlock flag, no timeout, no `ProcessLifecycleOwner`, no `FLAG_SECURE`, no re-authentication on
rotation or resume (sections 3, 11). `MainScreen` never verifies that a password was entered
(`MainScreen.kt:136-161`). The vault therefore stays decrypted in a process-wide singleton
(`MainViewModel.kt:53-54`) and in the recents thumbnail until the process dies.

### Additional risks (not fixed, just recorded)

4. **Silent data loss on a wrong/failed decrypt.** `SecureStorage.loadEncrypted` swallows every
   exception and returns `emptyList()` (`SecureStorage.kt:107-111`). `MainViewModel.saveAndPersist`
   then takes `_uiState.value.allEntries` (empty) and re-encrypts it over the file
   (`MainViewModel.kt:138-145`). A decrypt failure followed by any edit or delete can overwrite
   the whole vault with an empty list.
5. **A query function deletes user data.** `AppInitializer.determineDataState()`
   (`AppInitializer.kt:27-32`) deletes `passwords.enc` when the marker is missing, and
   `:48-62` deletes both files when `hasValidData()` is false. It is called from composables
   (`MainScreen.kt:131`, `:271`) and from `MainActivity.onCreate` (`:61`).
6. **Weak/odd KDF construction.** 100 000 PBKDF2-HMAC-SHA256 iterations (`CryptoService.kt:17`) is
   below current guidance for a password manager; the HMAC key is derived with a **hard-coded
   salt** (`:49`); and the two PBKDF2 outputs are combined by XOR (`:65-69`) — a construction
   whose security properties are not established, unlike the standard "extract then expand" or
   HKDF approach. The code is internally described as Fernet (`:22`, `:95`, `:124`) but is
   **not** Fernet-compatible: it is AES-128-CBC + HMAC-SHA256 with a non-Fernet salt field.
7. **Unreachable code / dead branches in the password-change path.**
   `PasswordRepository.changePassword` is `return try { ... } catch { false }` (`:50-91`) followed
   by `return true` at `:92`, which can never execute. Its round-trip check at `:86-87` returns a
   `Boolean` used as the function result via the `return try` — so a failed verification does
   return `false`. Also `:68` re-encrypts from `mainViewModel.uiState.value.allEntries`, which is
   empty if the user opened change-password before `MainScreen` loaded → vault overwritten with
   nothing, as in risk 4.
8. **`changePassword` re-encrypts with the *raw* new password while the vault is currently
   encrypted with the *stored* password.** `:60` stores the new password, `:78` re-encrypts the
   file with it, `:86` verifies the store. If `:78` throws, the store already holds the new
   password but the file still holds the old key → the vault becomes unreadable and every load
   returns `emptyList()` (risk 4 then makes it permanent).
9. **Empty-salt path throws.** `SecureStorage.saveEncrypted` reads the salt from the existing file
   (`SecureStorage.kt:75-76`); if the file does not exist, `readContainer` returns
   `StorageContainer("", "")` (`:116`) and `Base64.decode("")` yields an empty array, which
   `PBEKeySpec` rejects. Callers currently guard with `determineDataState()` first, so it is
   latent.
10. **`runBlocking` on the main thread.** `SecurePasswordStorage.decryptPassword()`
    (`:165`) is `runBlocking { withContext(Dispatchers.IO) { ... } }` and is called from
    main-dispatcher coroutines (`SplashScreen.kt:118-127`, `MainViewModel.kt:77-89`). The comment
    at `:164` shows the suspend version was deliberately abandoned. This is an ANR risk, and it
    means the *confidentiality* work happens on a blocking call the UI cannot cancel.
11. **Singleton leaks a possibly-Activity `Context`.** `PasswordRepository.kt:36` passes the raw
    constructor `context` (not `appContext`, defined at `:22`) into a process-wide singleton.
12. **No master-password-set check is ever consulted** — `isPasswordSet()` /
    `PasswordRepository.isPasswordSet()` (`SecurePasswordStorage.kt:227-229`,
    `PasswordRepository.kt:42`) have no call sites, so the "password configured" and "file exists"
    states can silently disagree (section 5).
13. **Dead / inconsistent leftovers worth knowing before you add auth:**
    `ui/navigation/AppNavHost.kt:152-154` (`"error"` route, never navigated to),
    `ui/main/MainScreen.kt:684-701` (`SettingsDialog`, unused; `:193` is commented out),
    `data/storage/JsonStorage.kt` (plaintext writer, no call site),
    `ui/main/MainViewModel.kt:63-65` (`tempJsonPath`, unused),
    `utils/AppInitializer.kt:67-70` + `:87-92` (`isFirstUse`, `isDataValid`, no call sites),
    `data/storage/SecurePasswordStorage.kt:19-20` (`BiometricManager`/`BiometricPrompt` imports
    used only for a log statement),
    `"change-password"` as a raw string (`AppNavHost.kt:181`, `:186`; `SettingsScreen.kt:45`)
    instead of a `Screen` constant,
    and `androidx.datastore` + `JsonStorage` imports (`app/build.gradle:55`,
    `ui/main/MainScreen.kt:42`) that suggest an abandoned storage layer.

---

## 15. CryptoService INTERNALS

All cryptography for the **vault file** lives in `data/encryption/CryptoService.kt`. It is a
Kotlin `object` (`:15`), stateless, no fields. Nothing here touches the master-password store;
that is `SecurePasswordStorage` (section 1).

### 15.1 The derivation function, verbatim (`CryptoService.kt:39-70`)

```kotlin
	private fun deriveKeyBytes(password: String, salt: ByteArray): ByteArray {
		val spec = PBEKeySpec(
			password.toCharArray(),
			salt,
			ITERATIONS,
			KEY_LENGTH_BYTES * 8
		)
		// Add a fixed salt for HMAC key derivation to ensure consistency - 26-08-22
		val hmacSpec = PBEKeySpec(
			password.toCharArray(),
			"HMAC_KEY_SALT_0123456789".toByteArray(), // Fixed salt for HMAC key
			ITERATIONS,
			256 // 256 bits = 32 bytes for HMAC key
		)

		val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")

		//26-08-22
		//return factory.generateSecret(spec).encoded
		// Derive main key
		val mainKey = factory.generateSecret(spec).encoded

		// Derive HMAC key separately
		val hmacKey = factory.generateSecret(hmacSpec).encoded

		// Combine them using a deterministic method
		val combinedKey = ByteArray(KEY_LENGTH_BYTES)
		for (i in mainKey.indices) {
			combinedKey[i] = (mainKey[i].toInt() and 0xFF).xor(hmacKey[i % hmacKey.size].toInt() and 0xFF).toByte()
		}
		return combinedKey
	}
```

Constants (`CryptoService.kt:17-22`):

```kotlin
	private const val ITERATIONS = 100_000
	private const val KEY_LENGTH_BYTES = 32  // 16 для AES + 16 для HMAC
	private const val SALT_SIZE_BYTES = 16
	private const val IV_SIZE_BYTES = 16
	private const val HMAC_SIZE_BYTES = 32
	private const val FERNET_VERSION: Byte = 0x80.toByte()
```

### 15.2 How the AES key and HMAC key are produced

**Two separate PBKDF2 derivations, then XOR-combined, then split.** Not one output split in two.

| Step | What happens | Cite |
|---|---|---|
| 1 | `mainKey = PBKDF2-HMAC-SHA256(password, salt, 100_000, 256 bits)` → **32 bytes** | `:40-45`, `:59` |
| 2 | `hmacKey = PBKDF2-HMAC-SHA256(password, "HMAC_KEY_SALT_0123456789", 100_000, 256 bits)` → **32 bytes** | `:47-52`, `:62` |
| 3 | `combinedKey[i] = mainKey[i] XOR hmacKey[i]` for all 32 bytes | `:65-69` |
| 4 | `encryptKey = combinedKey[0..15]` → **AES-128** | `:77`, `:153` |
| 5 | `signKey = combinedKey[16..31]` → **HMAC-SHA256 key** | `:78`, `:154` |

Notes on step 3: `hmacKey[i % hmacKey.size]` with both arrays being 32 bytes means the modulo is a
no-op, so it is a straight byte-wise XOR of two independent 32-byte PBKDF2 outputs. The loop runs
over `mainKey.indices` and writes into a separate 32-byte array (`:65-68`).

**Is the password itself used as a key?** No. The password is only ever passed as the *input* to
PBKDF2, as `password.toCharArray()` (`:41`, `:48`). No `SecretKeySpec` is built from the password
anywhere in the file — the only `SecretKeySpec` constructions take `encryptKey` / `signKey`
(`:91`, `:108`, `:159`, `:172`).

**Is the same PBKDF2 output used twice?** No — two independent 100 000-iteration runs, one with the
file salt and one with a hard-coded 24-byte ASCII salt (`"HMAC_KEY_SALT_0123456789"`, `:49`). The
hard-coded salt is a public constant, so `hmacKey` is a deterministic function of the password
alone, independent of the vault file.

**Cost per call:** 2 × 100 000 PBKDF2 iterations, i.e. a *single* `encryptWithSalt` or `decrypt`
call costs 200 000 iterations. There is no caching.

### 15.3 Encrypt-then-MAC — the order of operations (`CryptoService.kt:72-118`)

The MAC is computed over the **ciphertext**, and the plaintext is never MAC'd. Quoting the order:

```kotlin
		// Generate random IV
		val iv = ByteArray(IV_SIZE_BYTES)
		SecureRandom().nextBytes(iv)

		// new: Encrypt with AES-CBC
		val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
		cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(encryptKey, "AES"), IvParameterSpec(iv))
		val cipherText = cipher.doFinal(data.toByteArray(Charsets.UTF_8))

		// Build token payload: version(1) + timestamp(8) + IV(16) + ciphertext
		val timestamp = System.currentTimeMillis() / 1000L
		val payload = ByteArray(1 + 8 + IV_SIZE_BYTES + cipherText.size)
		payload[0] = FERNET_VERSION
		// Write timestamp as big-endian long
		for (i in 0 until 8) {
			payload[1 + i] = ((timestamp shr (56 - i * 8)) and 0xFF).toByte()
		}
		System.arraycopy(iv, 0, payload, 9, IV_SIZE_BYTES)
		System.arraycopy(cipherText, 0, payload, 9 + IV_SIZE_BYTES, cipherText.size)

		// Compute HMAC-SHA256 over payload
		val mac = Mac.getInstance("HmacSHA256")
		mac.init(SecretKeySpec(signKey, "HmacSHA256"))
		val hmac = mac.doFinal(payload)

		// Final token: payload + hmac
		val token = payload + hmac
```

(`:80-82` IV → `:90-92` encrypt → `:96-104` build payload → `:107-109` MAC → `:112` concatenate.)

On the decrypt side the order is **verify, then decrypt** (`:156-173`):

```kotlin
		// Verify HMAC over: version + timestamp + IV + ciphertext
		val payloadForHmac = token.copyOfRange(0, cipherTextEnd)
		val mac = Mac.getInstance("HmacSHA256")
		mac.init(SecretKeySpec(signKey, "HmacSHA256"))
		val computedHmac = mac.doFinal(payloadForHmac)

		// Constant-time comparison to prevent timing attacks
		/*if (!MessageDigest.isEqual(receivedHmac, computedHmac)) {
			throw SecurityException("HMAC verification failed: wrong password or corrupted data")
		}*/
		// replace MessageDigest.isEqual with our own implementation
		if (!verifyHmac(receivedHmac, computedHmac)) {
			throw SecurityException("HMAC verification failed: wrong password or corrupted data")
		}
		// Decrypt
		val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
		cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encryptKey, "AES"), IvParameterSpec(iv))
```

This ordering is correct (no padding oracle), and `cipherTextEnd = token.size - HMAC_SIZE_BYTES`
(`:147`), so the MAC always covers everything except the trailing 32 bytes.

### 15.4 Exactly which bytes the HMAC covers

`payloadForHmac = token.copyOfRange(0, cipherTextEnd)` (`:157`) — i.e. every byte of the token
except the trailing HMAC itself:

| Byte range | Content | Inside the MAC? |
|---|---|---|
| `[0]` | version byte `0x80` | **Yes** |
| `[1..8]` | big-endian Unix seconds (uint64) | **Yes** |
| `[9..24]` | 16-byte AES-CBC IV | **Yes** |
| `[25..len-33]` | AES-CBC ciphertext (PKCS#5/7 padded) | **Yes** |
| `[len-32..len-1]` | HMAC-SHA256 tag | — (this is the MAC) |

**The salt is NOT covered.** It is a separate JSON field (`SecureStorage.kt:50`) outside the token
that is Base64-decoded independently (`CryptoService.kt:121`) and fed to PBKDF2 before the token is
even parsed. Changing the salt changes the derived key, so a modification is *detected* (MAC fails),
but the salt is not authenticated by the MAC in the usual sense.

**The iteration count is NOT in the file at all** — see 15.6.

### 15.5 Is the HMAC comparison constant-time?

Not `MessageDigest.isEqual`, not `==`, not `Arrays.equals` on a String. It is a **hand-rolled
XOR-accumulate loop**, and the standard-library call is commented out (`:163-165`):

```kotlin
	// Add this helper method to ensure consistent HMAC computation
	fun verifyHmac(receivedHmac: ByteArray, computedHmac: ByteArray): Boolean {
		if (receivedHmac.size != computedHmac.size) return false
		var result = 0
		for (i in receivedHmac.indices) {
			// Use our xor extension function for constant-time comparison
			result = result or (receivedHmac[i].xor(computedHmac[i]))
		}
		return result == 0
	}
	private fun Byte.xor(other: Byte): Int {
		return (this.toInt() and 0xFF) xor (other.toInt() and 0xFF)
	}
```

(`:178-186`, helper at `:187-189`.) It does not short-circuit on content, so it is constant-time
with respect to the *values*; the early `return false` at `:179` only fires on a length mismatch,
and both inputs are always 32 bytes here (`:149`, `:160`). Note that comparing *before* the length
check would be stricter, and that the JVM makes no hard guarantee about constant-time execution
for this loop — but the intent and the practical behaviour are constant-time.

### 15.6 Is the iteration count read from the file?

**No — hardcoded.** `private const val ITERATIONS = 100_000` (`:17`), used at `:43` and `:50`.
The `StorageContainer` / `EncryptedContainer` types contain only `salt` and the token
(`SecureStorage.kt:49-52`, `CryptoService.kt:28-31`), so there is nowhere to store a per-file
iteration count. This means changing `:17` silently breaks every existing vault file.

### 15.7 Two smaller facts worth knowing

- **TTL validation is disabled.** `TTL_SECONDS = 0L` (`:26`), and the check is guarded by
  `if (TTL_SECONDS > 0)` (`:137`). The timestamp is parsed (`:133-136`) but never enforced. It is
  *inside* the MAC, so it cannot be altered, but it carries no meaning today.
- **The format is not Fernet.** The version byte `0x80` (`:22`), the `1+8+16+…+32` layout and the
  name `FERNET_VERSION` are borrowed from Fernet, but real Fernet uses AES-128-**CBC + HMAC-SHA256
  over `version‖timestamp‖IV‖ciphertext` with the key derived as `HKDF(signing_key, encryption_key)`
  from a 32-byte key, and it carries its own base64url token with no separate salt field. This
  implementation uses a **16-byte salt inside the JSON instead of the Fernet header**, a
  **PBKDF2+XOR key schedule instead of HKDF**, and **128-bit HMAC** key. A standard Fernet library
  on another platform will **not** open these files. Do not label the file format "Fernet" in
test vector docs.

---

## 16. SALT LIFECYCLE

### 16.1 Where and when the salt is created

`generateSalt()` (`CryptoService.kt:33-37`) is 16 random bytes from `SecureRandom`. It has exactly
**four active call sites**, and every one of them is a *vault-file write*:

| Call site | Situation |
|---|---|
| `ui/entry/EntryViewModel.kt:337` | First entry saved into a brand-new data file (`saveEntryWithNewDataFile`) |
| `ui/csvimport/CsvImportHost.kt:190` | CSV import when state is `FirstTimeUse` / `NoDataYet` |
| `ui/csvimport/CsvImportHost.kt:213` | CSV import in `NormalUse` but `container.salt` is blank (fallback) |
| `ui/csvimport/CsvImportHost.kt:227` | CSV import when state is `SpuriousData` |

A fifth textual hit, `data/repository/PasswordRepository.kt:108`, is inside the commented-out
`initializeEmptyFile` block (`:103-120`) and is **dead code**.

### 16.2 Answer: generated at first vault save, not at master-password setup

**The salt is not generated when the master password is set.** It is generated on the first write
of `passwords.enc`.

### 16.3 Where it is persisted before a vault file exists

**Nowhere.** There is no salt field in `SharedPreferences` (`SecurePasswordStorage.kt:24-26`
declares only `encrypted_password` and `password_iv`), no salt in the marker file
(`utils/AppInitializer.kt:13` is just a filename), and no other store. Until the first vault write,
no salt exists anywhere in the app.

The salt's only durable home is inside the vault JSON itself (`SecureStorage.kt:64-65`), and it is
read back from there on every subsequent operation (`SecureStorage.kt:75-76`, `:92-96`,
`EntryViewModel.kt:309`, `CsvImportHost.kt:211`, `PasswordRepository.kt:74`).

### 16.4 The "password set, no vault yet" code path

Stage 1 — master password is set (`ui/splash/FirstTimeSetupScreen.kt:107-124`):

```kotlin
        Button(
            onClick = {
                if (password == confirmPassword && password.isNotBlank()) {
                    val storage = SecurePasswordStorage.getInstance(context)
                    if (storage.initializeWithPassword(password)) {
                        // Master password is set: mark the app as initialized so the next
                        // launch goes through the normal splash screen instead of asking
                        // for a master password again. No data file exists yet, so the
                        // state resolves to DataState.NoDataYet (empty list on Main screen).
                        AppInitializer.markAppInitialized(context)
                        onPasswordCreated(password)
```

That is the whole path (`:109-117`):
`initializeWithPassword` (`SecurePasswordStorage.kt:57-58`) → `encryptAndStorePassword`
(`:133-163`) → AES-GCM under the Keystore key → two `SharedPreferences` strings (`:152-155`).
Then `AppInitializer.markAppInitialized` creates `noBackupFilesDir/1st_install_marker`
(`utils/AppInitializer.kt:72-78`). **No salt, no `passwords.enc`.**

Stage 2 — first entry is saved (`ui/entry/EntryViewModel.kt:331-366`):

```kotlin
		// Generate new salt
		val salt = CryptoService.generateSalt()

		// Create new list with entry, set both dates
		val updatedEntry = entry.copy(
			id = entry.id.ifBlank { UUID.randomUUID().toString() }
		)

		// Save encrypted data
		SecureStorage.saveEncryptedWithSalt(
			entries = listOf(updatedEntry),
			masterPassword = masterPassword,
			outputFile = dataFile.absolutePath,
			salt = salt
		)

		// Mark app as initialized
		AppInitializer.markAppInitialized(context)
```

(`:336-353`.) `saveEncryptedWithSalt` (`SecureStorage.kt:56-66`) hands the raw salt bytes to
`CryptoService.encryptWithSalt` and stores only the Base64 form in the JSON (`:64-65`).

Consequence for you: **the salt is per-vault-file, generated lazily, and unversioned.** Any future
"change iteration count" or "rekey" work has to read it back out of the container first
(`SecureStorage.readContainer`, `:114-124`).

---

## 17. ALL CALL SITES

`grep` is not available in this PowerShell shell, so the equivalent was run and the results are
reproduced verbatim (reformatted from PowerShell's 120-column wrapping, no lines added or removed):

```
PasswordRepository.kt:38:  suspend fun getCurrentPassword(): String? = withContext(Dispatchers.IO) {
PasswordRepository.kt:39:      securePasswordStorage.decryptPassword()
PasswordRepository.kt:42:  suspend fun isPasswordSet(): Boolean = securePasswordStorage.isPasswordSet()
PasswordRepository.kt:52:      val currentPassword = getCurrentPassword() ?: return false
PasswordRepository.kt:60:      val success = securePasswordStorage.encryptAndStorePassword(newPassword)
PasswordRepository.kt:86:      val verifyPassword = getCurrentPassword()
SecurePasswordStorage.kt:55:  // Move initializeWithPassword outside of init block
SecurePasswordStorage.kt:57:  fun initializeWithPassword(password: String): Boolean {
SecurePasswordStorage.kt:58:      return encryptAndStorePassword(password)
SecurePasswordStorage.kt:67:  // at all: encryptAndStorePassword() then failed silently on the very first launch.
SecurePasswordStorage.kt:132: //suspend fun encryptAndStorePassword(password: String): Boolean = withContext(Dispatchers.IO) {
SecurePasswordStorage.kt:133: fun encryptAndStorePassword(password: String): Boolean {
SecurePasswordStorage.kt:141:     Log.d("SecurePasswordStorage", "encryptAndStorePassword called with password: $password")
SecurePasswordStorage.kt:157:     Log.d("SecurePasswordStorage", "encryptAndStorePassword - successful completion")
SecurePasswordStorage.kt:160:     Log.e("SecurePasswordStorage", "Exception during encryptAndStorePassword", e)
SecurePasswordStorage.kt:164: //suspend fun decryptPassword(): String? = withContext(Dispatchers.IO) {
SecurePasswordStorage.kt:165: fun decryptPassword(): String? = runBlocking {
SecurePasswordStorage.kt:227: fun isPasswordSet(): Boolean {
MainViewModel.kt:71:  // and then bailed out early (decryptPassword() returns null before
MainViewModel.kt:89:  val decryptedPassword = storage.decryptPassword() ?: run {
MainViewModel.kt:140: val decryptedPassword = storage.decryptPassword() ?: return
MainViewModel.kt:249: val decryptedPassword = storage.decryptPassword() ?: throw Exception("Password decryption failed")
FirstTimeSetupScreen.kt:111: if (storage.initializeWithPassword(password)) {
SplashScreen.kt:127:     val decryptedPassword = storage.decryptPassword()
```

(Paths above are all `app/src/main/java/com/example/myklyuchik2/` + the package subfolder.)

### 17.1 Annotated — definitions vs. uses

| Site | What it does | Has the user proven anything? |
|---|---|---|
| `SecurePasswordStorage.kt:57-58` | Definition: `initializeWithPassword` → `encryptAndStorePassword`. Not the vault key — the *master password store*. | **N/A** (writer, first-time setup) |
| `SecurePasswordStorage.kt:133` | Definition: `encryptAndStorePassword` — AES-GCM encrypt + write to prefs | **N/A** (writer) |
| `SecurePasswordStorage.kt:141,157,160` | `Log.*` inside that writer (one of them prints the password) | **N/A** |
| `SecurePasswordStorage.kt:165` | Definition: `decryptPassword()` — **the single chokepoint that hands out the master password** | No gate inside it |
| `SecurePasswordStorage.kt:227` | Definition: `isPasswordSet()` | No callers at all |
| `PasswordRepository.kt:38-39` | Definition: `getCurrentPassword()` → `decryptPassword()` | No gate; pure passthrough |
| `PasswordRepository.kt:42` | Definition: `isPasswordSet()` | No callers at all |
| `SplashScreen.kt:127` | **Use, launch:** decrypt the stored master password to compare with the typed one | **No.** Happens *before* any comparison |
| `MainViewModel.kt:89` | **Use, load:** decrypt master password, then decrypt the vault | **No.** Called from `MainScreen` composition |
| `MainViewModel.kt:140` | **Use, save:** decrypt master password, then re-encrypt the whole vault | **No.** Called on every add/delete |
| `MainViewModel.kt:249` | **Use, expose:** `getDecryptedPassword()` returns it to callers | **No.** |
| `PasswordRepository.kt:52` | **Use, verify:** compare typed old password to the decrypted stored one | **Yes, here the user proves knowledge of the old password** (string compare at `:55`) |
| `PasswordRepository.kt:60` | **Use, write:** store the new master password | Depends on `:52` having passed |
| `PasswordRepository.kt:86` | **Use, verify:** round-trip re-read after the change | Depends on `:52` |
| `FirstTimeSetupScreen.kt:111` | **Use, init:** store the first master password | **No** — first-time setup, nothing exists yet |

### 17.2 The specific flows you asked about

**Export (CSV out)** — `ui/csvexport/CsvExportHost.kt:29-77`.
It calls **no** crypto at all. It reads `mainViewModel.uiState.value.filteredEntries` (`:32`) —
entries that are already decrypted in memory — and streams them to a plaintext CSV in
`windows-1251` (`:44-69`), writing the `password` column verbatim (`:58`). Triggered from
`ui/settings/SettingsScreen.kt:82-90` (`ACTION_CREATE_DOCUMENT`, `AppNavHost.kt:288-318`).
→ **Nobody is authenticated, and the password is never even requested.** This is the most
powerful exfiltration path in the app and it is one tap from `main`.

**CSV import** — `ui/csvimport/CsvImportHost.kt:181-235`.
`val decryptedPassword = mainViewModel.getDecryptedPassword().getOrThrow()` (`:184`), i.e.
`MainViewModel.kt:249` → `decryptPassword()`. → **No proof.** Triggered from
`SettingsScreen.kt:69-80` via the system picker (`AppNavHost.kt:244-287`).

**Change password** — `ui/settings/ChangePasswordScreen.kt`.
Two branches: biometric available → prompt (`:225-227`, prompt at `:271-280`), success callback calls
`passwordRepository.changePassword(oldPassword.text, newPassword.text)` (`:74-85`); biometric not
available → calls the same thing directly (`:230-231`). Both branches then require the **typed old
password** to match at `PasswordRepository.kt:55`. → **This is the only place in the app where a
user proves something**, and it is knowledge-based, not biometric. Note the biometric branch still
needs the old password to be correct, so biometrics here is an extra prompt, not a substitute.

**Settings** — `ui/settings/SettingsScreen.kt:38-117`. No crypto calls. It only exposes the three
entry points above (import `:75`, export `:89`, change-password `:99`). "Облачный диск" is
disabled (`:107-113`, `enabled = false`).

**Backup / sync** — `onCloudClick` is an empty lambda: `AppNavHost.kt:182`
(`onCloudClick = { /* Handle cloud sync action */ }`). There is **no sync, no network permission, and
no cloud code** anywhere in the module. Backup is OS-level only — see section 19.

**Bottom line for section 17:** the master password is decrypted in **6 distinct places**
(`SplashScreen:127`, `MainViewModel:89`, `:140`, `:249`, `PasswordRepository:38` → used at `:52`
and `:86`), and in **5 of those 6 the user has proven nothing** at that moment.

---

## 18. NO-DATA-YET FLOW

### 18.1 What the app does after the splash, in `DataState.NoDataYet`

State is `marker exists, passwords.enc does not` (`utils/AppInitializer.kt:40-43`).

1. `MainActivity.kt:77` — `DataState.NormalUse, DataState.NoDataYet -> LaunchDestination.Splash`
   (**the same destination as a fully populated vault** — `NoDataYet` gets no special screen).
2. `ui/splash/SplashScreen.kt:29-108` — the normal password entry screen.
3. On success → `navigate("main")` (`AppNavHost.kt:125-127`).
4. `ui/main/MainScreen.kt:130-132` — `determineDataState` re-evaluated inside `remember(state.allEntries.size)`.
5. `ui/main/MainScreen.kt:144-148` — the `NoDataYet` branch:

```kotlin
			DataState.NoDataYet -> {
				// App initialized (master password set) but no data file yet:
				// clear the loading flag so the empty state renders.
				viewModel.loadEntries()
			}
```

6. `ui/main/MainViewModel.kt:80-86` — `loadEntries()` bails out before touching any crypto:

```kotlin
				val dataFile = File(dataPath)
				if (!dataFile.exists()) {
					// First-time use (or app reset): nothing to load yet — show
					// the empty state instead of an infinite spinner.
					publishEntries(emptyList())
					return@launch
				}
```

7. `ui/main/MainScreen.kt:94-101` — `renderEmptyState` shows `EmptyStateView` for `NoDataYet`
   (same widget as `FirstTimeUse`, `:75-82`), i.e. "Список пуст / Нажмите ➕ чтобы добавить первую запись" (`:520-531`).

Operationally `NoDataYet` is indistinguishable from an empty vault, **except** that the
master-password store is populated and the marker file exists.

### 18.2 What `SplashScreen` compares against

```kotlin
		// Get the storage instance
		val storage = SecurePasswordStorage.getInstance(context)
		val decryptedPassword = storage.decryptPassword()
		Log.d("SplashScreen", "decryptedPassword returned password: $decryptedPassword")

		// Handle authentication
		if (password == decryptedPassword) {
			onAuthenticated()
		} else {
			setIsError(true)
		}
```

(`ui/splash/SplashScreen.kt:126-135`.) It compares the typed `String` against the **decrypted
stored master password** using plain Kotlin `==` — not a hash, not a KDF output, not
constant-time. Full launch path already traced in section 1.5.

### 18.3 What happens on a wrong password

`setIsError(true)` (`:134`) → `isError` (`:35`) → the text field turns red and shows
`"Неверный пароль"` (`:84-85`). That is the entire response.

- Nothing is navigated, nothing is logged as a security event, no cooldown is applied.
- The typed value is **not cleared** — `password` keeps the wrong text until the user edits it (`:76-79`).
- If `decryptPassword()` returns `null` (no prefs entry, or `KeyPermanentlyInvalidatedException`
  caught at `SecurePasswordStorage.kt:200-208`), then `password == null` is `false` for every
  possible input, so the screen is **permanently stuck showing "Неверный пароль"** with no
  distinct error, no recovery path, and no way forward. `"" == null` is also `false`.

### 18.4 Lockout / rate limiting

**None.** Evidence:

- The only state in the screen is `isError: Boolean` (`:35`); there is no attempt counter,
  timestamp, delay, or persistent failure record anywhere in `SplashScreen.kt`.
- No attempt counter exists in `SharedPreferences` either — `SecurePasswordStorage.kt:24-26`
  declares only `encrypted_password` and `password_iv`.
- No `SystemClock`/`delay`/backoff call in the screen's coroutine (`:118-136`).
- **Each guess is computationally free**: the check is a Keystore AES-GCM decrypt plus a
  `String ==`. PBKDF2 is *not* involved (`PBKDF2` appears only in `CryptoService.kt:54`). Guessing
  the master password at the splash therefore costs no more than one Keystore operation, whereas
  guessing it against `passwords.enc` would cost 200 000 PBKDF2 iterations per try. The cheap
  oracle is the exposed one.

---

## 19. BACKUP

### 19.1 Manifest application attributes (`app/src/main/AndroidManifest.xml:5-13`)

```xml
    <application
        android:allowBackup="true"
        android:dataExtractionRules="@xml/data_extraction_rules"
        android:fullBackupContent="@xml/backup_rules"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:supportsRtl="true"
        android:theme="@style/Theme.MyKlyuchik2">
```

`android:noBackupFilesDir` / `android:hasFragileUserData` / `android:debuggable` are **not**
set. `allowBackup` is `true` (`:6`).

### 19.2 `res/xml/backup_rules.xml:1-13` (verbatim)

```xml
<?xml version="1.0" encoding="utf-8"?><!--
   Sample backup rules file; uncomment and customize as necessary.
   See https://developer.android.com/guide/topics/data/autobackup
   for details.
   Note: This file is ignored for devices older than API 31
   See https://developer.android.com/about/versions/12/backup-restore
-->
<full-backup-content>
    <!--
   <include domain="sharedpref" path="."/>
   <exclude domain="sharedpref" path="device.xml"/>
-->
</full-backup-content>
```

`<full-backup-content>` (`:8`) contains **no active `<include>` or `<exclude>`** — both example
lines are inside an XML comment (`:9-12`).

### 19.3 `res/xml/data_extraction_rules.xml:1-19` (verbatim)

```xml
<?xml version="1.0" encoding="utf-8"?><!--
   Sample data extraction rules file; uncomment and customize as necessary.
   See https://developer.android.com/about/versions/12/backup-restore#xml-changes
   for details.
-->
<data-extraction-rules>
    <cloud-backup>
        <!-- TODO: Use <include> and <exclude> to control what is backed up.
        <include .../>
        <exclude .../>
        -->
    </cloud-backup>
    <!--
    <device-transfer>
        <include .../>
        <exclude .../>
    </device-transfer>
    -->
</data-extraction-rules>
```

`<cloud-backup>` (`:7`) is empty; the whole `<device-transfer>` element (`:13-18`) is commented out.

### 19.4 Are `secure_password_prefs.xml` and `files/passwords.enc` backed up?

**Yes — both, by default.** With `allowBackup="true"` and **zero** include/exclude rules in either
file, nothing is excluded, so the framework's default Auto Backup set applies. Under those
defaults, `shared_prefs/`, `files/` and `database/` are eligible.

| Artifact | Path | In cloud backup? | In device transfer? |
|---|---|---|---|
| Master password ciphertext + IV | `shared_prefs/secure_password_prefs.xml` (`SecurePasswordStorage.kt:24-26`) | **Yes** (no rule excludes `sharedpref`) | **Yes** (`<device-transfer>` commented out, `:13-18`) |
| Encrypted vault | `files/passwords.enc` (`MainViewModel.kt:59-61`) | **Yes** | **Yes** |
| Install marker | `noBackupFilesDir/1st_install_marker` (`AppInitializer.kt:13,22`) | **No** — `noBackupFilesDir` is excluded by construction | **No** |
| Room/SQLite DB | — | N/A — there is no database in this module | N/A |

Per the file's own note (`backup_rules.xml:5`) `dataExtractionRules` governs the newer range and
`fullBackupContent` the older one; **neither restricts anything**, so the answer is the same on
every API level.

### 19.5 The dangerous consequence

The AndroidKeyStore key `master_password_key` (`SecurePasswordStorage.kt:23`) is **device-bound and
never exported**, so it is *not* part of any backup. A restore onto a different device therefore
delivers the ciphertext without the key. Working through the code:

1. Auto Backup restores `shared_prefs/` and `files/` — including `passwords.enc`.
2. `noBackupFilesDir/1st_install_marker` is **not** restored (`19.4`, row 3).
3. `AppInitializer.determineDataState` sees `dataFile.exists() && !markerFile.exists()` →
   `DataState.SpuriousData` (`AppInitializer.kt:27-32`) → **`SecureStorage.deleteDataFile(...)`
   deletes the freshly restored vault.**
4. Even if the marker had survived, `decryptPassword()` would return `null` (new device = new
   Keystore key), which is the permanently-stuck splash of section 18.3.

That chain is derived from documented framework behaviour plus the cited code; whether a given
device actually performs the restore depends on the user's Google backup settings, which I cannot
inspect → the *specific* user-visible outcome is **UNKNOWN** without a restore test.

---

## 20. STATE OWNERSHIP (re-confirming sections 3 and 4)

### 20.1 The state holder

`ui/main/MainViewModel.kt:53-54`:

```kotlin
	private val _uiState = MutableStateFlow(UiState())
	val uiState: StateFlow<UiState> = _uiState.asStateFlow()
```

That is the only `StateFlow` in the module that holds vault content (`EntryViewModel`'s
`_formState` at `ui/entry/EntryViewModel.kt:79-81` holds a single record being edited).

### 20.2 What `UiState` contains (`ui/main/model/UiState.kt:5-19`, verbatim)

```kotlin
	data class UiState(
		val isLoading: Boolean = false,
		val error: String? = null,
		val allEntries: List<PasswordEntry> = emptyList(),
		val filteredEntries: List<PasswordEntry> = emptyList(),
		val filters: Filters = Filters(),
		val showFilterSheet: Boolean = false,
		val showSettingsDialog: Boolean = false,
		val entryToEdit: PasswordEntry? = null
	) {
		data class Filters(
			val searchQuery: String = "",
			val tagFilters: List<String> = emptyList()
		)
	}
```

`allEntries` and `filteredEntries` are **duplicated copies of the full plaintext list** (the same
`PasswordEntry` objects, but two separate `List`s), and `entryToEdit` (`:13`) is a third reference to
a single decrypted entry. Each `PasswordEntry` carries `val password: String` in clear
(`data/model/PasswordEntry.kt:5-16`).

### 20.3 Why it survives — the singleton

`ui/main/MainViewModel.kt:26-51`: private constructor + `@Volatile private var instance` +
`synchronized` `getInstance`. The doc comment at `:32-39` explains it was made process-wide on
purpose so every screen observes one state.

Consequences, all verifiable from the file:

- **No `onCleared()` override** exists in `MainViewModel` (the class body runs `:26-268` and ends
  with `Factory` at `:257-267`). Nothing releases the entries.
- **Nothing ever empties `_uiState`.** The only write of an empty list is
  `publishEntries(emptyList())` at `:84`, on the no-data-file path. There is no `clear()`, no
  `lock()`, no field reset anywhere in the file.
- Because the instance lives in a `companion object` (`:40-41`), it outlives the Activity and
  every `ViewModelStore`; only **process death** drops it.

**Lifetime of the decrypted entries: from first `loadEntries()` until the process is killed.**
Rotation does not clear it; backgrounding does not clear it; navigating away does not clear it.

### 20.4 Where the master-password `String` is held, and for how long

There is **no field** anywhere holding the master password — it is always a local or a return
value. Full list of holders, with lifetimes:

| Holder | Cite | Lifetime |
|---|---|---|
| `val decryptedPassword` in `loadEntries` | `MainViewModel.kt:89` (used `:96`) | the `viewModelScope.launch` block, `:77-102` |
| `val decryptedPassword` in `saveAndPersist` | `MainViewModel.kt:140` (used `:142`) | the suspend call, `:138-145` |
| Return value of `getDecryptedPassword()` | `MainViewModel.kt:246-254` | until the caller drops the `Result<String>` |
| `val decryptedPassword` in `loadEntryForEdit` | `EntryViewModel.kt:124` (used `:128`) | rest of that coroutine, `:112-140` |
| Parameter `masterPassword` in `saveEntry` → `appendEntryToExistingFile` / `saveEntryWithNewDataFile` | `EntryViewModel.kt:227`, `:283`, `:331` | the whole save coroutine |
| Lambda parameter in `EntryScreen` | `EntryScreen.kt:93-95` | the `onSuccess` call |
| `val decryptedPassword` in `persistEntries` | `CsvImportHost.kt:184` | rest of `persistEntries`, `:181-235` |
| `val currentPassword` in `changePassword` | `PasswordRepository.kt:52` | the `try` block, `:50-91` |

None of these are zeroized — Kotlin `String` cannot be cleared, and no `Arrays.fill` exists in the
module. The longest-lived one is bounded by a single coroutine, which is the one genuinely good
property of the current design: **the master password is not cached, only the entries are.**

### 20.5 Confirmation

- Earlier answer #3 stands: **there is no unlocked state**, only "nav is at `main`" plus
  "`decryptPassword()` returned non-null".
- Earlier answer #4 stands: the plaintext entries are owned by the **process-wide `MainViewModel`
  singleton** and live until process death; nothing is cached to disk in plaintext
  (`JsonStorage.kt` is never called, `tempJsonPath` at `MainViewModel.kt:63-65` is unused).

---

## 21. WINDOWS FORMAT (for cross-platform test vectors)

### 21.1 The file

- Path: `filesDir/passwords.enc` (`MainViewModel.kt:59-61`, `EntryViewModel.kt:252`, `CsvImportHost.kt:183`, `PasswordRepository.kt:71`).
- Written by: `File(outputFile).writeText(gson.toJson(container))` (`SecureStorage.kt:65`).
  Kotlin's `writeText` defaults to **UTF-8**, no BOM, no trailing newline, overwrite in place.
- Read by: `file.readText()` (`SecureStorage.kt:87`, `:118`, `:135`) — also UTF-8 by default.

### 21.2 The container type, verbatim (`SecureStorage.kt:49-52`)

```kotlin
	data class StorageContainer(
		val salt: String,
		val encrypted_data: String
	)
```

JSON field names are therefore exactly **`salt`** and **`encrypted_data`** (snake_case preserved;
Gson uses the JVM field name).

> Watch out: `CryptoService.EncryptedContainer` (`CryptoService.kt:28-31`) uses camelCase
> `encryptedData`, but that type is **in-memory only** — it is never serialized. The on-disk key is
> `encrypted_data` (`SecureStorage.kt:51`). Do not mix the two names up in your vectors.

Expected shape (Gson, default config, `SecureStorage.kt:54`):

```json
{"salt":"<base64url>","encrypted_data":"<base64url>"}
```

**Field order:** Gson reflects over declared fields, so this order is what you will normally see,
but it is not a documented guarantee. Parse **by name**, never by position. There are no
`@SerializedName` annotations anywhere in the model to pin anything down.

### 21.3 Encoding of the two strings

Both are produced with the same flags (`CryptoService.kt:115-116`) and decoded with the same flags
(`:121-122`):

```kotlin
		return EncryptedContainer(
			salt = Base64.encodeToString(salt, Base64.URL_SAFE or Base64.NO_WRAP),
			encryptedData = Base64.encodeToString(token, Base64.URL_SAFE or Base64.NO_WRAP)
		)
```

| Property | Value |
|---|---|
| Alphabet | **URL-safe** (`A-Z a-z 0-9 - _`) — `Base64.URL_SAFE` |
| Line breaks | none — `Base64.NO_WRAP` |
| Padding | **retained** — `Base64.NO_PADDING` is *not* passed |
| Salt length | 16 bytes → 24 base64 chars, ending `==` |
| Token length | `57 + ciphertextLen` bytes, ciphertextLen a multiple of 16 |

So a standard-library decoder must use the **urlsafe** variant **with padding kept**
(`base64.urlsafe_b64decode` in Python, `Base64.getUrlDecoder()` in Java — both accept padding).
The "padding retained" claim is standard `android.util.Base64` behaviour rather than something
provable from this repo → **UNKNOWN until confirmed at runtime**; check the first vault file you
produce (a 24-char salt ending in `==` confirms it).

### 21.4 Token byte layout (after base64-decoding `encrypted_data`)

| Offset | Size | Content | Source |
|---|---|---|---|
| `0` | 1 | version, fixed **`0x80`** | `:22`, `:98` |
| `1` | 8 | timestamp, **big-endian** `uint64` = Unix seconds | `:96`, `:100-102` |
| `9` | 16 | IV (CBC) | `:81-82`, `:103` |
| `25` | n | ciphertext, `n` multiple of 16 | `:90-92`, `:104` |
| `25+n` | 32 | HMAC-SHA256 over bytes `[0, 25+n)` | `:107-112`, `:147-157` |

Minimum accepted size: `57` bytes (`:125`). On decrypt the IV is read at `:145`, ciphertext at
`:148`, tag at `:149`.

### 21.5 Plaintext

UTF-8 JSON **array** of objects, produced by `gson.toJson(entries.map { it.toDict() })`
(`SecureStorage.kt:62`). Each object comes from `PasswordEntry.toDict()`
(`data/model/PasswordEntry.kt:17-28`) and always has these 10 keys:

```
id, resource_name, login, password, change_date, url, email, auth_code, notes, tags
```

`tags` is a JSON array of strings (`:27`). All other values are strings; none are null (the model
has non-null defaults at `:6-15`, so Gson omits nothing). Key order again follows declaration order
but is not guaranteed — parse by name.

### 21.6 Recipe to reproduce a vector from scratch

1. `salt` = 16 random bytes (`CryptoService.kt:33-37`).
2. `mainKey` = PBKDF2-HMAC-SHA256(password, `salt`, 100_000 iters, **32 bytes**) — `:40-45`, `:59`.
3. `hmacKey` = PBKDF2-HMAC-SHA256(password, ASCII `"HMAC_KEY_SALT_0123456789"` (**24 bytes**), 100_000 iters, **32 bytes**) — `:47-52`, `:62`.
4. `combined` = `mainKey[i] XOR hmacKey[i]`, 32 bytes — `:65-69`.
5. `aesKey` = `combined[0..15]` (AES-128); `macKey` = `combined[16..31]` — `:77-78`.
6. `iv` = 16 random bytes; `ct` = **AES-128-CBC + PKCS#7** over UTF-8 plaintext — `:81-92`.
7. `ts` = 8-byte big-endian Unix seconds — `:96-102`.
8. `payload` = `0x80 ‖ ts ‖ iv ‖ ct` — `:97-104`.
9. `tag` = HMAC-SHA256(`macKey`, `payload`); `token` = `payload ‖ tag` — `:107-112`.
10. `json` = `{"salt": b64url(salt), "encrypted_data": b64url(token)}`, UTF-8, no newline — `:114-116`, `SecureStorage.kt:64-65`.

Verification on decrypt: length ≥ 57 (`:125`) → version byte `0x80` (`:128`) → recompute tag and
compare constant-time (`:157-169`) → **then** AES-CBC decrypt (`:171-173`).

### 21.7 Two things I could NOT verify (they will bite your vectors)

1. **How `PBEKeySpec`'s `char[]` becomes bytes.** `deriveKeyBytes` passes `password.toCharArray()`
   (`:41`, `:48`). The `char[]`→octets conversion happens inside the JCE provider, not in this
   repo. For **ASCII passwords every plausible encoding (UTF-8, ASCII, Latin-1) yields identical
   bytes**, so ASCII-only vectors are safe. For non-ASCII (Cyrillic!) passwords the result is
   provider-specific and I have not verified it at runtime → **UNKNOWN**. Verify by encrypting a
   one-entry vault with a Cyrillic master password and re-deriving with both UTF-8 and Latin-1
   bytes in your reference implementation; only one will produce a matching tag.
2. **Base64 padding retention** (see 21.3) → **UNKNOWN** until you inspect a real file.

Also note for your vectors: **there is no KDF identifier, no iteration count and no schema version
anywhere in the file** (container has only `salt` and `encrypted_data`, `SecureStorage.kt:49-52`),
so any cross-platform reader must hardcode `PBKDF2WithHmacSHA256`, 100 000 iterations, 32+32 bytes,
the fixed HMAC salt, AES-128-CBC/PKCS5 and SHA-256 — exactly the constants at
`CryptoService.kt:17-22` and `:49`. If any of them ever change, old files become unreadable with no
way to detect it before decryption fails.

---

## Open questions for the human

1. **Threat model.** Is "convenience unlock" meant to protect against a stranger holding the
   unlocked phone, or against an attacker with physical/forensic access? The current design
   defends against neither, and the answer changes whether you need
   `setUserAuthenticationRequired(true)` + `setUserAuthenticationParameters(...)` or merely a
   UI-level re-lock timer.
2. **Is storing the reversible master password intentional?** `PasswordRepository.changePassword`
   needs the current password to verify input (`PasswordRepository.kt:52-57`), which is why it is
   stored reversibly. If you switch to a verifier (e.g. a second PBKDF2/Argon2 hash), the master
   password no longer needs to be recoverable — is that change acceptable to you, given it
   touches first-time setup and change-password?
3. **What should happen when `passwords.enc` exists but the master password cannot be decrypted**
   (Keystore key lost after a restore, or prefs wiped)? Today: splash loop with `null`, and
   `loadEncrypted` returns an empty list. Is a dedicated recovery/error screen wanted?
4. **Which data-state machine is authoritative?** `DataState` (`AppInitializer.kt:21-65`) or
   `isPasswordSet()` (`SecurePasswordStorage.kt:227-229`)? They are currently unlinked.
5. **Rotation and process-death behaviour** — should the app re-prompt after rotation, after
   `onStop` of N seconds, or never? I marked the current behaviour `UNKNOWN` because it depends on
   nav-back-stack restore; can you run a rotation test on a device and tell me what actually
   happens today? That determines whether your new flag must survive
   configuration changes or deliberately not.
6. **Where should the "unlocked" flag live** — given `MainViewModel` is a process-wide singleton
   (`MainViewModel.kt:40-50`) that also owns the decrypted entries? Is keeping the vault data in
   that singleton acceptable, or should it move behind a separate session object?
7. **Logging.** Can the three plaintext log statements (`SecurePasswordStorage.kt:141`,
   `SplashScreen.kt:128`, `SecureStorage.kt:100`) be removed now, independently of the biometric
   work? They are the cheapest fix in this list.
8. **Backup policy.** Should `allowBackup` stay `true` (`AndroidManifest.xml:6`), and should
   `shared_prefs/` and `passwords.enc` be explicitly excluded in
   `backup_rules.xml` / `data_extraction_rules.xml` (both currently empty of rules)?
9. **PBKDF2 iteration count.** `100_000` (`CryptoService.kt:17`) — is raising it in scope? It
   implies a migration for existing vault files, since the count is not stored in the container
   (`SecureStorage.kt:49-52` has only `salt` and `encrypted_data`).
10. **`BiometricAuthManager`** — should it be reused (and its empty callbacks at
    `BiometricAuthManager.kt:29-39` filled in), or should it be deleted in favour of the inline
    prompt in `ChangePasswordScreen`? Right now there are two competing implementations.
11. **Coroutine/testing versions.** Nobody has pinned `kotlinx-coroutines` in this build. Which
    coroutines version do you want tests to target? I would confirm with
    `./gradlew :app:dependencies --configuration debugUnitTestRuntimeClasspath` before adding
    `kotlinx-coroutines-test`.
12. **Does an existing vault have to survive the change?** If the vault key becomes auth-bound, the
    KeyStore alias `master_password_key` (`SecurePasswordStorage.kt:23`) already exists on installed
    devices in its non-auth-bound form, and an alias cannot be re-created with a different spec. Is
    a migration (new alias + rekey of `passwords.enc`) in scope, or is a wipe acceptable?
13. **Are non-ASCII master passwords in use?** `deriveKeyBytes` passes `password.toCharArray()`
    (`CryptoService.kt:41`) and the `char[]`→bytes step happens inside the JCE provider, which I
    could not verify (21.7). If users may type Cyrillic master passwords, your cross-platform test
    vectors need a runtime-confirmed encoding first.
14. **Should the salt move to master-password setup?** Today it is generated lazily on the first
    vault write (section 16). Generating it next to the master password would make "password set" a
    complete state and remove the `salt == ""` fallbacks at `CsvImportHost.kt:212-216`.
15. **Should CSV export require the master password?** It currently writes every password in clear
    to a user-chosen file with no prompt at all (`CsvExportHost.kt:32-69`). Is that intentional?

---

## Minimal change surface: making "the vault key is only available after user authentication" true

This is a **list only**, not a plan and not an implementation. Ordered by dependency: 1-3 are the
gate itself, 4-8 are the call sites that must cope with "not authenticated yet", 9-13 are the sites
that are *forced* by the gate (without them the gate is decorative), 14-15 are independent.

### The single chokepoint

1. **`data/storage/SecurePasswordStorage.kt:165-225` — `decryptPassword()`.** This is the only
   function in the module that returns the master password. Everything else (section 17) funnels
   through it. Any real gate has to be enforced here or below it.
2. **`data/storage/SecurePasswordStorage.kt:78-88` — the `KeyGenParameterSpec`.**
   `setUserAuthenticationRequired(false)` is at `:87`. Making the key auth-bound is the strongest
   option (the OS, not the app, then enforces the gate), and it requires
   `setUserAuthenticationParameters(...)` and probably `setInvalidatedByBiometricEnrollment(...)`.
   Because an existing alias cannot be re-specced, this also touches the alias constant at `:23`
   and the `containsAlias` check at `:48`.
3. **`data/storage/SecurePasswordStorage.kt:147` and `:190` — `cipher.init(...)`.** If the key
   becomes auth-bound, both `Cipher` initialisations need a `CryptoObject` obtained from a
   successful `BiometricPrompt.authenticate(...)`. `BiometricAuthManager.authenticate()`
   (`BiometricAuthManager.kt:19-51`) already exists for this purpose but is **never called** and its
   three callbacks are empty (`:29-39`); the working prompt lives elsewhere
   (`ChangePasswordScreen.kt:68-102`).

### The six retrieval sites that must handle "locked"

4. **`ui/splash/SplashScreen.kt:126-135`** — today it decrypts the stored password *in order to*
   compare. It is the natural home for the auth step, or it should be reworked to verify by
   attempting a vault decrypt instead of comparing strings.
5. **`ui/main/MainViewModel.kt:89`** — `loadEntries()` decrypts on every call; needs a locked branch.
6. **`ui/main/MainViewModel.kt:140`** — `saveAndPersist()` decrypts on every add/delete; needs a
   locked branch (and a decision: fail, or queue until unlocked).
7. **`ui/main/MainViewModel.kt:246-254`** — `getDecryptedPassword()`; its three callers
   (`EntryScreen.kt:93`, `EntryViewModel.kt:116`, `CsvImportHost.kt:184`) already handle a
   `Result.failure`, so refusing here propagates cleanly.
8. **`data/repository/PasswordRepository.kt:38-40`** — `getCurrentPassword()`, consumed at `:52`
   (compare old password) and `:86` (round-trip verify). This is the one path where the user
   already proves knowledge, so it is the least disruptive to gate.

### Forced consequences — without these the gate changes nothing

9. **`ui/main/MainScreen.kt:136-161`** — the `LaunchedEffect` calls `viewModel.loadEntries()` on
   composition with no check whatsoever. If this keeps running, the entries land in memory
   regardless of the gate.
10. **`ui/main/MainViewModel.kt:53-54` + `ui/main/model/UiState.kt:8-9,13`** — there is no way today
    to empty `allEntries` / `filteredEntries` / `entryToEdit`. A lock that leaves them populated is
    cosmetic. Note `MainViewModel` also has no `onCleared()`.
11. **`ui/csvexport/CsvExportHost.kt:29-77`** (read at `:32`) — exports from memory with no prompt.
    Either gate it, or guarantee memory is cleared on lock.
12. **`data/repository/PasswordRepository.kt:66-83`** — change-password re-encrypts
    `mainViewModel.uiState.value.allEntries` (`:68`). If items 9-10 clear memory on lock, this reads
    an empty list and **overwrites the vault with nothing** (the failure mode of section 14 risk 4).
    These two must be designed together.
13. **Where a lock is triggered — currently no such place exists.** `MainActivity` overrides only
    `onCreate` (`MainActivity.kt:39`) and `onActivityResult` (`:27`); there is no `onStop`/`onPause`
    and no `ProcessLifecycleOwner` (section 11). This is a new hook, not an edit.

### Independent of the gate, but adjacent

14. **`data/storage/SecurePasswordStorage.kt:141`, `ui/splash/SplashScreen.kt:128`,
    `data/storage/SecureStorage.kt:100`** — the three plaintext log statements. They stay a leak
    whether or not you add authentication.
15. **`app/src/main/AndroidManifest.xml:6`** with `res/xml/backup_rules.xml` and
    `res/xml/data_extraction_rules.xml` — both rule files contain no rules (section 19).

### What does *not* need to change

- **`data/encryption/CryptoService.kt`** — the vault file format is unaffected: same PBKDF2, same
  salt, same token layout (section 21). Auth-binding the *Keystore key* does not change the bytes of
  `passwords.enc`.
- **`data/storage/SecureStorage.kt`** signatures — `saveEncryptedWithSalt` / `loadEncrypted`
  (`:56`, `:82`) keep taking a `masterPassword: String`; only the way you obtain that string changes.
- **The navigation graph** (`AppNavHost.kt:35-45`) — a lock can be a re-entry into the existing
  `splash` destination, so no new route is strictly required. A dedicated locked screen would be a
  *choice*, not a necessity.
- **`utils/AppInitializer.kt`** — the four `DataState` values are orthogonal to authentication, but
  see section 5: the state machine is already diverging from `isPasswordSet()` and this change will
  widen the gap.

> The one design trap worth stating plainly: if you gate `decryptPassword()` (items 1-8) but leave
> `MainScreen.kt:136-161` auto-loading (item 9) and never clear `UiState` (item 10), then the
> entries still arrive in memory and `CsvExportHost` still exports them in one tap — the gate would
> be unobservable to an attacker.
