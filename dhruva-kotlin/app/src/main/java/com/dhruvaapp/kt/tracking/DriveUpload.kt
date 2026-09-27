package com.dhruvaapp.kt.tracking

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.dhruvaapp.kt.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

private const val TAG = "DriveUpload"

/** Drive's resumable protocol needs chunks in multiples of 256 KiB. */
internal const val UPLOAD_CHUNK_BYTES = 32 * 256 * 1024 // 8 MiB

/** Next byte to send from a 308 response's Range header ("bytes=0-1234"
 * -> 1235); no header means Drive has nothing yet -> 0. */
internal fun nextUploadOffset(rangeHeader: String?): Long {
    val end = rangeHeader?.substringAfterLast('-')?.trim()?.toLongOrNull() ?: return 0L
    return end + 1
}

/**
 * Uploads drive recordings straight into the team's Google Drive folders
 * (CSV -> DATA_CSV, screen video -> the video folder) with no account on
 * the phone: tools/drive_upload (an Apps Script running as the Drive owner)
 * hands out a one-file resumable upload URL and the bytes go directly to
 * Google. Configured by DRIVE_UPLOAD_URL / DRIVE_UPLOAD_TOKEN in
 * local.properties; see tools/drive_upload/README.md.
 */
object DriveUpload {
    const val KIND_CSV = "csv"
    const val KIND_VIDEO = "video"
    internal const val KEY_PATH = "path"
    internal const val KEY_KIND = "kind"

    fun isConfigured(): Boolean =
        BuildConfig.DRIVE_UPLOAD_URL.isNotBlank() && BuildConfig.DRIVE_UPLOAD_TOKEN.isNotBlank()

    /** Queues the upload; runs whenever there is a network, survives app
     * restarts and resumes a half-sent file instead of starting over. */
    fun enqueue(context: Context, file: File, kind: String) {
        val request = OneTimeWorkRequestBuilder<DriveUploadWorker>()
            .setInputData(workDataOf(KEY_PATH to file.absolutePath, KEY_KIND to kind))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("drive-upload:${file.absolutePath}", ExistingWorkPolicy.KEEP, request)
    }

    private const val UPLOADED_PREFS = "drive_uploaded_files"

    internal fun markUploaded(context: Context, file: File) {
        context.getSharedPreferences(UPLOADED_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(file.absolutePath, file.length()).apply()
    }

    /** Recordings to (re)send: not yet uploaded at their current size, and
     * finished (untouched for a minute, so a recording in progress is left
     * alone). */
    internal fun pendingRecordings(files: List<File>, uploadedSize: (String) -> Long?, nowMs: Long): List<File> =
        files.filter { f ->
            (f.extension == "csv" || f.extension == "mp4") && f.length() > 0 &&
                nowMs - f.lastModified() > 60_000 && uploadedSize(f.absolutePath) != f.length()
        }

    /**
     * Queues every recording on this phone that never reached the team
     * Drive — e.g. drives recorded with a build that had no upload address,
     * whose "upload" went to the tester's own Drive. Safe to call on every
     * app start: the unique-work policy and the uploaded list stop repeats.
     */
    fun enqueuePending(context: Context) {
        if (!isConfigured()) return
        val prefs = context.getSharedPreferences(UPLOADED_PREFS, Context.MODE_PRIVATE)
        val files = recordingsDir(context).listFiles()?.toList().orEmpty()
        for (f in pendingRecordings(files, { p -> prefs.getLong(p, -1L).takeIf { it >= 0 } }, System.currentTimeMillis())) {
            enqueue(context, f, if (f.extension == "mp4") KIND_VIDEO else KIND_CSV)
        }
    }
}

class DriveUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
    private val sessions = context.getSharedPreferences("drive_upload_sessions", Context.MODE_PRIVATE)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val path = inputData.getString(DriveUpload.KEY_PATH) ?: return@withContext Result.failure()
        val kind = inputData.getString(DriveUpload.KEY_KIND) ?: return@withContext Result.failure()
        val file = File(path)
        if (!file.exists() || file.length() == 0L) return@withContext Result.failure()
        try {
            when (upload(file, kind)) {
                Outcome.DONE -> {
                    sessions.edit().remove(path).apply()
                    DriveUpload.markUploaded(applicationContext, file)
                    notify(file, "Uploaded to Google Drive")
                    Result.success()
                }
                Outcome.FATAL -> {
                    notify(file, "Drive upload failed (check the upload setup)")
                    Result.failure()
                }
                Outcome.RETRY -> retryOrGiveUp(file)
            }
        } catch (e: IOException) {
            Log.w(TAG, "upload of ${file.name} interrupted, will resume", e)
            retryOrGiveUp(file)
        }
    }

    private fun retryOrGiveUp(file: File): Result {
        if (runAttemptCount < 30) return Result.retry()
        notify(file, "Drive upload gave up after many tries")
        return Result.failure()
    }

    private enum class Outcome { DONE, RETRY, FATAL }

    private fun upload(file: File, kind: String): Outcome {
        val size = file.length()
        val sessionUrl = sessions.getString(file.absolutePath, null)
            ?: (createSession(file, kind) ?: return Outcome.FATAL).also {
                // commit, not apply: a phone that kills the worker right after
                // this must not lose the session and start a second copy.
                if (it != ALREADY_IN_DRIVE) sessions.edit().putString(file.absolutePath, it).commit()
            }
        if (sessionUrl == ALREADY_IN_DRIVE) return Outcome.DONE
        val mime = if (kind == DriveUpload.KIND_VIDEO) "video/mp4" else "text/csv"

        // Ask Drive how much of the file it already has (resume after a
        // dropped connection or a killed worker).
        var offset = when (val status = send(sessionUrl, ByteArray(0), "bytes */$size", mime)) {
            is Sent.Done -> return Outcome.DONE
            is Sent.Partial -> status.nextOffset
            Sent.SessionGone -> { sessions.edit().remove(file.absolutePath).apply(); return Outcome.RETRY }
            Sent.Failed -> return Outcome.RETRY
        }
        RandomAccessFile(file, "r").use { raf ->
            while (offset < size) {
                val len = minOf(UPLOAD_CHUNK_BYTES.toLong(), size - offset).toInt()
                val buf = ByteArray(len)
                raf.seek(offset)
                raf.readFully(buf)
                when (val r = send(sessionUrl, buf, "bytes $offset-${offset + len - 1}/$size", mime)) {
                    is Sent.Done -> return Outcome.DONE
                    is Sent.Partial -> offset = r.nextOffset
                    Sent.SessionGone -> { sessions.edit().remove(file.absolutePath).apply(); return Outcome.RETRY }
                    Sent.Failed -> return Outcome.RETRY
                }
            }
        }
        return Outcome.RETRY // sent everything but Drive never confirmed: re-check next run
    }

    private sealed class Sent {
        object Done : Sent()
        data class Partial(val nextOffset: Long) : Sent()
        object SessionGone : Sent()
        object Failed : Sent()
    }

    private fun send(sessionUrl: String, bytes: ByteArray, contentRange: String, mime: String): Sent {
        val request = Request.Builder()
            .url(sessionUrl)
            .header("Content-Range", contentRange)
            .put(bytes.toRequestBody(mime.toMediaType()))
            .build()
        http.newCall(request).execute().use { res ->
            return when (res.code) {
                200, 201 -> Sent.Done
                308 -> Sent.Partial(nextUploadOffset(res.header("Range")))
                404, 410 -> Sent.SessionGone
                else -> {
                    Log.w(TAG, "chunk upload HTTP ${res.code}")
                    Sent.Failed
                }
            }
        }
    }

    /** Null = permanent problem (wrong token / URL): no point retrying. */
    private fun createSession(file: File, kind: String): String? {
        val body = JSONObject()
            .put("token", BuildConfig.DRIVE_UPLOAD_TOKEN)
            .put("kind", kind)
            .put("name", file.name)
            .put("size", file.length())
            .put("description", "DHRUVA ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}")
            .toString()
        val request = Request.Builder()
            .url(BuildConfig.DRIVE_UPLOAD_URL)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        // Apps Script answers with a 302 to the result; OkHttp follows it.
        http.newCall(request).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IOException("upload endpoint HTTP ${res.code}")
            val json = runCatching { JSONObject(text) }.getOrNull()
                ?: throw IOException("upload endpoint returned non-JSON (not deployed for 'Anyone'?)")
            if (json.optBoolean("exists")) return ALREADY_IN_DRIVE // same name + size already there
            json.optString("uploadUrl").takeIf { it.isNotBlank() }?.let { return it }
            val error = json.optString("error")
            Log.e(TAG, "upload endpoint refused: $error")
            if (error == "unauthorized" || error.startsWith("bad")) return null
            throw IOException("upload endpoint error: $error")
        }
    }

    private fun notify(file: File, text: String) {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Drive uploads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(file.name)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(file.absolutePath.hashCode(), n) }
    }

    private companion object {
        const val CHANNEL_ID = "drive_uploads"

        /** createSession's answer when the Drive folder already has this file. */
        const val ALREADY_IN_DRIVE = "already-in-drive"
    }
}
