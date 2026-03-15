package com.aabops.client.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.aabops.client.BuildConfig
import com.aabops.client.MainActivity
import com.aabops.client.R
import com.aabops.client.data.ApksDownloader
import com.aabops.client.data.buildDeviceSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.solrudev.ackpine.installer.InstallFailure
import ru.solrudev.ackpine.installer.PackageInstaller
import ru.solrudev.ackpine.installer.parameters.InstallParameters
import ru.solrudev.ackpine.resources.ResolvableString
import ru.solrudev.ackpine.session.Session
import ru.solrudev.ackpine.session.await
import ru.solrudev.ackpine.session.parameters.Confirmation
import ru.solrudev.ackpine.session.parameters.DrawableId
import ru.solrudev.ackpine.session.parameters.NotificationData
import ru.solrudev.ackpine.splits.Apk
import ru.solrudev.ackpine.splits.ApkSplits.validate
import ru.solrudev.ackpine.splits.SplitPackage.Companion.toSplitPackage
import ru.solrudev.ackpine.splits.ZippedApkSplits
import ru.solrudev.ackpine.splits.get
import java.io.File

@Suppress("unused") // serialVersionUID and readResolve required by Ackpine for persisted notification icon
private object InstallNotificationIcon : DrawableId {
    private const val serialVersionUID = 3692803605642002954L
    override fun drawableId() = R.drawable.ic_install
    private fun readResolve(): Any = InstallNotificationIcon
}

class InstallForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var installJob: Job? = null
    private var lastNotificationUpdateMs = 0L
    private var pendingNotificationJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_INSTALL -> {
                val bundleId = intent.getStringExtra(EXTRA_BUNDLE_ID)
                val bundleName = intent.getStringExtra(EXTRA_BUNDLE_NAME) ?: "App"
                if (bundleId != null) {
                    val notification = buildProgressNotification(bundleName, 0, 100, Phase.DOWNLOADING)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    installJob = serviceScope.launch {
                        runInstall(bundleId, bundleName)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    }
                } else {
                    stopSelf(startId)
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        installJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun runInstall(bundleId: String, bundleName: String) {
        val baseUrl = BuildConfig.API_BASE_URL
        val deviceSpec = buildDeviceSpec()
        val apksFile = File(cacheDir, "install_${bundleId}_${System.currentTimeMillis()}.apks")

        try {
            // Phase 1: Download
            updateNotification(bundleName, 0, Phase.DOWNLOADING)
            val downloader = ApksDownloader()
            val downloadResult = downloader.download(
                baseUrl = baseUrl,
                bundleId = bundleId,
                deviceSpec = deviceSpec,
                outputFile = apksFile
            ) { downloaded, total ->
                val pct = if (total != null && total > 0) ((downloaded * 100) / total).toInt() else 0
                throttledNotificationUpdate(bundleName, pct, Phase.DOWNLOADING)
            }

            when (downloadResult) {
                is ApksDownloader.DownloadResult.Error -> {
                    showFinalNotification(bundleName, false, downloadResult.message)
                    return
                }
                is ApksDownloader.DownloadResult.Success -> { /* continue */ }
            }

            // Phase 2: Parse splits and install with Ackpine
            updateNotification(bundleName, 100, Phase.DOWNLOAD_COMPLETE)
            delay(500) // Brief pause so user sees "Download complete"
            updateNotification(bundleName, 0, Phase.INSTALLING)
            val apksUri = FileProvider.getUriForFile(
                this,
                "${packageName}.file_provider",
                apksFile
            )
            val splitPackageResult = withContext(Dispatchers.IO) {
                try {
                    ZippedApkSplits.getApksForUri(apksUri, this@InstallForegroundService).use { apksSequence ->
                        apksSequence
                            .validate()
                            .toSplitPackage()
                            .sortedByCompatibility(this@InstallForegroundService)
                            .get()
                    }
                } catch (e: Exception) {
                    showFinalNotification(bundleName, false, e.message ?: "Invalid APKS")
                    null
                }
            } ?: return

            val preferred = splitPackageResult.filterPreferred().toList().map { entry -> entry.apk }
            val baseApk = preferred.filterIsInstance<Apk.Base>().firstOrNull()
            val splitUris = preferred.filter { apk -> apk !is Apk.Base }.map { apk -> apk.uri }
            if (baseApk == null) {
                showFinalNotification(bundleName, false, "No base APK in bundle")
                return
            }

            val installParams = InstallParameters.Builder(baseApk.uri).apply {
                addApks(splitUris)
                setConfirmation(Confirmation.DEFERRED)
                setName(bundleName)
                setNotificationData(
                    NotificationData.Builder()
                        .setTitle(ResolvableString.raw("Installing $bundleName"))
                        .setContentText(ResolvableString.raw("Tap to complete installation"))
                        .setIcon(InstallNotificationIcon)
                        .build()
                )
            }.build()
            val packageInstaller = PackageInstaller.getInstance(this)
            val session = packageInstaller.createSession(installParams)
            val subscriptions = ru.solrudev.ackpine.DisposableSubscriptionContainer()
            session.addProgressListener(subscriptions) { _, progress ->
                val pct = if (progress.max > 0) (progress.progress * 100 / progress.max) else 0
                throttledNotificationUpdate(bundleName, pct, Phase.INSTALLING)
            }
            session.launch()
            when (val result = session.await()) {
                is Session.State.Succeeded -> showFinalNotification(bundleName, true, null)
                is Session.State.Failed -> {
                    val msg = result.failure.let { f ->
                        when (f) {
                            is InstallFailure.Exceptional -> f.exception.message
                            else -> f.message
                        }
                    } ?: "Install failed"
                    showFinalNotification(bundleName, false, msg)
                }
                else -> { }
            }
            subscriptions.clear()
        } catch (_: CancellationException) {
            showFinalNotification(bundleName, false, "Cancelled")
        } catch (e: Exception) {
            showFinalNotification(bundleName, false, e.message ?: "Installation failed")
        } finally {
            if (apksFile.exists()) apksFile.delete()
        }
    }

    private enum class Phase { DOWNLOADING, DOWNLOAD_COMPLETE, INSTALLING }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_install_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_install_desc)
                setShowBadge(false)
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun throttledNotificationUpdate(bundleName: String, progress: Int, phase: Phase) {
        val now = System.currentTimeMillis()
        val elapsed = now - lastNotificationUpdateMs
        if (elapsed >= NOTIFICATION_THROTTLE_MS || progress >= 100) {
            lastNotificationUpdateMs = now
            pendingNotificationJob?.cancel()
            pendingNotificationJob = null
            serviceScope.launch { updateNotification(bundleName, progress, phase) }
        } else {
            // Schedule a trailing update so the last progress value is never lost
            if (pendingNotificationJob == null) {
                pendingNotificationJob = serviceScope.launch {
                    delay(NOTIFICATION_THROTTLE_MS - elapsed)
                    lastNotificationUpdateMs = System.currentTimeMillis()
                    pendingNotificationJob = null
                    updateNotification(bundleName, progress, phase)
                }
            }
        }
    }

    private fun buildProgressNotification(
        bundleName: String,
        progress: Int,
        max: Int,
        phase: Phase?
    ): android.app.Notification {
        val title = when (phase) {
            Phase.DOWNLOADING -> getString(R.string.notification_downloading, bundleName)
            Phase.DOWNLOAD_COMPLETE -> getString(R.string.notification_download_complete, bundleName)
            Phase.INSTALLING -> getString(R.string.notification_installing, bundleName)
            null -> bundleName
        }
        val content = when (phase) {
            Phase.DOWNLOADING -> if (max > 0) "$progress%" else ""
            Phase.DOWNLOAD_COMPLETE -> ""
            Phase.INSTALLING -> if (max > 0) "$progress%" else ""
            null -> ""
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_install)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (max > 0 && progress in 0..100) {
            builder.setProgress(100, progress, false)
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.setContentIntent(openApp)
        return builder.build()
    }

    private fun updateNotification(bundleName: String, progress: Int, phase: Phase) {
        val notification = buildProgressNotification(bundleName, progress, 100, phase)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification)
    }

    private fun showFinalNotification(bundleName: String, success: Boolean, message: String?) {
        val channelId = CHANNEL_ID
        val title = if (success) getString(R.string.notification_installed, bundleName)
        else (message ?: getString(R.string.notification_failed))
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_install)
            .setContentTitle(title)
            .setContentText(if (success) "" else message)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID + 1, notification)
    }

    companion object {
        private const val CHANNEL_ID = "install_progress"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_THROTTLE_MS = 250L
        const val ACTION_INSTALL = "com.aabops.tester.ACTION_INSTALL"
        const val EXTRA_BUNDLE_ID = "bundle_id"
        const val EXTRA_BUNDLE_NAME = "bundle_name"

        fun startInstall(context: android.content.Context, bundleId: String, bundleName: String) {
            val intent = Intent(context, InstallForegroundService::class.java).apply {
                action = ACTION_INSTALL
                putExtra(EXTRA_BUNDLE_ID, bundleId)
                putExtra(EXTRA_BUNDLE_NAME, bundleName)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}