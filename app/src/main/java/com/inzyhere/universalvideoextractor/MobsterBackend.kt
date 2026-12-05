package com.inzyhere.universalvideoextractor

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/**
 * Mobster-owned identity and private profile storage.
 *
 * YouTube authorization remains a separate, optional provider connection.
 * Google ID tokens are exchanged for Firebase credentials; YouTube access
 * tokens are never sent to Firebase or stored in Firestore.
 */
object MobsterBackend {
    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    val currentUser: FirebaseUser?
        get() = auth.currentUser

    suspend fun signIn(context: Context): FirebaseUser {
        val googleToken = obtainGoogleIdToken(context)
        val firebaseCredential = GoogleAuthProvider.getCredential(googleToken.idToken, null)
        val user = auth.signInWithCredential(firebaseCredential).await().user
            ?: throw IllegalStateException("Firebase did not return a Mobster account.")
        // Push registration is best-effort; sign-in must work without notification permission.
        runCatching { MobsterPushRegistration.registerCurrentToken(context) }
        return user
    }

    suspend fun linkGoogle(context: Context): FirebaseUser {
        val current = auth.currentUser
            ?: throw IllegalStateException("Sign in to your Mobster account before connecting Google.")
        val googleToken = obtainGoogleIdToken(context)
        val credential = GoogleAuthProvider.getCredential(googleToken.idToken, null)
        val linked = current.linkWithCredential(credential).await().user
            ?: throw IllegalStateException("Google could not be connected to this Mobster account.")
        require(auth.currentUser?.uid == current.uid) { "The signed-in account changed." }
        linked.reload().await()
        require(auth.currentUser?.uid == current.uid) { "The signed-in account changed." }
        return auth.currentUser ?: linked
    }

    /**
     * Credential Manager's account-filtered Google ID option can report
     * NoCredentialException on devices where the Google sign-in UI is still
     * available but no previously-authorized credential is surfaced. Fall
     * back to Google's explicit sign-in option so the user can choose an
     * account instead of seeing a dead-end "no credentials available" error.
     */
    private suspend fun obtainGoogleIdToken(context: Context): GoogleIdTokenCredential {
        val webClientId = context.getString(R.string.default_web_client_id)
        require(webClientId.isNotBlank()) { "Firebase Google sign-in client ID is missing." }

        val credentialManager = CredentialManager.create(context)
        val googleOption = GetGoogleIdOption.Builder()
            .setServerClientId(webClientId)
            .setFilterByAuthorizedAccounts(false)
            .setAutoSelectEnabled(false)
            .build()
        val primaryRequest = GetCredentialRequest.Builder()
            .addCredentialOption(googleOption)
            .build()

        val result = try {
            credentialManager.getCredential(context, primaryRequest)
        } catch (_: NoCredentialException) {
            // Explicit Google button flow can display account selection even
            // when the ID-option flow has no credential to return.
            val signInOption = GetSignInWithGoogleOption.Builder(webClientId).build()
            val fallbackRequest = GetCredentialRequest.Builder()
                .addCredentialOption(signInOption)
                .build()
            credentialManager.getCredential(context, fallbackRequest)
        }

        val credential = result.credential
        if (credential !is CustomCredential ||
            credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            throw IllegalStateException("Google did not return a supported sign-in credential.")
        }
        return GoogleIdTokenCredential.createFrom(credential.data)
    }

    /**
     * Obtain a fresh Google credential and reauthenticate the current Firebase
     * identity. Destructive account operations must not rely on an old session.
     */
    suspend fun reauthenticate(context: Context): FirebaseUser {
        val current = auth.currentUser
            ?: throw IllegalStateException("Sign in to your Mobster account first.")
        val googleToken = obtainGoogleIdToken(context)
        val firebaseCredential = GoogleAuthProvider.getCredential(googleToken.idToken, null)
        current.reauthenticate(firebaseCredential).await()
        return current
    }

    suspend fun syncProfile(user: FirebaseUser, displayName: String) {
        // The server derives UID, email and account photo from the verified Firebase token.
        // No client-supplied identity or private account fields cross the API boundary.
        require(auth.currentUser?.uid == user.uid) { "The signed-in Mobster account changed." }
        MobsterApi.syncPrivateAccountProfile(expectedUid = user.uid)
    }

    suspend fun signOut(context: Context) {
        // Remove server-side push registrations before invalidating this account's session.
        runCatching { MobsterPushRegistration.unregisterAll(context) }
        auth.signOut()
        runCatching {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        }
    }
}
