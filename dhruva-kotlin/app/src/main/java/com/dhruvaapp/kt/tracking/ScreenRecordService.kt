package com.dhruvaapp.kt.tracking

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import java.io.File
import kotlin.math.roundToInt

private const val TAG = "ScreenRecordService"

/** Short side of the video: 720 px keeps a 20-minute drive around 200 MB. */
private const val VIDEO_SHORT_SIDE = 720
private const val VIDEO_BITRATE = 1_500_000
private const val VIDEO_FPS = 24

/** Video (width, height) with the screen's aspect, short side
 * VIDEO_SHORT_SIDE, both even (encoders reject odd sizes). */
internal fun videoSizeFor(screenWidth: Int, screenHeight: Int, shortSide: Int = VIDEO_SHORT_SIDE): Pair<Int, Int> {
    val scale = shortSide.toDouble() / minOf(screenWidth, screenHeight)
    fun even(v: Int) = (v * scale).roundToInt().let { it - (it % 2) }
    return even(screenWidth) to even(screenHeight)
}

/**
 * Screen recording (proof video) running alongside a drive recording:
 * MediaProjection -> VirtualDisplay -> MediaRecorder (H.264 MP4, no audio).
 * Needs the user's one-time "start recording" consent each session
 * (Android requires it); MainActivity asks for it and passes the result in.
 * On stop the finished MP4 is queued for Drive upload.
 */
class ScreenRecordService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> stopAndUpload()
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        if (recorder != null) return
        // Must be in the foreground (type mediaProjection) before
        // getMediaProjection(), or Android 14+ throws.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        val path = intent.getStringExtra(EXTRA_OUTPUT_PATH)
        if (data == null || path == null) {
            stopSelf()
            return
        }
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(resultCode, data) ?: throw IllegalStateException("no projection")
            projection = mp
            // Android 14+: a callback must be registered before capturing.
            mp.registerCallback(
                object : MediaProjection.Callback() {
                    // User tapped "stop sharing" in the status bar.
                    override fun onStop() {
                        Handler(Looper.getMainLooper()).post { stopAndUpload() }
                    }
                },
                Handler(Looper.getMainLooper()),
            )

            val metrics = resources.displayMetrics
            val (width, height) = videoSizeFor(metrics.widthPixels, metrics.heightPixels)
            val file = File(path).also { it.parentFile?.mkdirs() }
            @Suppress("DEPRECATION")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(width, height)
            rec.setVideoFrameRate(VIDEO_FPS)
            rec.setVideoEncodingBitRate(VIDEO_BITRATE)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            virtualDisplay = mp.createVirtualDisplay(
                "dhruva-screen-record", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rec.surface, null, null,
            )
            rec.start()
            recorder = rec
            outputFile = file
            isRecording = true
        } catch (e: Exception) {
            Log.e(TAG, "screen recording failed to start", e)
            releaseAll()
            stopSelf()
        }
    }

    private fun stopAndUpload() {
        val rec = recorder ?: run { stopSelf(); return }
        val file = outputFile
        recorder = null
        val ok = runCatching { rec.stop() }.isSuccess // throws if nothing was recorded
        rec.release()
        releaseAll()
        if (ok && file != null && file.length() > 0 && DriveUpload.isConfigured()) {
            DriveUpload.enqueue(applicationContext, file, DriveUpload.KIND_VIDEO)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseAll() {
        isRecording = false
        virtualDisplay?.release()
        virtualDisplay = null
        projection?.stop()
        projection = null
    }

    override fun onDestroy() {
        if (recorder != null) stopAndUpload()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopAndUpload()
        super.onTaskRemoved(rootIntent)
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Screen recording", NotificationManager.IMPORTANCE_LOW),
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("DHRUVA is recording the screen")
            .setContentText("Proof video for this drive test")
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.dhruvaapp.kt.SCREEN_RECORD_START"
        const val ACTION_STOP = "com.dhruvaapp.kt.SCREEN_RECORD_STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        const val EXTRA_OUTPUT_PATH = "outputPath"
        private const val NOTIFICATION_ID = 4102
        private const val CHANNEL_ID = "screen_record"

        /** For the UI; the service lives in this process. */
        @Volatile
        var isRecording = false
            private set
    }
}
