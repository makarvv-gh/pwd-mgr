package com.example.myklyuchik2.ui.splash

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myklyuchik2.R
import com.example.myklyuchik2.ui.theme.MyKlyuchikTheme
import com.example.myklyuchik2.data.storage.MasterPasswordVerifier
import com.example.myklyuchik2.data.storage.SecurePasswordStorage
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.utils.AppInitializer
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * First-run master-password setup.
 *
 * The verifier record created here owns the salt: the record's salt IS the vault's salt from
 * creation onward, so the key derived at unlock time is the same key that opened the vault written
 * at setup time (the anti-lockout invariant).
 *
 * The master password is still stored via [SecurePasswordStorage.initializeWithPassword] ONLY as a
 * transitional measure until the writers move to the session key; that dual write is removed in a
 * later commit.
 *
 * [onPasswordCreated] receives the LIVE 32-byte combined key on success (ownership transfers to the
 * host, which must adopt it or zeroize it) and null when the setup could not be completed. All
 * crypto and file I/O run on [Dispatchers.IO]; the button is disabled while a derivation is in
 * flight so a slow KDF cannot be double-submitted.
 */
@Composable
fun FirstTimeSetupScreen(
    modifier: Modifier = Modifier,
    onPasswordCreated: (ByteArray?) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    // Blocks the button for the whole derive + dual-write sequence.
    var isChecking by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    // Get the context in the composable scope
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        Text(
            text = stringResource(R.string.first_time_title),
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.first_time_app_title),
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp),
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(20.dp))

        Image(
            painter = painterResource(id = R.drawable.splash200),
            contentDescription = stringResource(R.string.first_time_logo_description),
            modifier = Modifier.size(200.dp)
        )
        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.first_time_no_storage),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.first_time_new_file),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.first_time_password_prompt),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(20.dp))

        OutlinedTextField(
            value = password,
            onValueChange = {
                password = it
                isError = false
            },
            label = { Text(stringResource(R.string.first_time_password_label)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(20.dp))

        OutlinedTextField(
            value = confirmPassword,
            onValueChange = {
                confirmPassword = it
                isError = false
            },
            label = { Text(stringResource(R.string.first_time_confirm_label)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            isError = isError,
            supportingText = { if (isError) Text(stringResource(R.string.first_time_password_mismatch)) },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(20.dp))

        Button(
            onClick = {
                if (password != confirmPassword || password.isBlank()) {
                    isError = true
                } else if (!isChecking) {
                    // Every crypto and file write below runs off the UI thread; the button stays
                    // disabled until the sequence finishes so a slow derivation cannot be
                    // double-submitted.
                    isChecking = true
                    val typed = password
                    coroutineScope.launch {
                        // Captured INSIDE the IO block so a cancellation still leaves the key
                        // reachable for zeroization in the finally below (SplashScreen idiom).
                        var pendingKey: ByteArray? = null
                        try {
                            val key = withContext(Dispatchers.IO) {
                                val verifier = MasterPasswordVerifier.getInstance(context)
                                // (a) Fresh salt, persisted record, LIVE key. Null -> nothing written.
                                val created = verifier.createAndDerive(typed)
                                if (created == null) {
                                    return@withContext null
                                }
                                val (record, derivedKey) = created
                                // (b) DUAL WRITE (transitional, removed once the writers use the
                                // session key): keep the reversible stored password working too.
                                val passwordStored = SecurePasswordStorage.getInstance(context)
                                    .initializeWithPassword(typed)
                                if (!passwordStored) {
                                    verifier.clear()
                                    derivedKey.fill(0)
                                    return@withContext null
                                }
                                // (c) First vault write, using the RECORD's salt so the container salt
                                // and the verifier salt are the same bytes for the install's lifetime.
                                val vaultPath = File(context.filesDir, "passwords.enc").absolutePath
                                try {
                                    SecureStorage.createEncryptedWithKey(
                                        emptyList(),
                                        derivedKey,
                                        vaultPath,
                                        record.salt
                                    )
                                } catch (e: Exception) {
                                    verifier.clear()
                                    SecurePasswordStorage.getInstance(context).resetStoredPassword()
                                    derivedKey.fill(0)
                                    return@withContext null
                                }
                                // Register for zeroization BEFORE the marker write: if it throws,
                                // the outer finally must still reach this key.
                                pendingKey = derivedKey
                                // (d) Everything durable succeeded: this launch skips setup next time.
                                AppInitializer.markAppInitialized(context)
                                // (e) Hand the live key back to the main thread.
                                derivedKey
                            }
                            if (key == null) {
                                isError = true
                            } else {
                                // Ownership passes to the host FIRST, which adopts or zeroizes it.
                                pendingKey = null
                                onPasswordCreated(key)
                            }
                        } finally {
                            // Never handed over (failure or cancellation) -> zeroize here.
                            pendingKey?.fill(0)
                            isChecking = false
                        }
                    }
                }
            },
            enabled = !isChecking,
            modifier = Modifier.fillMaxWidth(0.8f)
        ) {
            Text(stringResource(R.string.first_time_create))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun FirstTimeSetupScreenPreview() {
    MyKlyuchikTheme {
        FirstTimeSetupScreen(onPasswordCreated = {})
    }
}
