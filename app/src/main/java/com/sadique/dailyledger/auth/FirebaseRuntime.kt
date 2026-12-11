package com.sadique.dailyledger.auth

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.auth.FirebaseAuth
import com.sadique.dailyledger.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

object FirebaseRuntime {
    private var appCheckInitialized = false

    fun configured(context: Context): Boolean = BuildConfig.FIREBASE_CONFIGURED &&
        (FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null)

    @Synchronized fun initAppCheck(context: Context) {
        if (!configured(context) || appCheckInitialized) return
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(appCheckProvider())
        FirebaseAppCheck.getInstance().setTokenAutoRefreshEnabled(true)
        appCheckInitialized = true
    }

    fun auth(context: Context): FirebaseAuth {
        check(configured(context)) { "Online sign-in setup is pending for this app." }
        return FirebaseAuth.getInstance()
    }

    /**
     * The signed-in user's Firebase ID token, or null when there is none to
     * send: not configured, signed out, a different account than
     * [expectedUid], or Firebase could not produce one in time. Callers add
     * it as an Authorization header when present and otherwise make exactly
     * the request they made before — the backup/AI Worker does not verify it
     * yet, so a token problem must not break backup or AI today. Once the
     * Worker enforces it, this has to fail closed instead. The token is
     * never logged.
     */
    suspend fun idTokenOrNull(context: Context, expectedUid: String? = null): String? {
        if (!configured(context)) return null
        val user = try { auth(context).currentUser }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null } ?: return null
        if (expectedUid != null && user.uid != expectedUid) return null
        return try {
            withContext(Dispatchers.IO) {
                // Bounded well under awaitResult: this header is an addition,
                // not a reason to stall a backup for most of a minute.
                Tasks.await(user.getIdToken(false), 10, TimeUnit.SECONDS).token?.takeIf { it.isNotBlank() }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    fun googleClientId(context: Context): String {
        val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        return if (id != 0) context.getString(id) else BuildConfig.GOOGLE_WEB_CLIENT_ID
    }
}

/** Bounded wait on IO; no extra coroutine adapter dependency is needed. */
suspend fun <T> Task<T>.awaitResult(): T = withContext(Dispatchers.IO) {
    try { Tasks.await(this@awaitResult, 40, TimeUnit.SECONDS) }
    catch (e: ExecutionException) { throw (e.cause ?: e) }
}
