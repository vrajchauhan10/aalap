package com.music.aalap.data.cloud

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.music.aalap.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The phone's own "choose a Google account" sheet. Google refuses sign-in from a web page
 * inside an app, so this goes through Android's Credential Manager; Aalap never sees a password.
 */
object GoogleSignIn {
    class Account(val name: String, val email: String)

    /** The account signed in, or null when you closed the sheet. Throws when it couldn't sign in. */
    suspend fun start(activity: Activity): Account? {
        val ask = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()).build()
        val got = try {
            CredentialManager.create(activity).getCredential(activity, ask).credential
        } catch (e: GetCredentialCancellationException) {
            return null
        }
        val google = GoogleIdTokenCredential.createFrom(got.data)
        val app = activity.applicationContext
        withContext(Dispatchers.IO) { CloudLibrary.signIn(app, google.idToken, google.id) }
        return Account(google.displayName ?: google.id.substringBefore("@"), google.id)
    }
}
