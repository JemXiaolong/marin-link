package mx.xiuman.marinlink

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mx.xiuman.marinlink.databinding.ActivitySessionsBinding
import mx.xiuman.marinlink.databinding.ItemEquipoBinding
import mx.xiuman.marinlink.databinding.ItemSessionBinding
import org.json.JSONObject

/** Chat list: the Claude sessions of every laptop, grouped by computer. */
class SessionsActivity : LockedActivity() {
    private lateinit var ui: ActivitySessionsBinding
    private lateinit var api: Api
    private val updater by lazy { Updater(this) }
    private val adapter = Adapter()
    private var hosts: List<Pair<String, String>> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(this)
        ui = ActivitySessionsBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.toolbar.subtitle = api.userName
        ui.toolbar.menu.add(0, 1, 0, "Nueva sesión de Claude")
        ui.toolbar.menu.add(0, 3, 1, "Buscar actualización")
        ui.toolbar.menu.add(0, 2, 2, getString(R.string.desvincular))
        ui.toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> askNewSession()
                3 -> lifecycleScope.launch { checkUpdate(manual = true) }
                2 -> askUnpair()
            }
            true
        }
        lifecycleScope.launch { if (updater.dueForCheck()) checkUpdate(manual = false) }
        ui.lista.layoutManager = LinearLayoutManager(this)
        ui.lista.adapter = adapter
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    refresh()
                    delay(5000)
                }
            }
        }
    }

    private fun askUnpair() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.desvincular)
            .setMessage("Para volver a entrar vas a necesitar un código nuevo.")
            .setPositiveButton("Desvincular") { _, _ ->
                lifecycleScope.launch {
                    try {
                        api.unpair()
                        startActivity(Intent(this@SessionsActivity, LoginActivity::class.java))
                        finish()
                    } catch (e: ApiException) {
                        Toast.makeText(this@SessionsActivity, e.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private suspend fun refresh() {
        try {
            ui.toolbar.subtitle = api.userName
            val data = api.sessions()
            val rows = mutableListOf<Row>()
            val seen = mutableListOf<Pair<String, String>>()
            val equipos = data.getJSONArray("equipos")
            for (i in 0 until equipos.length()) {
                val eq = equipos.getJSONObject(i)
                val host = eq.getString("equipo")
                val label = eq.optString("etiqueta", host)
                val online = eq.getBoolean("enLinea")
                if (online) seen += host to label
                rows += Row.Header(if (online) label else "$label · sin conexión")
                val sesiones = eq.getJSONArray("sesiones")
                for (j in 0 until sesiones.length()) {
                    val s = sesiones.getJSONObject(j)
                    if (s.isNull("tmux")) continue
                    rows += Row.Session(host, label, s)
                }
            }
            hosts = seen
            adapter.submit(rows)
            ui.vacio.isVisible = rows.none { it is Row.Session }
        } catch (e: ApiException) {
            if (e.code == 401) {
                lock()
            } else {
                ui.toolbar.subtitle = e.message
            }
        }
    }

    private suspend fun checkUpdate(manual: Boolean) {
        val manifest = updater.check()
        if (manifest == null) {
            if (manual) Toast.makeText(this, "Ya tienes la versión más nueva.", Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Marin Link ${manifest.versionName}")
            .setMessage("Hay una versión nueva. ¿La instalo?")
            .setPositiveButton("Actualizar") { _, _ -> install(manifest) }
            .setNegativeButton("Después", null)
            .show()
    }

    private fun install(manifest: UpdateManifest) {
        if (!updater.canInstall()) {
            Toast.makeText(this, "Permite instalar apps de Marin Link y vuelve a tocar Actualizar.", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    .setData(android.net.Uri.parse("package:$packageName")),
            )
            return
        }
        val progress = com.google.android.material.progressindicator.LinearProgressIndicator(this).apply {
            max = 100
            setPadding(48, 24, 48, 0)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Descargando ${manifest.versionName}…")
            .setView(progress)
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            try {
                updater.install(manifest) { percent -> runOnUiThread { progress.progress = percent } }
            } catch (e: java.io.IOException) {
                Toast.makeText(this@SessionsActivity, e.message ?: "No se pudo descargar.", Toast.LENGTH_LONG).show()
            } finally {
                dialog.dismiss()
            }
        }
    }

    private fun askNewSession() {
        if (hosts.isEmpty()) {
            Toast.makeText(this, "Ninguna laptop está en línea.", Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Abrir Claude en…")
            .setItems(hosts.map { it.second }.toTypedArray()) { _, which ->
                val (host, label) = hosts[which]
                lifecycleScope.launch {
                    try {
                        val session = api.newSession(host)
                        Toast.makeText(this@SessionsActivity, "Abriendo Claude en $label…", Toast.LENGTH_SHORT).show()
                        openChat(host, label, session, "Claude nuevo")
                    } catch (e: ApiException) {
                        Toast.makeText(this@SessionsActivity, e.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    private fun openChat(host: String, label: String, session: String, name: String) {
        startActivity(
            Intent(this, ChatActivity::class.java)
                .putExtra("equipo", host)
                .putExtra("etiqueta", label)
                .putExtra("sesion", session)
                .putExtra("nombre", name),
        )
    }

    private sealed interface Row {
        data class Header(val title: String) : Row
        data class Session(val host: String, val label: String, val data: JSONObject) : Row
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        fun submit(newRows: List<Row>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                object : RecyclerView.ViewHolder(ItemEquipoBinding.inflate(inflater, parent, false).root) {}
            } else {
                object : RecyclerView.ViewHolder(ItemSessionBinding.inflate(inflater, parent, false).root) {}
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> ItemEquipoBinding.bind(holder.itemView).titulo.text = row.title
                is Row.Session -> {
                    val b = ItemSessionBinding.bind(holder.itemView)
                    val s = row.data
                    val name = s.optString("nombre")
                    val state = s.optString("estado")
                    b.nombre.text = name
                    b.avatar.text = row.label.take(1)
                    b.ultimo.text = s.optString("ultimo")
                    b.estado.text = Format.state(state)
                    b.estado.setTextColor(Format.stateColor(this@SessionsActivity, state))
                    b.punto.background.setTint(Format.stateColor(this@SessionsActivity, state))
                    b.hora.text = if (s.isNull("actividad")) "" else Format.epoch(s.getLong("actividad"))
                    b.root.setOnClickListener { openChat(row.host, row.label, s.getString("tmux"), name) }
                }
            }
        }
    }
}
