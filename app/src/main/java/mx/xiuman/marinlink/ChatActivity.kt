package mx.xiuman.marinlink

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mx.xiuman.marinlink.databinding.ActivityChatBinding
import mx.xiuman.marinlink.databinding.ItemMsgBinding
import mx.xiuman.marinlink.databinding.ItemSistemaBinding
import mx.xiuman.marinlink.databinding.ItemToolBinding
import org.json.JSONObject

/** One Claude session as a chat: its transcript, its state, and a box to write to it. */
class ChatActivity : AppCompatActivity() {
    private lateinit var ui: ActivityChatBinding
    private lateinit var api: Api
    private lateinit var host: String
    private lateinit var session: String
    private var offset = -1L
    private var sessionId: String? = null
    private val items = mutableListOf<Item>()
    private val tools = mutableMapOf<String, Item.Tool>()
    private val seen = mutableSetOf<String>()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(this)
        host = intent.getStringExtra("equipo")!!
        session = intent.getStringExtra("sesion")!!
        ui = ActivityChatBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.toolbar.title = intent.getStringExtra("nombre")
        ui.toolbar.subtitle = intent.getStringExtra("etiqueta")
        ui.toolbar.setNavigationOnClickListener { finish() }
        ui.toolbar.menu.add(0, 1, 0, getString(R.string.detener))
        ui.toolbar.setOnMenuItemClickListener { pressKey("Escape"); true }
        ui.mensajes.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        ui.mensajes.adapter = adapter
        ui.enviar.setOnClickListener { send() }
        ui.op1.setOnClickListener { pressKey("1") }
        ui.op2.setOnClickListener { pressKey("2") }
        ui.op3.setOnClickListener { pressKey("3") }
        ui.esc.setOnClickListener { pressKey("Escape") }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    poll()
                    delay(2000)
                }
            }
        }
    }

    private suspend fun poll() {
        try {
            val data = api.events(host, session, offset)
            val id = data.optString("sessionId")
            if (sessionId != null && id != sessionId) reset()
            sessionId = id
            offset = data.getLong("offset")
            val events = data.getJSONArray("eventos")
            val before = items.size
            for (i in 0 until events.length()) add(events.getJSONObject(i))
            if (items.size != before) {
                adapter.notifyDataSetChanged()
                ui.mensajes.scrollToPosition(items.size - 1)
            }
            showState(data.optString("estado"), data.optString("pantalla"))
        } catch (e: ApiException) {
            ui.toolbar.subtitle = e.message
        }
    }

    private fun reset() {
        items.clear()
        tools.clear()
        seen.clear()
        offset = -1
    }

    private fun add(e: JSONObject) {
        val id = e.optString("id")
        if (!seen.add(id)) return
        val time = Format.iso(e.optString("ts"))
        when (e.optString("tipo")) {
            "usuario" -> items += Item.Msg(e.optString("texto"), mine = true, time = time)
            "claude" -> items += Item.Msg(e.optString("texto"), mine = false, time = time)
            "sistema" -> items += Item.System(e.optString("texto"))
            "herramienta" -> Item.Tool(e.optString("nombre"), e.optString("texto")).also {
                items += it
                tools[e.optString("toolId")] = it
            }
            "resultado" -> tools[e.optString("toolId")]?.let {
                it.result = e.optString("texto")
                it.error = e.optBoolean("error")
            }
        }
    }

    private fun showState(state: String, screen: String) {
        ui.toolbar.subtitle = "${intent.getStringExtra("etiqueta")} · ${Format.state(state)}"
        ui.trabajando.isVisible = state == "working" || state == "busy"
        ui.permiso.isVisible = state == "waiting"
        if (state == "waiting") ui.pantalla.text = screen.lines().takeLast(12).joinToString("\n")
    }

    private fun send() {
        val text = ui.texto.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        ui.enviar.isEnabled = false
        lifecycleScope.launch {
            try {
                api.send(host, session, text)
                ui.texto.setText("")
                poll()
            } catch (e: ApiException) {
                Toast.makeText(this@ChatActivity, e.message, Toast.LENGTH_LONG).show()
            } finally {
                ui.enviar.isEnabled = true
            }
        }
    }

    private fun pressKey(key: String) {
        lifecycleScope.launch {
            try {
                api.key(host, session, key)
                delay(500)
                poll()
            } catch (e: ApiException) {
                Toast.makeText(this@ChatActivity, e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private sealed interface Item {
        data class Msg(val text: String, val mine: Boolean, val time: String) : Item
        data class System(val text: String) : Item
        class Tool(val name: String, val summary: String) : Item {
            var result: String? = null
            var error = false
        }
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = items.size

        override fun getItemViewType(position: Int) = when (items[position]) {
            is Item.Msg -> 0
            is Item.Tool -> 1
            is Item.System -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            val view = when (viewType) {
                0 -> ItemMsgBinding.inflate(inflater, parent, false).root
                1 -> ItemToolBinding.inflate(inflater, parent, false).root
                else -> ItemSistemaBinding.inflate(inflater, parent, false).root
            }
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val ctx = this@ChatActivity
            when (val item = items[position]) {
                is Item.Msg -> {
                    val b = ItemMsgBinding.bind(holder.itemView)
                    b.texto.text = item.text
                    b.hora.text = item.time
                    val params = b.burbuja.layoutParams as FrameLayout.LayoutParams
                    params.gravity = if (item.mine) Gravity.END else Gravity.START
                    b.burbuja.layoutParams = params
                    b.burbuja.maxWidth(resources.displayMetrics.widthPixels * 82 / 100)
                    b.burbuja.setBackgroundResource(if (item.mine) R.drawable.bg_burbuja_usuario else R.drawable.bg_burbuja_claude)
                    val ink = ContextCompat.getColor(ctx, if (item.mine) R.color.texto_usuario else R.color.x_mineral)
                    b.texto.setTextColor(ink)
                    b.hora.setTextColor(if (item.mine) ink else ContextCompat.getColor(ctx, R.color.x_muted))
                }
                is Item.Tool -> {
                    val b = ItemToolBinding.bind(holder.itemView)
                    b.titulo.text = if (item.summary.isBlank()) "⚙ ${item.name}" else "⚙ ${item.name} · ${item.summary}"
                    b.resultado.isVisible = !item.result.isNullOrBlank()
                    b.resultado.text = item.result
                    b.resultado.setTextColor(
                        ContextCompat.getColor(ctx, if (item.error) android.R.color.holo_red_light else R.color.x_muted),
                    )
                }
                is Item.System -> ItemSistemaBinding.bind(holder.itemView).texto.text = item.text
            }
        }
    }

    private fun android.view.View.maxWidth(px: Int) {
        if (this is android.widget.LinearLayout) {
            (getChildAt(0) as? android.widget.TextView)?.maxWidth = px - 2 * paddingStart
        }
    }
}
