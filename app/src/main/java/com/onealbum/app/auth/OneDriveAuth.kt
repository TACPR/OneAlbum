package com.onealbum.app.auth

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.microsoft.identity.client.AcquireTokenParameters
import com.microsoft.identity.client.AcquireTokenSilentParameters
import com.microsoft.identity.client.AuthenticationCallback
import com.microsoft.identity.client.IAccount
import com.microsoft.identity.client.IAuthenticationResult
import com.microsoft.identity.client.ISingleAccountPublicClientApplication
import com.microsoft.identity.client.PublicClientApplication
import com.microsoft.identity.client.SignInParameters
import com.microsoft.identity.client.SilentAuthenticationCallback
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import com.onealbum.app.BuildConfig
import com.onealbum.app.R
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

class OneDriveSession(val accountId: String, val accessToken: String)

class OneDriveAuth(private val context: Context) {
    companion object {
        val SCOPES = arrayOf("Files.ReadWrite")
        const val AUTHORITY = "https://login.microsoftonline.com/common"
        private const val SIGN_IN_TIMEOUT_MS = 5 * 60 * 1000L
    }

    private val initialization = Mutex()
    private var cachedApplication: ISingleAccountPublicClientApplication? = null

    fun isConfigured(): Boolean = BuildConfig.MSAL_SIGNATURE_HASH.isNotBlank()

    suspend fun signIn(activity: Activity): IAuthenticationResult {
        check(isConfigured()) { context.getString(R.string.cloud_auth_config) }
        val app = application()
        val account = currentAccount(app)
        return withTimeout(SIGN_IN_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : AuthenticationCallback {
                    override fun onSuccess(authenticationResult: IAuthenticationResult) {
                        if (continuation.isActive) continuation.resume(authenticationResult)
                    }

                    override fun onError(exception: MsalException) {
                        if (continuation.isActive) continuation.resumeWithException(exception)
                    }

                    override fun onCancel() {
                        if (continuation.isActive) {
                            continuation.resumeWithException(SignInCancelledException(context.getString(R.string.cloud_auth_cancelled)))
                        }
                    }
                }
                if (account == null) {
                    app.signIn(SignInParameters.builder()
                        .withActivity(activity)
                        .withScopes(SCOPES.toList())
                        .withCallback(callback)
                        .build())
                } else {
                    app.acquireToken(AcquireTokenParameters.Builder()
                        .startAuthorizationFromActivity(activity)
                        .forAccount(account)
                        .withScopes(SCOPES.toList())
                        .withCallback(callback)
                        .build())
                }
            }
        }
    }

    fun errorMessage(error: Throwable): String {
        if (error is TimeoutCancellationException) return context.getString(R.string.cloud_auth_timeout)
        if (error is MsalUiRequiredException) return context.getString(R.string.cloud_auth_required)
        if (error is SignInCancelledException) return context.getString(R.string.cloud_auth_cancelled)
        if (error is MsalException) {
            val code = error.errorCode.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,80}")) }
            return if (code == null) context.getString(R.string.cloud_auth_failed) else context.getString(R.string.cloud_auth_failed_code, code)
        }
        return context.getString(R.string.cloud_auth_generic)
    }

    suspend fun accessTokenSilent(): String = session().accessToken

    suspend fun session(): OneDriveSession {
        val app = application()
        val account = currentAccount(app) ?: error(context.getString(R.string.cloud_auth_no_session))
        val token = acquireToken(app, account)
        check(currentAccount(app)?.id == account.id) { context.getString(R.string.cloud_auth_changed) }
        return OneDriveSession(account.id, token)
    }

    private suspend fun acquireToken(app: ISingleAccountPublicClientApplication, account: IAccount): String {
        return suspendCancellableCoroutine { continuation ->
            val callback = object : SilentAuthenticationCallback {
                override fun onSuccess(authenticationResult: IAuthenticationResult) {
                    if (!continuation.isActive) return
                    if (authenticationResult.account.id == account.id) {
                        continuation.resume(authenticationResult.accessToken)
                    } else {
                        continuation.resumeWithException(IllegalStateException(context.getString(R.string.cloud_auth_changed)))
                    }
                }

                override fun onError(exception: MsalException) {
                    if (continuation.isActive) continuation.resumeWithException(exception)
                }
            }
            val parameters = AcquireTokenSilentParameters.Builder()
                .withScopes(SCOPES.toList())
                .forAccount(account)
                .fromAuthority(account.authority ?: AUTHORITY)
                .withCallback(callback)
                .build()
            app.acquireTokenSilentAsync(parameters)
        }
    }

    suspend fun signedInName(): String? = if (isConfigured()) currentAccount(application())?.username else null

    suspend fun signedInId(): String? = if (isConfigured()) currentAccount(application())?.id else null

    private suspend fun currentAccount(app: ISingleAccountPublicClientApplication): IAccount? =
        suspendCancellableCoroutine { continuation ->
            app.getCurrentAccountAsync(object : ISingleAccountPublicClientApplication.CurrentAccountCallback {
                override fun onAccountLoaded(activeAccount: IAccount?) {
                    if (continuation.isActive) continuation.resume(activeAccount)
                }

                override fun onAccountChanged(priorAccount: IAccount?, currentAccount: IAccount?) {
                    if (continuation.isActive) continuation.resume(currentAccount)
                }

                override fun onError(exception: MsalException) {
                    if (continuation.isActive) continuation.resumeWithException(exception)
                }
            })
        }

    suspend fun signOut() {
        val app = application()
        suspendCancellableCoroutine { continuation ->
            app.signOut(object : ISingleAccountPublicClientApplication.SignOutCallback {
                override fun onSignOut() {
                    if (continuation.isActive) continuation.resume(Unit)
                }

                override fun onError(exception: MsalException) {
                    if (continuation.isActive) continuation.resumeWithException(exception)
                }
            })
        }
    }

    private suspend fun application(): ISingleAccountPublicClientApplication = initialization.withLock {
        check(isConfigured()) { context.getString(R.string.cloud_auth_redirect) }
        cachedApplication ?: withContext(Dispatchers.IO) {
            val config = context.resources.openRawResource(R.raw.auth_config).bufferedReader().use {
                JSONObject(it.readText())
            }
            val redirect = "msauth://${context.packageName}/${Uri.encode(BuildConfig.MSAL_SIGNATURE_HASH)}"
            config.put("redirect_uri", redirect)
            val configFile = File.createTempFile("onealbum-msal-", ".json", context.cacheDir)
            try {
                configFile.writeText(config.toString())
                PublicClientApplication.createSingleAccountPublicClientApplication(context.applicationContext, configFile)
            } finally {
                configFile.delete()
            }
        }.also { cachedApplication = it }
    }
}

private class SignInCancelledException(message: String) : Exception(message)
