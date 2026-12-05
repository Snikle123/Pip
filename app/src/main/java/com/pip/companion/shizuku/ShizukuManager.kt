package com.pip.companion.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.pip.companion.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

class ShizukuManager(private val context: Context) {

    @Volatile
    private var service: IPipShizukuService? = null

    @Volatile
    private var pendingBind: CompletableDeferred<IPipShizukuService?>? = null

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, PipShizukuService::class.java.name))
            .daemon(false)
            .processNameSuffix("pip_shizuku")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = if (binder != null && binder.pingBinder()) {
                IPipShizukuService.Stub.asInterface(binder)
            } else null
            service = svc
            pendingBind?.complete(svc)
            pendingBind = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    fun isShizukuAvailable(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        isShizukuAvailable() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestPermission(requestCode: Int = 9001) {
        try {
            if (isShizukuAvailable() && !hasPermission()) {
                Shizuku.requestPermission(requestCode)
            }
        } catch (_: Throwable) {
        }
    }

    private suspend fun ensureService(): IPipShizukuService? {
        if (!hasPermission()) return null
        service?.let { existing ->
            if (existing.asBinder().pingBinder()) return existing
        }

        val deferred = CompletableDeferred<IPipShizukuService?>()
        pendingBind = deferred
        return try {
            Shizuku.bindUserService(userServiceArgs, connection)
            withTimeoutOrNull(2500L) { deferred.await() }
        } catch (_: Throwable) {
            pendingBind = null
            null
        }
    }

    suspend fun findRecentRomHint(packageName: String): String? = withContext(Dispatchers.IO) {
        try {
            ensureService()?.findRecentRomHint(packageName)
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun grantBasicPermissions(): Boolean = withContext(Dispatchers.IO) {
        try {
            ensureService()?.grantBasicPermissions(context.packageName) ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun unbind() {
        try {
            if (isShizukuAvailable()) {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            }
        } catch (_: Throwable) {
        } finally {
            service = null
        }
    }
}