package mx.xiuman.marinlink

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.IOException
import kotlinx.coroutines.launch

/** The update offer and its download, for any screen: it needs neither a pairing nor a session. */
class UpdateDialog(private val activity: AppCompatActivity) {
    private val updater = Updater(activity)

    /** Look for a newer release; unless [manual], only when [always] or a check is due, and silent if there is none. */
    fun check(manual: Boolean, always: Boolean = manual) {
        if (!always && !updater.dueForCheck()) return
        activity.lifecycleScope.launch {
            val manifest = try {
                updater.check()
            } catch (e: IOException) {
                if (manual) toast("No se pudo buscar; revisa tu conexión.")
                return@launch
            }
            when {
                manifest != null -> offer(manifest)
                manual -> toast("Ya tienes la versión más nueva (${BuildConfig.VERSION_NAME}).")
            }
        }
    }

    private fun offer(manifest: UpdateManifest) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Marin Link ${manifest.versionName}")
            .setMessage("Hay una versión nueva. ¿La instalo?")
            .setPositiveButton("Actualizar") { _, _ -> install(manifest) }
            .setNegativeButton("Después", null)
            .show()
    }

    private fun install(manifest: UpdateManifest) {
        if (!updater.canInstall()) {
            toast("Permite instalar apps de Marin Link y vuelve a buscar la actualización.")
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).setData("package:${activity.packageName}".toUri())
            )
            return
        }
        val progress = LinearProgressIndicator(activity).apply {
            max = 100
            setPadding(48, 24, 48, 0)
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Descargando ${manifest.versionName}…")
            .setView(progress)
            .setCancelable(false)
            .show()
        activity.lifecycleScope.launch {
            try {
                updater.install(manifest) { percent -> activity.runOnUiThread { progress.progress = percent } }
            } catch (e: IOException) {
                toast(e.message ?: "No se pudo descargar.")
            } finally {
                dialog.dismiss()
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
