package com.videocompressor.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File
import kotlin.concurrent.thread

/**
 * Foreground service that runs one compression job at a time. The UI hands the job over
 * through [JobRepository]; progress and the result flow back through the same object.
 */
class CompressService : Service() {

    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> NativeBridge.nativeCancel()
            ACTION_START -> {
                // Must be called within seconds of startForegroundService(), always.
                enterForeground(progressNotification(0, "Preparing…"))
                val job = JobRepository.take()
                if (job == null || worker?.isAlive == true) {
                    job?.input?.close()
                    if (worker?.isAlive != true) stopSelfNow()
                } else {
                    running = true
                    worker = thread(name = "compress", isDaemon = false) { runJob(job) }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 limits some foreground service types; cancel cleanly instead of being killed. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        NativeBridge.nativeCancel()
    }

    override fun onDestroy() {
        running = false
        releaseWakeLock()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ job ---

    private fun runJob(job: PendingJob) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_RUNNING, true).apply()
        acquireWakeLock()
        val outFile = File(cacheDir, "out_${System.currentTimeMillis()}.mp4")
        var lastPct = -1
        try {
            JobRepository.set(JobState.Running(0, job.presetName, job.sourceName))
            val json = NativeBridge.nativeCompress(
                job.input.fd, job.inputSize, outFile.path, job.planJson,
            ) { pct ->
                if (pct != lastPct) {
                    lastPct = pct
                    JobRepository.set(JobState.Running(pct, job.presetName, job.sourceName))
                    notify(NOTIF_ID, progressNotification(pct, job.presetName))
                }
            }
            val r = Parse.result(json)
            when {
                r.cancelled -> JobRepository.set(JobState.Cancelled)
                !r.ok -> JobRepository.set(JobState.Failed(friendlyError(r.error)))
                else -> finish(job, outFile, r)
            }
        } catch (t: Throwable) {
            JobRepository.set(JobState.Failed(friendlyError(t.message)))
        } finally {
            runCatching { job.input.close() }
            outFile.delete()
            prefs.edit().putBoolean(KEY_RUNNING, false).apply()
            releaseWakeLock()
            val end = JobRepository.state.value
            stopForegroundAndNotify(end)
            running = false
            stopSelfNow()
        }
    }

    private fun finish(job: PendingJob, outFile: File, r: CompressResult) {
        Storage.verifyOutput(outFile, job.sourceDurationMs)?.let {
            JobRepository.set(JobState.Failed("$it Your original video is untouched."))
            return
        }
        try {
            val (uri, where) = Storage.saveToMovies(this, outFile, Storage.outputName(job.sourceName, job.presetId))
            JobRepository.set(
                JobState.Done(uri, outFile.length(), job.inputSize, r.warnings, r.codec, r.encoder, where),
            )
        } catch (e: Exception) {
            JobRepository.set(JobState.Failed("Could not save the video (is the phone out of storage?). ${e.message ?: ""}".trim()))
        }
    }

    private fun friendlyError(raw: String?): String {
        val m = raw?.takeIf { it.isNotBlank() } ?: return "Compression failed."
        return if (m.contains("storage", true) || m.contains("ENOSPC", true) || m.contains("No space", true)) {
            "Not enough free storage. Free some space and try again. $m"
        } else m
    }

    // --------------------------------------------------------- notifications ---

    private fun enterForeground(n: Notification) {
        ensureChannel()
        val type = when {
            Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Compression", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Shows progress while a video is being compressed"
                        setShowBadge(false)
                    },
                )
            }
        }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun progressNotification(pct: Int, title: String): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, CompressService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bear)
            .setContentTitle("Compressing video")
            .setContentText("$title · $pct%")
            .setProgress(100, pct, pct <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent())
            .addAction(0, "Cancel", cancel)
            .build()
    }

    private fun notify(id: Int, n: Notification) {
        runCatching { getSystemService(NotificationManager::class.java).notify(id, n) }
    }

    private fun stopForegroundAndNotify(end: JobState) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        val text = when (end) {
            is JobState.Done -> "Done: ${formatBytes(end.originalBytes)} → ${formatBytes(end.outBytes)}"
            is JobState.Failed -> "Compression failed"
            JobState.Cancelled -> "Compression cancelled"
            else -> return
        }
        notify(
            DONE_NOTIF_ID,
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_bear)
                .setContentTitle("Video Compressor")
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent())
                .build(),
        )
    }

    private fun stopSelfNow() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VideoCompressor:job").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "com.videocompressor.app.START"
        const val ACTION_CANCEL = "com.videocompressor.app.CANCEL"
        const val PREFS = "vc"
        const val KEY_RUNNING = "job_running"
        private const val CHANNEL_ID = "compress"
        private const val NOTIF_ID = 1
        private const val DONE_NOTIF_ID = 2

        /** True while a job thread is alive in this process. */
        @Volatile
        var running = false

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, CompressService::class.java).setAction(ACTION_START))
        }
    }
}
