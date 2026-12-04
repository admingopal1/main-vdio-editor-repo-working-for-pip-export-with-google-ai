package com.app.videoeditor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the app process alive and shows live progress while exporting in the background.
 * Uses FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING on Android 15+ (API 35) and DATA_SYNC on older APIs.
 */
class ExportService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        val n = build(this, 0, getString(R.string.export_in_progress))
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 35) {
                startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            } else {
                startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            }
            true
        }.getOrElse {
            runCatching {
                startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                true
            }.getOrElse {
                runCatching {
                    @Suppress("DEPRECATION")
                    startForeground(ID, n)
                    true
                }.getOrDefault(false)
            }
        }
        if (!started) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    companion object {
        private const val ID = 4711
        private const val DONE_ID = 4712
        private const val CHANNEL = "export"

        private fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Video export", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }

        private fun build(ctx: Context, percent: Int, text: String): Notification =
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(ctx.getString(R.string.export_notification_title))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent.coerceIn(0, 100), false)
                .build()

        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, ExportService::class.java)) }
        }

        fun progress(ctx: Context, percent: Int, detail: String? = null) {
            runCatching {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val msg = detail ?: "Exporting… ${percent.coerceIn(0, 100)}%"
                nm.notify(ID, build(ctx, percent, msg))
            }
        }

        fun stop(ctx: Context, finishedText: String? = null) {
            runCatching { ctx.stopService(Intent(ctx, ExportService::class.java)) }
            if (finishedText != null) {
                runCatching {
                    ensureChannel(ctx)
                    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(
                        DONE_ID,
                        NotificationCompat.Builder(ctx, CHANNEL)
                            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                            .setContentTitle(ctx.getString(R.string.export_notification_title))
                            .setContentText(finishedText)
                            .setAutoCancel(true)
                            .build()
                    )
                }
            }
        }
    }
}
