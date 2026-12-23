package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.example.ui.components.SparkMeetLogoBadge
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.R
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.launch

private const val TAG = "SparkAuth"

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun extractGoogleIdToken(credential: Credential): String? {
    if (credential is GoogleIdTokenCredential) return credential.idToken
    if (credential is CustomCredential) {
        try {
            val parsed = GoogleIdTokenCredential.createFrom(credential.data)
            if (parsed.idToken.isNotBlank()) return parsed.idToken
        } catch (_: Exception) {}
        val bundle = credential.data
        return bundle.getString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID_TOKEN")
            ?: bundle.getString("id_token")
            ?: bundle.getString("idToken")
    }
    return null
}

@Composable
fun AuthScreen(
    isLoading: Boolean,
    onSignInWithIdToken: (String, (Boolean, String?) -> Unit) -> Unit,
    onShowMessage: (String) -> Unit,
    onAuthSuccess: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var localBusy by remember { mutableStateOf(false) }

    val webClientId = remember(context) {
        runCatching { context.getString(R.string.default_web_client_id) }.getOrDefault("")
    }
    val activity = remember(context) { context.findActivity() }
    val targetContext = activity ?: context

    val legacySignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            try {
                val account = GoogleSignIn.getSignedInAccountFromIntent(result.data)
                    .getResult(ApiException::class.java)
                val idToken = account?.idToken
                if (!idToken.isNullOrBlank()) {
                    onSignInWithIdToken(idToken) { ok, err ->
                        localBusy = false
                        if (ok) onAuthSuccess()
                        else onShowMessage(err ?: "Google sign-in failed.")
                    }
                } else {
                    localBusy = false
                    onShowMessage("Could not verify Google account. Please try again.")
                }
            } catch (e: ApiException) {
                localBusy = false
                if (e.statusCode != 12501 && e.statusCode != 12502) {
                    onShowMessage("Google sign-in error (${e.statusCode}).")
                }
            }
        } else {
            localBusy = false
        }
    }

    fun launchLegacyFallback() {
        if (webClientId.isBlank()) {
            localBusy = false
            onShowMessage("Google Sign-In configuration missing.")
            return
        }
        try {
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(webClientId)
                .requestEmail()
                .build()
            val client = GoogleSignIn.getClient(targetContext, gso)
            client.signOut().addOnCompleteListener {
                legacySignInLauncher.launch(client.signInIntent)
            }
        } catch (e: Exception) {
            localBusy = false
            onShowMessage("Unable to open Google Sign-In on this device.")
        }
    }

    fun startGoogleSignIn() {
        if (webClientId.isBlank()) {
            onShowMessage("Google Sign-In is not configured.")
            return
        }
        val credentialManager = CredentialManager.create(targetContext)
        scope.launch {
            localBusy = true
            try {
                val option = GetSignInWithGoogleOption.Builder(webClientId).build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(option)
                    .build()
                val response = credentialManager.getCredential(targetContext, request)
                val idToken = extractGoogleIdToken(response.credential)
                if (!idToken.isNullOrBlank()) {
                    onSignInWithIdToken(idToken) { ok, err ->
                        localBusy = false
                        if (ok) onAuthSuccess()
                        else onShowMessage(err ?: "Sign-in failed.")
                    }
                } else {
                    launchLegacyFallback()
                }
            } catch (e: GetCredentialCancellationException) {
                localBusy = false
            } catch (e: NoCredentialException) {
                Log.w(TAG, "No credential via CredentialManager, trying GoogleSignInClient fallback")
                launchLegacyFallback()
            } catch (e: Exception) {
                Log.w(TAG, "CredentialManager error: ${e.message}, trying fallback")
                launchLegacyFallback()
            }
        }
    }

    val busy = isLoading || localBusy

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("auth_screen")
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .background(
                    androidx.compose.ui.graphics.Brush.radialGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
            ) {
                SparkMeetLogoBadge(
                    size = 98.dp,
                    cornerRadius = 26.dp,
                    contentDescription = "SparkMeet Logo"
                )

                Spacer(modifier = Modifier.height(26.dp))

                Text(
                    text = "Welcome to ${stringResource(R.string.app_name)}",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Genuine connections, refined matches, and private real-time conversations.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(34.dp))

                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Button(
                            onClick = { startGoogleSignIn() },
                            enabled = !busy,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondary,
                                contentColor = MaterialTheme.colorScheme.onSecondary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .testTag("google_signin_button")
                        ) {
                            if (busy) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.onSecondary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                            } else {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_google),
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Continue with Google",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.VerifiedUser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Verified Google sign-in • Private & secure",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Your account and privacy stay protected with Firebase Auth.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
