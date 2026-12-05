package com.inzyhere.universalvideoextractor

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.PhoneMultiFactorGenerator
import com.google.firebase.auth.PhoneMultiFactorInfo
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

@Composable
fun MobsterTwoFactorSection() {
    val context = LocalContext.current
    val activity = context as? Activity
    val auth = remember { FirebaseAuth.getInstance() }
    val scope = rememberCoroutineScope()
    var observedUser by remember { mutableStateOf(auth.currentUser) }
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { observedUser = it.currentUser }
        val tokenListener = FirebaseAuth.IdTokenListener { observedUser = it.currentUser }
        auth.addAuthStateListener(listener)
        auth.addIdTokenListener(tokenListener)
        onDispose {
            auth.removeAuthStateListener(listener)
            auth.removeIdTokenListener(tokenListener)
        }
    }
    val uid = observedUser?.uid
    val user = observedUser
    val hasVerifiedContactEmail = user?.isEmailVerified == true &&
        user.email?.endsWith("@auth.mobster.app", ignoreCase = true) != true
    var enabled by remember(uid) {
        mutableStateOf(user?.multiFactor?.enrolledFactors?.any { it is PhoneMultiFactorInfo } == true)
    }
    var phone by remember(uid) { mutableStateOf("+91") }
    var otp by remember(uid) { mutableStateOf("") }
    var verificationId by remember(uid) { mutableStateOf<String?>(null) }
    var resendToken by remember(uid) { mutableStateOf<PhoneAuthProvider.ForceResendingToken?>(null) }
    var showOtp by remember(uid) { mutableStateOf(false) }
    var busy by remember(uid) { mutableStateOf(false) }
    var message by remember(uid) { mutableStateOf<String?>(null) }
    var failure by remember(uid) { mutableStateOf<String?>(null) }

    fun sendEnrollmentCode(forceResend: Boolean) {
        val expectedUid = uid
        val host = activity
        val normalized = phone.filter { it.isDigit() || it == '+' }
        if (expectedUid == null || host == null) {
            failure = "Sign in before enabling two-factor authentication."
            return
        }
        if (!normalized.matches(Regex("^\\+[1-9][0-9]{7,14}$"))) {
            failure = "Enter a valid phone number with country code."
            return
        }
        if (normalized == auth.currentUser?.phoneNumber) {
            failure = "Use a different phone number from the one linked for sign-in."
            return
        }
        busy = true
        failure = null
        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: com.google.firebase.auth.PhoneAuthCredential) {
                scope.launch {
                    try {
                        val current = auth.currentUser
                            ?: throw IllegalStateException("Sign in again.")
                        if (current.uid != expectedUid) throw IllegalStateException("The signed-in account changed.")
                        current.multiFactor.enroll(
                            PhoneMultiFactorGenerator.getAssertion(credential),
                            "Mobster phone"
                        ).await()
                        enabled = true
                        showOtp = false
                        message = "Two-factor authentication enabled."
                    } catch (error: Exception) {
                        failure = error.localizedMessage ?: "Could not enable two-factor authentication."
                    } finally { busy = false }
                }
            }

            override fun onVerificationFailed(error: com.google.firebase.FirebaseException) {
                busy = false
                failure = error.localizedMessage ?: "Could not send the verification code."
            }

            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                verificationId = id
                resendToken = token
                showOtp = true
                busy = false
            }
        }
        scope.launch {
            try {
                val current = auth.currentUser
                    ?: throw IllegalStateException("Sign in again.")
                if (current.uid != expectedUid) throw IllegalStateException("The signed-in account changed.")
                val session = current.multiFactor.session.await()
                val builder = PhoneAuthOptions.newBuilder(auth)
                    .setPhoneNumber(normalized)
                    .setTimeout(60L, TimeUnit.SECONDS)
                    .setActivity(host)
                    .setMultiFactorSession(session)
                    .setCallbacks(callbacks)
                if (forceResend) resendToken?.let(builder::setForceResendingToken)
                PhoneAuthProvider.verifyPhoneNumber(builder.build())
            } catch (error: Exception) {
                busy = false
                failure = error.localizedMessage ?: "Could not start two-factor enrollment."
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
        Text("Two-factor authentication", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
        Text(
            when {
                uid == null -> "Sign in to manage two-factor authentication."
                enabled -> "A second verification step is enabled for this account."
                !hasVerifiedContactEmail -> "Firebase requires a verified email for SMS two-factor authentication. Add and verify your private contact email in Account & settings; the old Mobster username alias cannot receive email."
                else -> "Add a second verification step to protect your account."
            },
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (uid == null || (!enabled && !hasVerifiedContactEmail)) {
            // Firebase MFA enrollment is unavailable until the account has a verified contact email.
        } else if (enabled) {
            OutlinedButton(
                onClick = {
                    val expectedUid = uid ?: return@OutlinedButton
                    busy = true
                    failure = null
                    scope.launch {
                        try {
                            val current = auth.currentUser
                                ?: throw IllegalStateException("Sign in again to change account security.")
                            if (current.uid != expectedUid) throw IllegalStateException("The signed-in account changed.")
                            val factors = current.multiFactor.enrolledFactors.filterIsInstance<PhoneMultiFactorInfo>()
                            factors.forEach { current.multiFactor.unenroll(it).await() }
                            enabled = false
                            message = "Two-factor authentication disabled."
                        } catch (error: Exception) {
                            failure = error.localizedMessage ?: "Could not update two-factor authentication."
                        } finally { busy = false }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Turn off two-factor authentication") }
        } else {
            OutlinedTextField(
                value = phone, onValueChange = { phone = it.take(16) },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Second-factor phone number") },
                placeholder = { Text("+91 9876543210") }
            )
            Button(
                onClick = { sendEnrollmentCode(false) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Enable two-factor authentication") }
        }
        if (busy) CircularProgressIndicator()
        message?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.primary) }
        failure?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
    }

    if (showOtp) {
        AlertDialog(
            onDismissRequest = { if (!busy) showOtp = false },
            title = { Text("Verify second factor") },
            text = {
                OutlinedTextField(
                    value = otp, onValueChange = { otp = it.filter(Char::isDigit).take(8) },
                    singleLine = true, label = { Text("SMS verification code") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val id = verificationId
                        val expectedUid = uid
                        if (id.isNullOrBlank() || expectedUid == null || otp.length !in 4..8) {
                            failure = "Enter the verification code."
                        } else {
                            busy = true
                            scope.launch {
                                try {
                                    val current = auth.currentUser
                                        ?: throw IllegalStateException("Sign in again.")
                                    if (current.uid != expectedUid) throw IllegalStateException("The signed-in account changed.")
                                    val credential = PhoneAuthProvider.getCredential(id, otp)
                                    current.multiFactor.enroll(
                                        PhoneMultiFactorGenerator.getAssertion(credential),
                                        "Mobster phone"
                                    ).await()
                                    enabled = true
                                    showOtp = false
                                    message = "Two-factor authentication enabled."
                                } catch (error: Exception) {
                                    failure = error.localizedMessage ?: "The code could not be verified."
                                } finally { busy = false }
                            }
                        }
                    }
                ) { Text("Verify and enable") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { sendEnrollmentCode(true) }, enabled = !busy) {
                        Text("Resend code")
                    }
                    TextButton(onClick = { showOtp = false }, enabled = !busy) {
                        Text("Cancel")
                    }
                }
            }
        )
    }
}
