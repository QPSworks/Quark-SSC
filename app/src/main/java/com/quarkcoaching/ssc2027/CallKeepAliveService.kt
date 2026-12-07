package com.quarkcoaching.ssc2027

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class CallKeepAliveService : Service() {

    companion object {
        const val CHANNEL_ID = "quark_call_keepalive_channel"
        const val NOTIF_ID = 20271
        const val ACTION_STOP = "com.quarkcoaching.ssc2027.STOP_KEEPALIVE"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("কোয়ার্ক কোচিং — অনলাইন ও কলিং সক্রিয়")
            .setContentText("ব্যাকগ্রাউন্ডে অ্যাপ-টু-অ্যাপ ও SIP কল রিসিভ করার জন্য চালু আছে")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        startForeground(NOTIF_ID, notification)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ব্যাকগ্রাউন্ড কলিং সার্ভিস",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "শিক্ষক ও অ্যাডমিন লগইন থাকাকালীন ইনকামিং কল রিসিভ করার জন্য ব্যাকগ্রাউন্ড সার্ভিস"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }
}
