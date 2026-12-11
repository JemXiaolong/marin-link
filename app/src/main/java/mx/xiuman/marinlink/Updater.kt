package mx.xiuman.marinlink

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** What tools/release.sh publishes beside the APK in each GitHub release. */
data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val apk: String,
    val sha256: String,
    val size: Long,
) {
    companion object {
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val APK_NAME = Regex("[A-Za-z0-9._-]+\\.apk")

        fun parse(body: String): UpdateManifest? = runCatching {
            val json = JSONObject(body)
            UpdateManifest(
                json.getLong("version_code"),
                json.getString("version_name"),
                json.getString("apk"),
                json.getString("sha256"),
                json.getLong("size"),
            )
        }.getOrNull()?.takeIf {
            it.versionCode > 0 && it.size > 0 && SHA256.matches(it.sha256) &&
                APK_NAME.matches(it.apk) && ".." !in it.apk
        }

        fun toJson(m: UpdateManifest): String = JSONObject()
            .put("version_code", m.versionCode).put("version_name", m.versionName)
            .put("apk", m.apk).put("sha256", m.sha256).put("size", m.size).toString()
    }
}

/**
 * Finds, downloads and hands to Android a newer build published as the latest GitHub release,
 * as Odoo Companion does. Android refuses an APK not signed with the installed build's key.
 */
class Updater(context: Context) {
    private val context = context.applicationContext
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val installedVersionCode: Long
        get() = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    fun dueForCheck(): Boolean = System.currentTimeMillis() - prefs.getLong(KEY_CHECKED_AT, 0) >= CHECK_EVERY_MILLIS

    /** The newer release, or null when this build is the latest (or the feed is unreachable). */
    suspend fun check(): UpdateManifest? = withContext(Dispatchers.IO) {
        val body = try {
            http.newCall(Request.Builder().url(LATEST + MANIFEST).build()).execute().use {
                if (!it.isSuccessful) return@withContext null
                it.body.string()
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not reach the update feed", e)
            return@withContext null
        }
        prefs.edit { putLong(KEY_CHECKED_AT, System.currentTimeMillis()) }
        UpdateManifest.parse(body)?.takeIf { it.versionCode > installedVersionCode }
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Downloads, verifies and installs; throws IOException with a message to show. */
    suspend fun install(manifest: UpdateManifest, onProgress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "updates").apply { mkdirs() }
        folder.listFiles()?.forEach(File::delete)
        val apk = File(folder, manifest.apk)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            http.newCall(Request.Builder().url(LATEST + manifest.apk).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body.byteStream().use { input ->
                    apk.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            done += read
                            onProgress((done * 100 / manifest.size).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (apk.length() != manifest.size || actual != manifest.sha256) {
                throw IOException("La descarga no coincide con la versión publicada.")
            }
            hand(apk)
        } finally {
            apk.delete()
        }
    }

    private fun hand(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite(apk.name, 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val status = PendingIntent.getBroadcast(
                context, id, Intent(context, UpdateReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(status.intentSender)
        }
    }

    companion object {
        const val LATEST = "https://github.com/JemXiaolong/marin-link/releases/latest/download/"
        private const val MANIFEST = "update.json"
        private const val TAG = "Updater"
        private const val PREFS = "updates"
        private const val KEY_CHECKED_AT = "checked_at"
        private const val CHECK_EVERY_MILLIS = 3L * 60 * 60 * 1000

        private val http = OkHttpClient.Builder()
            .followRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}

/** Android's answer about an update this app handed it. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> {
                Log.w("UpdateReceiver", "Update not installed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                Toast.makeText(context, "No se pudo instalar la actualización.", Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** Reopens the app once an update replaced it. */
class ReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching {
            context.startActivity(
                Intent(context, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
