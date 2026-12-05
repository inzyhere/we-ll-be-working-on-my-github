package com.inzyhere.universalvideoextractor

import android.app.Activity
import android.os.Bundle
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.FirebaseAuthMultiFactorException
import com.google.firebase.auth.MultiFactorResolver
import com.google.firebase.auth.PhoneMultiFactorGenerator
import com.google.firebase.auth.PhoneMultiFactorInfo
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Mobster authentication entry point. Phone OTP is the canonical account
 * identity; username/password is linked as a second credential on that same
 * Firebase UID. Google remains an optional provider.
 */
class MobsterAuthenticationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MobsterAppTheme {
                MobsterAuthenticationScreen(
                    initialSetup = intent.getBooleanExtra("mobster.complete.setup", false),
                    onComplete = {
                        MobsterCloudInteractions.completePendingAction(this@MobsterAuthenticationActivity, intent)
                        setResult(RESULT_OK)
                        finish()
                    },
                    onCancel = { finish() }
                )
            }
        }
    }
}

private enum class AuthPage { HOME, PHONE, OTP, USERNAME, SETUP, EMAIL_PENDING, LINK_PHONE, LINK_PHONE_OTP, RESET_PHONE, RESET_OTP, RESET_PASSWORD, MFA_OTP }

private fun firebaseAuthErrorMessage(failure: Exception, fallback: String): String {
    val code = (failure as? com.google.firebase.auth.FirebaseAuthException)?.errorCode.orEmpty()
    return when (code) {
        "ERROR_OPERATION_NOT_ALLOWED" ->
            "Phone sign-in is disabled for Mobster's Firebase project. The project owner must enable Authentication > Sign-in method > Phone in Firebase Console, then retry."
        "ERROR_INVALID_PHONE_NUMBER" ->
            "That phone number is invalid. Include the country code, for example +91."
        "ERROR_TOO_MANY_REQUESTS" ->
            "Too many verification attempts. Wait a while before requesting another code."
        "ERROR_QUOTA_EXCEEDED" ->
            "Firebase SMS quota has been reached. Try again later."
        "ERROR_APP_NOT_AUTHORIZED" ->
            "This app is not authorized for Firebase Phone Authentication. Check the Android package name and SHA fingerprints in Firebase project settings."
        else -> failure.localizedMessage ?: fallback
    }
}

private fun usernameAuthAlias(username: String): String {
    val normalized = username.trim().removePrefix("@").lowercase()
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(normalized.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    // This is a non-deliverable Firebase email alias, not a user's contact email.
    return "$digest@auth.mobster.app"
}

@Composable
private fun MobsterAuthenticationScreen(initialSetup: Boolean, onComplete: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    val auth = remember { FirebaseAuth.getInstance() }
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(if (initialSetup) AuthPage.SETUP else AuthPage.HOME) }
    var phone by remember { mutableStateOf("+91") }
    var otp by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var contactEmail by remember { mutableStateOf("") }
    var resetPassword by remember { mutableStateOf("") }
    var confirmResetPassword by remember { mutableStateOf("") }
    var verificationId by remember { mutableStateOf<String?>(null) }
    var mfaResolver by remember { mutableStateOf<MultiFactorResolver?>(null) }
    var mfaResetMode by remember { mutableStateOf(false) }
    var resendToken by remember { mutableStateOf<PhoneAuthProvider.ForceResendingToken?>(null) }
    var linkPhoneMode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var passwordVisible by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var emailResendUntil by remember { mutableLongStateOf(0L) }
    var emailResendSeconds by remember { mutableIntStateOf(0) }

    LaunchedEffect(initialSetup) {
        if (initialSetup) {
            val current = auth.currentUser ?: return@LaunchedEffect
            runCatching { MobsterApi.myProfile(expectedUid = current.uid) }.getOrNull()?.let { profile ->
                username = profile.optString("username")
                displayName = profile.optString("displayName")
                contactEmail = current.email.orEmpty()
            }
        }
    }

    LaunchedEffect(page) {
        if (page == AuthPage.SETUP && contactEmail.isBlank()) {
            contactEmail = auth.currentUser?.email.orEmpty()
        }
    }

    LaunchedEffect(emailResendUntil) {
        while (emailResendUntil > System.currentTimeMillis()) {
            emailResendSeconds = ((emailResendUntil - System.currentTimeMillis() + 999) / 1000).toInt()
            delay(1000)
        }
        emailResendSeconds = 0
    }

    suspend fun finishAuthenticatedUser() {
        val user = auth.currentUser ?: throw IllegalStateException("Firebase did not return an authenticated account.")
        MobsterApi.syncPrivateAccountProfile(expectedUid = user.uid)
        val profile = try {
            MobsterApi.myProfile(expectedUid = user.uid)
        } catch (failure: Exception) {
            if (failure.localizedMessage.orEmpty().contains("Claim a username", ignoreCase = true)) {
                page = AuthPage.SETUP
                return
            }
            throw failure
        }
        if (profile.optString("username").isBlank()) page = AuthPage.SETUP else {
            runCatching { MobsterPushRegistration.registerCurrentToken(context) }
            onComplete()
        }
    }

    suspend fun completeVerifiedEmailSetup() {
        val user = auth.currentUser ?: throw IllegalStateException("Your verified session expired. Sign in again.")
        user.reload().await()
        val refreshed = auth.currentUser ?: throw IllegalStateException("Your account session expired.")
        val normalizedEmail = contactEmail.trim().lowercase()
        if (!refreshed.isEmailVerified || !refreshed.email.equals(normalizedEmail, ignoreCase = true)) {
            throw IllegalStateException("Your email is not verified yet. Open the verification message, then try again.")
        }
        refreshed.getIdToken(true).await()
        MobsterApi.bindVerifiedContactEmail(expectedUid = refreshed.uid)
        val emailCredential = EmailAuthProvider.getCredential(normalizedEmail, password)
        if (refreshed.providerData.none { it.providerId == EmailAuthProvider.PROVIDER_ID }) {
            try {
                refreshed.linkWithCredential(emailCredential).await()
            } catch (linkFailure: Exception) {
                refreshed.updatePassword(password).await()
            }
        } else {
            refreshed.updatePassword(password).await()
        }
        val credentialUser = auth.currentUser
            ?: throw IllegalStateException("Your account session expired. Sign in again.")
        credentialUser.reload().await()
        if (auth.currentUser?.providerData?.none { it.providerId == EmailAuthProvider.PROVIDER_ID } != false) {
            throw IllegalStateException("Firebase could not enable email/password sign-in. Sign in again and retry account setup.")
        }
        auth.currentUser?.getIdToken(true)?.await()
        val clean = username.trim().removePrefix("@").lowercase()
        MobsterApi.claimUsername(clean, expectedUid = refreshed.uid)
        MobsterApi.enrollUsernamePassword(clean, password, expectedUid = refreshed.uid)
        MobsterApi.syncPrivateAccountProfile(expectedUid = refreshed.uid)
        MobsterApi.updateProfile(
            displayName.trim().ifBlank { clean },
            "", "private", false, expectedUid = refreshed.uid
        )
        runCatching { MobsterPushRegistration.registerCurrentToken(context) }
        onComplete()
    }

    suspend fun linkVerifiedPhone(credential: PhoneAuthCredential) {
        val user = auth.currentUser ?: throw IllegalStateException("Sign in before linking a phone number.")
        user.linkWithCredential(credential).await()
        linkPhoneMode = false
        page = AuthPage.SETUP
    }

    suspend fun completePhoneSignIn(credential: PhoneAuthCredential, forReset: Boolean) {
        val result = auth.signInWithCredential(credential).await()
        val isNew = result.additionalUserInfo?.isNewUser == true
        if (forReset) {
            if (isNew) {
                result.user?.delete()?.await()
                throw IllegalStateException("That phone number is not linked to an existing Mobster account.")
            }
            page = AuthPage.RESET_PASSWORD
            return
        }
        finishAuthenticatedUser()
    }

    suspend fun finishMfaResolvedSignIn() {
        mfaResolver = null
        if (mfaResetMode) {
            mfaResetMode = false
            page = AuthPage.RESET_PASSWORD
        } else {
            finishAuthenticatedUser()
        }
    }

    fun beginMfaChallenge(exception: FirebaseAuthMultiFactorException) {
        val resolver = exception.resolver
        val hint = resolver.hints.filterIsInstance<PhoneMultiFactorInfo>().firstOrNull()
        val host = activity
        if (hint == null || host == null) {
            error = "This account requires a second factor that this app cannot verify."
            return
        }
        mfaResolver = resolver
        busy = true
        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                scope.launch {
                    try {
                        val activeResolver = mfaResolver
                            ?: throw IllegalStateException("The security challenge expired. Sign in again.")
                        activeResolver.resolveSignIn(PhoneMultiFactorGenerator.getAssertion(credential)).await()
                        finishMfaResolvedSignIn()
                    } catch (failure: Exception) {
                        error = firebaseAuthErrorMessage(failure, "Second-factor verification failed.")
                    } finally { busy = false }
                }
            }
            override fun onVerificationFailed(exception: com.google.firebase.FirebaseException) {
                busy = false
                error = firebaseAuthErrorMessage(exception, "Could not send the security code.")
            }
            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                verificationId = id
                resendToken = token
                page = AuthPage.MFA_OTP
                busy = false
            }
        }
        val options = PhoneAuthOptions.newBuilder(auth)
            .setMultiFactorHint(hint)
            .setMultiFactorSession(resolver.session)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(host)
            .setCallbacks(callbacks)
            .build()
        PhoneAuthProvider.verifyPhoneNumber(options)
    }

    fun resendMfaChallenge() {
        val resolver = mfaResolver
        val hint = resolver?.hints?.filterIsInstance<PhoneMultiFactorInfo>()?.firstOrNull()
        val host = activity
        if (resolver == null || hint == null || host == null) {
            error = "The security challenge expired. Sign in again."
            return
        }
        busy = true
        error = null
        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                scope.launch {
                    try {
                        resolver.resolveSignIn(PhoneMultiFactorGenerator.getAssertion(credential)).await()
                        finishMfaResolvedSignIn()
                    } catch (failure: Exception) {
                        error = firebaseAuthErrorMessage(failure, "Second-factor verification failed.")
                    } finally { busy = false }
                }
            }
            override fun onVerificationFailed(exception: com.google.firebase.FirebaseException) {
                busy = false
                error = firebaseAuthErrorMessage(exception, "Could not resend the security code.")
            }
            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                verificationId = id
                resendToken = token
                page = AuthPage.MFA_OTP
                busy = false
            }
        }
        val optionsBuilder = PhoneAuthOptions.newBuilder(auth)
            .setMultiFactorHint(hint)
            .setMultiFactorSession(resolver.session)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(host)
            .setCallbacks(callbacks)
        resendToken?.let(optionsBuilder::setForceResendingToken)
        PhoneAuthProvider.verifyPhoneNumber(optionsBuilder.build())
    }

    fun verifyOtp(forReset: Boolean) {
        val id = verificationId
        if (id.isNullOrBlank() || otp.length !in 4..8) {
            error = "Enter the verification code."
            return
        }
        busy = true
        error = null
        scope.launch {
            try {
                val credential = PhoneAuthProvider.getCredential(id, otp.trim())
                if (linkPhoneMode) {
                    linkVerifiedPhone(credential)
                } else {
                    try { completePhoneSignIn(credential, forReset) }
                    catch (mfa: FirebaseAuthMultiFactorException) {
                        mfaResetMode = forReset
                        beginMfaChallenge(mfa)
                    }
                }
            } catch (failure: Exception) {
                error = firebaseAuthErrorMessage(failure, "The verification code is invalid or expired.")
            } finally { busy = false }
        }
    }

    fun sendOtp(forReset: Boolean) {
        val host = activity
        if (host == null) { error = "Authentication is unavailable in this screen."; return }
        val normalized = phone.filter { it.isDigit() || it == '+' }
        if (!normalized.matches(Regex("^\\+[1-9][0-9]{7,14}$"))) {
            error = "Enter a valid phone number with country code."
            return
        }
        busy = true
        error = null
        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                scope.launch {
                    try {
                        if (linkPhoneMode) {
                            linkVerifiedPhone(credential)
                        } else {
                            try { completePhoneSignIn(credential, forReset) }
                            catch (mfa: FirebaseAuthMultiFactorException) {
                                mfaResetMode = forReset
                                beginMfaChallenge(mfa)
                            }
                        }
                    } catch (failure: Exception) {
                        error = firebaseAuthErrorMessage(failure, "Phone verification failed.")
                    } finally { busy = false }
                }
            }
            override fun onVerificationFailed(exception: com.google.firebase.FirebaseException) {
                busy = false
                error = firebaseAuthErrorMessage(exception, "Could not send a verification code.")
            }
            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                verificationId = id
                resendToken = token
                page = if (forReset) AuthPage.RESET_OTP else if (linkPhoneMode) AuthPage.LINK_PHONE_OTP else AuthPage.OTP
                busy = false
            }
        }
        val builder = PhoneAuthOptions.newBuilder(auth)
            .setPhoneNumber(normalized)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(host)
            .setCallbacks(callbacks)
        if (resendToken != null) builder.setForceResendingToken(resendToken!!)
        PhoneAuthProvider.verifyPhoneNumber(builder.build())
    }

    fun runTask(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { block() }
            catch (failure: Exception) { error = firebaseAuthErrorMessage(failure, "Authentication failed.") }
            finally { busy = false }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                error = null
                page = when (page) {
                    AuthPage.HOME -> AuthPage.HOME
                    AuthPage.PHONE, AuthPage.USERNAME -> AuthPage.HOME
                    AuthPage.OTP -> AuthPage.PHONE
                    AuthPage.SETUP -> AuthPage.HOME
                    AuthPage.EMAIL_PENDING -> AuthPage.SETUP
                    AuthPage.LINK_PHONE -> AuthPage.SETUP
                    AuthPage.LINK_PHONE_OTP -> AuthPage.LINK_PHONE
                    AuthPage.RESET_PHONE -> AuthPage.USERNAME
                    AuthPage.RESET_OTP -> AuthPage.RESET_PHONE
                    AuthPage.RESET_PASSWORD -> AuthPage.RESET_OTP
                    AuthPage.MFA_OTP -> AuthPage.USERNAME
                }
                if (page == AuthPage.HOME) onCancel()
            }) { Icon(Icons.Outlined.ArrowBack, contentDescription = "Back") }
            Text("Mobster", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Text(
            when (page) {
                AuthPage.HOME -> "Your videos. Your people. One account."
                AuthPage.PHONE -> "Continue with your phone"
                AuthPage.OTP -> "Verify your number"
                AuthPage.USERNAME -> "Log in to Mobster"
                AuthPage.SETUP -> "Create your Mobster profile"
                AuthPage.EMAIL_PENDING -> "Verify your contact email"
                AuthPage.LINK_PHONE -> "Verify your phone number"
                AuthPage.LINK_PHONE_OTP -> "Verify your phone number"
                AuthPage.RESET_PHONE -> "Recover your account"
                AuthPage.RESET_OTP -> "Verify it's you"
                AuthPage.RESET_PASSWORD -> "Choose a new password"
                AuthPage.MFA_OTP -> "Verify your sign-in"
            },
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            when (page) {
                AuthPage.HOME -> "Your saved videos, watch history and feed activity sync securely with your Mobster account across devices."
                AuthPage.PHONE -> "We'll send a one-time verification code by SMS."
                AuthPage.OTP, AuthPage.RESET_OTP -> "Enter the code sent to $phone."
                AuthPage.USERNAME -> "Use your Mobster username and password."
                AuthPage.SETUP -> "Add a private contact email and verify it. Your phone remains available for account recovery; your email is never shown on your public profile."
                AuthPage.EMAIL_PENDING -> "Open the verification email we sent. After confirming it, return here and tap I’ve verified my email."
                AuthPage.LINK_PHONE, AuthPage.LINK_PHONE_OTP -> "Verify a mobile number so you can recover your account if you forget your password."
                AuthPage.RESET_PHONE -> "Enter the verified phone number connected to your account."
                AuthPage.RESET_PASSWORD -> "Your phone is verified. Set a new password for your account."
                AuthPage.MFA_OTP -> "Enter the second-factor code sent to your enrolled phone number."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        when (page) {
            AuthPage.HOME -> {
                Button(onClick = { page = AuthPage.PHONE }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.PhoneAndroid, contentDescription = null)
                    Text("  Continue with phone")
                }
                OutlinedButton(onClick = {
                    runTask {
                        val user = try {
                            MobsterBackend.signIn(context)
                        } catch (mfa: FirebaseAuthMultiFactorException) {
                            beginMfaChallenge(mfa)
                            return@runTask
                        }
                        MobsterApi.syncPrivateAccountProfile(expectedUid = user.uid)
                        val profile = try {
                            MobsterApi.myProfile(expectedUid = user.uid)
                        } catch (failure: Exception) {
                            if (failure.localizedMessage.orEmpty().contains("Claim a username", ignoreCase = true)) {
                                page = AuthPage.SETUP
                                return@runTask
                            }
                            throw failure
                        }
                        if (profile.optString("username").isBlank()) page = AuthPage.SETUP else onComplete()
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Continue with Google") }
                OutlinedButton(onClick = { page = AuthPage.USERNAME }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Lock, contentDescription = null)
                    Text("  Log in with username")
                }
            }
            AuthPage.PHONE, AuthPage.RESET_PHONE, AuthPage.LINK_PHONE -> {
                OutlinedTextField(phone, { next -> phone = next.take(16); resendToken = null; verificationId = null }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Phone number with country code") },
                    placeholder = { Text("+91 9876543210") })
                Button(onClick = { linkPhoneMode = page == AuthPage.LINK_PHONE; sendOtp(page == AuthPage.RESET_PHONE) },
                    modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Send verification code") }
            }
            AuthPage.OTP, AuthPage.RESET_OTP, AuthPage.LINK_PHONE_OTP, AuthPage.MFA_OTP -> {
                OutlinedTextField(otp, { otp = it.filter(Char::isDigit).take(8) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Verification code") })
                Button(onClick = {
                    if (page == AuthPage.MFA_OTP) {
                        val id = verificationId
                        val resolver = mfaResolver
                        if (id.isNullOrBlank() || resolver == null || otp.length !in 4..8) {
                            error = "Enter the second-factor verification code."
                        } else runTask {
                            val credential = PhoneAuthProvider.getCredential(id, otp.trim())
                            resolver.resolveSignIn(PhoneMultiFactorGenerator.getAssertion(credential)).await()
                            finishMfaResolvedSignIn()
                        }
                    } else verifyOtp(page == AuthPage.RESET_OTP)
                },
                    modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Verify and continue") }
                TextButton(onClick = { if (page == AuthPage.MFA_OTP) resendMfaChallenge() else sendOtp(page == AuthPage.RESET_OTP) }, enabled = !busy) { Text("Resend code") }
            }
            AuthPage.USERNAME -> {
                OutlinedTextField(username, { username = it.take(20) }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Username") }, placeholder = { Text("@username") })
                OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Password") },
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(if (passwordVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, "Show password")
                    } })
                Button(onClick = {
                    val clean = username.trim().removePrefix("@").lowercase()
                    if (!clean.matches(Regex("^[a-z0-9][a-z0-9_]{1,18}[a-z0-9]$")) || password.isBlank()) {
                        error = "Enter a valid username and password."
                    } else runTask {
                        val user = try {
                            val firebaseEmail = try {
                                MobsterApi.exchangeUsernamePassword(clean, password)
                            } catch (serverFailure: Exception) {
                                val message = serverFailure.localizedMessage.orEmpty()
                                // Only an un-enrolled legacy account receives the generic credential failure.
                                // Network, throttling, MFA and server errors must never fall back silently.
                                if (!message.equals("Username or password is incorrect.", ignoreCase = true)) throw serverFailure
                                null
                            }
                            if (firebaseEmail != null) {
                                auth.signInWithEmailAndPassword(firebaseEmail, password).await().user
                                    ?: throw IllegalStateException("Could not sign in.")
                            } else {
                                auth.signInWithEmailAndPassword(usernameAuthAlias(clean), password).await().user
                                    ?: throw IllegalStateException("Could not sign in.")
                            }
                        } catch (mfa: FirebaseAuthMultiFactorException) {
                            beginMfaChallenge(mfa)
                            return@runTask
                        }
                        MobsterApi.syncPrivateAccountProfile(expectedUid = user.uid)
                        val profile = try {
                            MobsterApi.myProfile(expectedUid = user.uid)
                        } catch (failure: Exception) {
                            if (failure.localizedMessage.orEmpty().contains("Claim a username", ignoreCase = true)) {
                                username = clean
                                page = AuthPage.SETUP
                                return@runTask
                            }
                            throw failure
                        }
                        if (profile.optString("username").isBlank()) {
                            username = clean
                            page = AuthPage.SETUP
                        } else {
                            runCatching { MobsterPushRegistration.registerCurrentToken(context) }
                            onComplete()
                        }
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Log in") }
                TextButton(onClick = { page = AuthPage.RESET_PHONE; error = null }) { Text("Forgot password?") }
                TextButton(onClick = { page = AuthPage.PHONE; error = null }) { Text("Sign up with phone instead") }
                if (error?.contains("second-factor", ignoreCase = true) == true) {
                    TextButton(onClick = { page = AuthPage.HOME; error = null }) {
                        Text("Continue with phone or Google")
                    }
                }
            }
            AuthPage.SETUP -> {
                val phoneLinked = auth.currentUser?.providerData?.any { it.providerId == "phone" } == true
                if (!phoneLinked) {
                    Text("A verified phone number is required for account recovery.")
                    OutlinedButton(onClick = { linkPhoneMode = true; page = AuthPage.LINK_PHONE }, modifier = Modifier.fillMaxWidth()) {
                        Text("Verify phone number")
                    }
                }
                OutlinedTextField(displayName, { displayName = it.take(40) }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Display name") })
                OutlinedTextField(username, { username = it.take(20) }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Username") }, placeholder = { Text("@username") })
                OutlinedTextField(contactEmail, { contactEmail = it.take(254).trim() }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Private contact email") }, placeholder = { Text("you@example.com") })
                Text("This email is used for account security and verification. It is not displayed on your public profile.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Create password (10+ characters)") },
                    visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(confirmPassword, { confirmPassword = it }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Confirm password") },
                    visualTransformation = PasswordVisualTransformation())
                Button(onClick = {
                    val clean = username.trim().removePrefix("@").lowercase()
                    when {
                        auth.currentUser?.providerData?.none { it.providerId == "phone" } != false -> error = "Verify a phone number before creating your account."
                        !clean.matches(Regex("^[a-z0-9][a-z0-9_]{1,18}[a-z0-9]$")) -> error = "Username must be 3–20 letters, numbers or underscores."
                        !contactEmail.trim().matches(Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) -> error = "Enter a valid contact email address."
                        password.length < 10 -> error = "Use a password with at least 10 characters."
                        password != confirmPassword -> error = "Passwords do not match."
                        else -> runTask {
                            val user = auth.currentUser ?: throw IllegalStateException("Your verified session expired. Sign in again.")
                            if (user.isEmailVerified && user.email.equals(contactEmail.trim(), ignoreCase = true)) {
                                completeVerifiedEmailSetup()
                            } else {
                                user.verifyBeforeUpdateEmail(contactEmail.trim()).await()
                                emailResendUntil = System.currentTimeMillis() + 60_000L
                                page = AuthPage.EMAIL_PENDING
                            }
                        }
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Verify email and continue") }
            }
            AuthPage.EMAIL_PENDING -> {
                Text("Verification sent to $contactEmail", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = {
                    runTask { completeVerifiedEmailSetup() }
                }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("I've verified my email") }
                TextButton(onClick = {
                    runTask {
                        val user = auth.currentUser ?: throw IllegalStateException("Sign in again to resend verification.")
                        user.verifyBeforeUpdateEmail(contactEmail.trim()).await()
                        emailResendUntil = System.currentTimeMillis() + 60_000L
                    }
                }, enabled = !busy && emailResendSeconds == 0) {
                    Text(if (emailResendSeconds > 0) "Resend in ${emailResendSeconds}s" else "Resend verification email")
                }
                TextButton(onClick = {
                    page = AuthPage.SETUP
                    error = null
                }, enabled = !busy) { Text("Change email address") }
            }
            AuthPage.RESET_PASSWORD -> {
                OutlinedTextField(resetPassword, { resetPassword = it }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("New password (8+ characters)") },
                    visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(confirmResetPassword, { confirmResetPassword = it }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Confirm new password") },
                    visualTransformation = PasswordVisualTransformation())
                Button(onClick = {
                    when {
                        resetPassword.length < 8 -> error = "Use a password with at least 8 characters."
                        resetPassword != confirmResetPassword -> error = "Passwords do not match."
                        else -> runTask {
                            val user = auth.currentUser ?: throw IllegalStateException("Your verified session expired.")
                            MobsterApi.updateUsernamePasswordCredential(resetPassword, expectedUid = user.uid)
                            user.updatePassword(resetPassword).await()
                            runCatching { MobsterPushRegistration.registerCurrentToken(context) }
                            onComplete()
                        }
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Reset password") }
            }
        }

        if (busy) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        Spacer(Modifier.height(12.dp))
    }
}
