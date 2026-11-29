package com.jorge.koreandiary.sync

import android.accounts.Account
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.KoreanDiaryApp
import com.jorge.koreandiary.ui.StudySyncPanel
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AndroidDriveAuthorization(private val context: Context, private val email: () -> String?) : DriveAuthorization {
    fun request(interactive: Boolean): Task<AuthorizationResult> {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(GoogleStudyDrive.SCOPE)))
        if (!interactive) email()?.takeIf { it.isNotBlank() }?.let { request.setAccount(Account(it, "com.google")) }
        return Identity.getAuthorizationClient(context).authorize(request.build())
    }
    override suspend fun token(): String = request(false).awaitResult().accessToken ?: error("Vuelve a conectar tu cuenta de Google.")
    override suspend fun invalidate(token: String) {
        Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()).awaitResult()
    }
    override fun forget() = Unit
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { next ->
    addOnSuccessListener { if (next.isActive) next.resume(it) }
    addOnFailureListener { if (next.isActive) next.resumeWithException(it) }
    addOnCanceledListener { next.cancel() }
}

@Composable
fun AndroidDrivePanel(c: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var authorizing by remember { mutableStateOf(false) }
    fun finish(result: AuthorizationResult) {
        val token = result.accessToken
        if (token == null) c.driveSync.report("Google no concedió el permiso de Drive.")
        else c.appScope.launch {
            c.driveSync.connect(token)
            if (c.driveSync.state.value.connected) DriveSyncJob.schedule(c.app)
        }
        authorizing = false
    }
    val response = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        authorizing = false
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            runCatching { Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data) }
                .onSuccess(::finish).onFailure { c.driveSync.report("No se pudo autorizar Google Drive.") }
        }
    }
    StudySyncPanel(c.driveSync, authorizing, onConnect = {
        authorizing = true
        scope.launch {
            try {
                val result = c.driveAuth.request(true).awaitResult()
                if (result.hasResolution()) response.launch(IntentSenderRequest.Builder(requireNotNull(result.pendingIntent)).build())
                else finish(result)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                authorizing = false
                c.driveSync.report("Google no pudo conectar este dispositivo. Comprueba el cliente Android y la huella de firma del proyecto. " + e.localizedMessage.orEmpty())
            }
        }
    }, onDisconnect = {
        c.appScope.launch {
            c.driveSync.disconnect()
            c.app.getSystemService(JobScheduler::class.java).cancel(DriveSyncJob.ID)
        }
    })
}

class DriveSyncJob : JobService() {
    private var task: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val c = (application as KoreanDiaryApp).container
        task = c.appScope.launch {
            val ok = c.driveSync.runOnce()
            jobFinished(params, !ok)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { task?.cancel(); return true }

    companion object {
        const val ID = 60821
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(ID) == null) scheduler.schedule(JobInfo.Builder(ID, ComponentName(context, DriveSyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).setPeriodic(15 * 60_000L).build())
        }
        fun listen(context: Context, sync: StudySync) {
            if (sync.state.value.connected) schedule(context)
            context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { sync.request() }
            })
        }
    }
}
