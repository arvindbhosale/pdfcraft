package com.arvindbhosale.pdfcraft.backup

import android.accounts.Account
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

sealed interface Authorization {
    data class Granted(val token: String) : Authorization

    /** Google's own account chooser and consent screen has to be shown first. */
    data class AskPerson(val screen: PendingIntent) : Authorization
}

/** Sign in with Google, asking for one thing: a place in Drive for this app's own files. */
class GoogleAccount(activity: Activity) {
    private val client = Identity.getAuthorizationClient(activity)
    private val scopes = listOf(Scope(DriveClient.SCOPE))

    /** `email` picks the account already in use; without it Google asks which one. */
    suspend fun authorize(email: String?): Authorization {
        val request = AuthorizationRequest.builder().setRequestedScopes(scopes)
        if (email != null) request.setAccount(Account(email, GOOGLE))
        return result(client.authorize(request.build()).await())
    }

    fun answer(data: Intent?): Authorization = result(client.getAuthorizationResultFromIntent(data))

    private fun result(result: AuthorizationResult): Authorization {
        val screen = result.pendingIntent
        if (result.hasResolution() && screen != null) return Authorization.AskPerson(screen)
        return Authorization.Granted(result.accessToken ?: error("Google gave no access token"))
    }

    /** Forget a token Drive no longer takes, so the next one is fresh. */
    suspend fun discard(token: String) {
        client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
    }

    suspend fun disconnect(email: String) {
        client.revokeAccess(RevokeAccessRequest.builder().setAccount(Account(email, GOOGLE)).setScopes(scopes).build()).await()
    }

    private companion object {
        const val GOOGLE = "com.google"
    }
}
