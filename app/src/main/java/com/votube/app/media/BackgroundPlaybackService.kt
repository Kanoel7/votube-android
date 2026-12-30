package com.votube.app.media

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
import android.support.v4.media.MediaMetadataCompat
import android.util.Log
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.votube.app.MainActivity
import com.votube.app.R

/**
 * Foreground service that keeps VOTube's WebView + VOT voice-over audio alive
 * when the screen is turned off, and provides lockscreen / notification media controls.
 */
class BackgroundPlaybackService : Service() {

    private var mediaSession: MediaSessionCompat? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var currentTitle: String = "VOTube"
    private var currentlyPlaying: Boolean = true

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        setupMediaSession()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            // Notification buttons reach a service that is already in the foreground.
            ACTION_STOP -> {
                mediaCommandCallback?.invoke(CMD_PAUSE)
                shutDown()
            }
            ACTION_TOGGLE -> {
                mediaCommandCallback?.invoke(CMD_TOGGLE)
                update(currentTitle, !currentlyPlaying)
            }
            ACTION_UPDATE -> {
                startPending = false
                intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }?.let { currentTitle = it }
                currentlyPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, true)
                // startForegroundService() obliges us to call startForeground() even if the video was
                // paused or closed in the meantime. Skipping it makes Android kill the app.
                val inForeground = startForegroundWithNotification()
                syncWakeLock()
                if (stopRequested || !inForeground) shutDown()
            }
            else -> shutDown()
        }
        // Without the page there is nothing to play, so the system must not revive the service alone.
        return START_NOT_STICKY
    }

    private fun update(title: String, playing: Boolean) {
        if (title.isNotBlank()) currentTitle = title
        currentlyPlaying = playing
        syncWakeLock()
        updateSessionAndNotification()
    }

    private fun shutDown() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        shutDown()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        releaseWakeLock()
        mediaSession?.apply {
            isActive = false
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun setupMediaSession() {
        mediaSession = MediaSessionCompat(this, "VOTubePlaybackSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    mediaCommandCallback?.invoke(CMD_PLAY)
                    update(currentTitle, true)
                }

                override fun onPause() {
                    mediaCommandCallback?.invoke(CMD_PAUSE)
                    update(currentTitle, false)
                }

                override fun onStop() {
                    mediaCommandCallback?.invoke(CMD_PAUSE)
                    shutDown()
                }
            })
            isActive = true
        }
    }

    private fun startForegroundWithNotification(): Boolean {
        updateSessionMetadata()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        return runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        }.onFailure { Log.w(TAG, "Foreground start refused", it) }.isSuccess
    }

    private fun updateSessionAndNotification() {
        updateSessionMetadata()
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun updateSessionMetadata() {
        val state = if (currentlyPlaying) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_STOP

        mediaSession?.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
                .build()
        )
        mediaSession?.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "VOTube")
                .build()
        )
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val togglePending = PendingIntent.getService(
            this,
            1,
            Intent(this, BackgroundPlaybackService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPending = PendingIntent.getService(
            this,
            2,
            Intent(this, BackgroundPlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIcon = if (currentlyPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val toggleLabel = if (currentlyPlaying) "Пауза" else "Играть"

        val mediaStyle = MediaStyle()
            .setMediaSession(mediaSession?.sessionToken)
            .setShowActionsInCompactView(0, 1)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_translate)
            .setContentTitle(currentTitle)
            .setContentText(if (currentlyPlaying) "Фоновое воспроизведение с переводом" else "На паузе")
            .setContentIntent(contentPending)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(currentlyPlaying)
            .setOnlyAlertOnce(true)
            .addAction(toggleIcon, toggleLabel, togglePending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Закрыть", stopPending)
            .setStyle(mediaStyle)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Фоновое воспроизведение",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Управление воспроизведением видео и перевода при выключенном экране"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun syncWakeLock() {
        if (currentlyPlaying) acquireWakeLock() else releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VOTube::BackgroundAudio").apply {
            setReferenceCounted(false)
            // Safety cap: 4 hours max wake lock
            acquire(4 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) runCatching { it.release() }
        }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "votube_background_playback"
        private const val NOTIFICATION_ID = 1042

        const val ACTION_UPDATE = "com.votube.app.media.UPDATE"
        const val ACTION_TOGGLE = "com.votube.app.media.TOGGLE"
        const val ACTION_STOP = "com.votube.app.media.STOP"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_IS_PLAYING = "extra_is_playing"

        const val CMD_PLAY = "play"
        const val CMD_PAUSE = "pause"
        const val CMD_TOGGLE = "toggle"

        private const val TAG = "VOTubePlayback"

        @Volatile
        var mediaCommandCallback: ((String) -> Unit)? = null

        // Main thread only.
        private var instance: BackgroundPlaybackService? = null
        private var startPending = false
        private var stopRequested = false

        fun startOrUpdate(context: Context, title: String, isPlaying: Boolean) {
            stopRequested = false
            val running = instance
            if (running != null && !startPending) {
                running.update(title, isPlaying)
                return
            }
            val intent = Intent(context, BackgroundPlaybackService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title.ifBlank { "VOTube" })
                putExtra(EXTRA_IS_PLAYING, isPlaying)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                startPending = true
            }.onFailure { Log.w(TAG, "Background playback could not start", it) }
        }

        /** Reflects a pause without tearing the service down, so playback can resume from the lock screen. */
        fun markPaused(title: String) {
            if (!startPending) instance?.update(title, false)
        }

        fun stop() {
            // A service that is still starting stops itself right after startForeground().
            stopRequested = true
            if (!startPending) instance?.shutDown()
        }
    }
}
