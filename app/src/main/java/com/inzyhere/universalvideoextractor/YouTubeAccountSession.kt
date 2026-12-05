package com.inzyhere.universalvideoextractor

import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-lifetime YouTube access token handoff for feed actions.
 * Tokens are deliberately never persisted by Mobster.
 */
internal object YouTubeAccountSession {
    private val auth = FirebaseAuth.getInstance()
    @Volatile private var tokenOwnerUid: String? = auth.currentUser?.uid
    private val mutableAccessToken = MutableStateFlow<String?>(null)
    private val mutableProfileRevision = MutableStateFlow(0)
    val accessToken: StateFlow<String?> = mutableAccessToken.asStateFlow()
    val profileRevision: StateFlow<Int> = mutableProfileRevision.asStateFlow()

    init {
        auth.addAuthStateListener { firebaseAuth ->
            val activeUid = firebaseAuth.currentUser?.uid
            if (activeUid != tokenOwnerUid) {
                tokenOwnerUid = activeUid
                mutableAccessToken.value = null
            }
        }
    }

    fun notifyProfileUpdated() {
        mutableProfileRevision.value += 1
    }

    fun updateAccessToken(token: String?) {
        tokenOwnerUid = auth.currentUser?.uid
        mutableAccessToken.value = token?.takeIf { it.isNotBlank() }
    }
}
