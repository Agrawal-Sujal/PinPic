package com.sunflower.pinpic.presentation.auth

import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.sunflower.pinpic.common.Result
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

class GoogleAuthManager @Inject constructor() {
    private val webClientId = "873921626513-4j77ou56eb0lv2c04q4m6b5efmbha4uf.apps.googleusercontent.com"

    suspend fun getGoogleIdToken(context: Context): Result<String?> {
        val credentialManager = CredentialManager.create(context)

        // Generate a nonce
        val rawNonce = UUID.randomUUID().toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(rawNonce.toByteArray())
        val hashedNonce = digest.joinToString("") { "%02x".format(it) }

        val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(webClientId)
            .setNonce(hashedNonce)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInWithGoogleOption)
            .build()

        return try {
            val result = credentialManager.getCredential(
                request = request,
                context = context
            )

            val credential = result.credential

            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                Result.Success(googleIdTokenCredential.idToken)
            } else {
                Log.e("GoogleAuthManager", "Unexpected credential type: ${credential.type}")
                Result.Error("Unexpected Google credential type.")
            }
        } catch (_: GetCredentialCancellationException) {
            Result.Success(null)
        } catch (e: NoCredentialException) {
            Log.e("GoogleAuthManager", "NoCredentialException", e)
            Result.Error("No Google account available on this device.")
        } catch (e: GetCredentialException) {
            Log.e("GoogleAuthManager", "GetCredentialException", e)
            Result.Error(e.message ?: "Google sign-in failed.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("GoogleAuthManager", "Exception during Google Sign-in", e)
            Result.Error(e.message ?: "Google sign-in failed.")
        }
    }
}
