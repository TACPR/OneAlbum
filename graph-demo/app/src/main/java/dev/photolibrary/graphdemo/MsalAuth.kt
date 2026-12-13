package dev.photolibrary.graphdemo

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.microsoft.identity.client.AcquireTokenParameters
import com.microsoft.identity.client.AcquireTokenSilentParameters
import com.microsoft.identity.client.AuthenticationCallback
import com.microsoft.identity.client.IAuthenticationResult
import com.microsoft.identity.client.ISingleAccountPublicClientApplication
import com.microsoft.identity.client.Logger
import com.microsoft.identity.client.PublicClientApplication
import com.microsoft.identity.client.SignInParameters
import com.microsoft.identity.client.exception.MsalException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Singleton
internal class MsalAuth @Inject constructor(@param:ApplicationContext private val context: Context) {
    val configured = BuildConfig.MSAL_CLIENT_ID.isNotEmpty()
    private val initLock = Mutex()
    private var client: ISingleAccountPublicClientApplication? = null

    suspend fun signedIn(): Boolean = configured && withContext(Dispatchers.IO) {
        application().currentAccount.currentAccount != null
    }

    suspend fun signIn(activity: Activity) {
        val app = application()
        val account = withContext(Dispatchers.IO) { app.currentAccount.currentAccount }
        suspendCancellableCoroutine { continuation ->
            val callback = object : AuthenticationCallback {
                override fun onSuccess(result: IAuthenticationResult) { continuation.resume(Unit) }
                override fun onError(exception: MsalException) { continuation.resumeWithException(exception) }
                override fun onCancel() { continuation.resumeWithException(DemoFailure("已取消登录，可再次发起")) }
            }
            if (account == null) {
                val parameters = SignInParameters.builder()
                    .withActivity(activity)
                    .withScopes(scopes)
                    .withCallback(callback)
                    .build()
                app.signIn(parameters)
            } else {
                val parameters = AcquireTokenParameters.Builder()
                    .startAuthorizationFromActivity(activity)
                    .forAccount(account)
                    .withScopes(scopes)
                    .withCallback(callback)
                    .build()
                app.acquireToken(parameters)
            }
        }
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        if (!application().signOut()) throw DemoFailure("退出登录失败，请重试")
    }

    suspend fun session(): GraphToken {
        val app = application()
        val account = app.currentAccount.currentAccount ?: throw DemoFailure("请先登录个人 Microsoft 账号")
        return GraphToken { force ->
            if (app.currentAccount.currentAccount?.id != account.id) throw DemoFailure("登录账号已变化，请重新打开 Drive")
            val parameters = AcquireTokenSilentParameters.Builder()
                .forAccount(account)
                .fromAuthority(account.authority)
                .withScopes(scopes)
                .forceRefresh(force)
                .build()
            val result = app.acquireTokenSilent(parameters)
            if (result.account.id != account.id) throw DemoFailure("登录账号已变化，请重新打开 Drive")
            result.accessToken
        }
    }

    private suspend fun application(): ISingleAccountPublicClientApplication = initLock.withLock {
        if (!configured) throw DemoFailure("请先配置 Entra Android 应用并重新构建")
        client ?: withContext(Dispatchers.IO) {
            Logger.getInstance().apply {
                setEnablePII(false)
                setEnableLogcatLog(false)
            }
            val redirect = "msauth://${context.packageName}/${Uri.encode(BuildConfig.MSAL_SIGNATURE_HASH)}"
            val config = buildJsonObject {
                put("client_id", BuildConfig.MSAL_CLIENT_ID)
                put("redirect_uri", redirect)
                put("account_mode", "SINGLE")
                put("authorization_user_agent", "DEFAULT")
                put("broker_redirect_uri_registered", false)
                put("logging", buildJsonObject {
                    put("pii_enabled", false)
                    put("logcat_enabled", false)
                })
                put("authorities", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "AAD")
                        put("default", true)
                        put("audience", buildJsonObject {
                            put("type", "PersonalMicrosoftAccount")
                        })
                    })
                })
            }
            val file = File.createTempFile("msal-", ".json", context.cacheDir)
            try {
                file.writeText(config.toString())
                PublicClientApplication.createSingleAccountPublicClientApplication(context, file)
            } finally {
                file.delete()
            }
        }.also { client = it }
    }

    private companion object {
        val scopes = listOf("https://graph.microsoft.com/Files.ReadWrite")
    }
}
