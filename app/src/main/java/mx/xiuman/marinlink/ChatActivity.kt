package mx.xiuman.marinlink

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mx.xiuman.marinlink.databinding.ActivityChatBinding
import mx.xiuman.marinlink.databinding.ItemMessageBinding
import mx.xiuman.marinlink.databinding.ItemSystemBinding
import mx.xiuman.marinlink.databinding.ItemToolBinding
import org.json.JSONObject

/** One Claude session as a chat: its transcript, its state, and a box to write to it. */
class ChatActivity : LockedActivity() {
    private lateinit var ui: ActivityChatBinding
    private lateinit var api: Api
    private lateinit var host: String
    private lateinit var session: String
    private var label: String? = null
    private var offset = -1L
    private var sessionId: String? = null
    private val items = mutableListOf<Item>()
    private val tools = mutableMapOf<String, Item.Tool>()
    private val seen = mutableSetOf<String>()
    private val adapter = Adapter()
    private var fastUntil = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(this)
        host = intent.getStringExtra(EXTRA_HOST)!!
        session = intent.getStringExtra(EXTRA_SESSION)!!
        label = intent.getStringExtra(EXTRA_LABEL)
        ui = ActivityChatBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.toolbar.title = intent.getStringExtra(EXTRA_NAME)
        ui.toolbar.subtitle = label
        ui.toolbar.setNavigationOnClickListener { finish() }
        ui.toolbar.menu.add(0, 1, 0, getString(R.string.stop))
        ui.toolbar.setOnMenuItemClickListener {
            pressKey("Escape")
            true
        }
        ui.messages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        ui.messages.adapter = adapter
        ui.send.setOnClickListener { send() }
        ui.cancel.setOnClickListener { pressKey("Escape") }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    poll()
                    delay(if (System.currentTimeMillis() < fastUntil) 800 else 2000)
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
                ui.messages.scrollToPosition(items.size - 1)
            }
            showState(data.optString("estado"), data.optString("pantalla"), data.optJSONObject("menu"))
        } catch (e: ApiException) {
            if (e.code == 401) lock() else ui.toolbar.subtitle = e.message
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
            "usuario" -> {
                val text = e.optString("texto")
                val pending =
                    items.indexOfFirst { it is Item.Msg && it.pending != null && it.text.trim() == text.trim() }
                if (pending >= 0) items.removeAt(pending)
                items += Item.Msg(text, mine = true, time = time)
            }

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

    private var shownMenu: String? = null

    private fun showState(state: String, screen: String, menu: JSONObject?) {
        ui.toolbar.subtitle = "$label · ${Format.state(state)}"
        ui.working.isVisible = state == "working" || state == "busy"
        ui.prompt.isVisible = state == "waiting"
        if (state != "waiting") {
            shownMenu = null
            return
        }
        // A menu Claude shows (permission, resume, choices) becomes a list to tap; anything
        // else falls back to the last lines of the screen.
        val key = menu?.toString() ?: screen
        if (key == shownMenu) return
        shownMenu = key
        ui.options.removeAllViews()
        if (menu == null) {
            ui.question.isVisible = false
            ui.screen.isVisible = true
            ui.screen.text = screen.lines().takeLast(12).joinToString("\n")
            return
        }
        ui.screen.isVisible = false
        val question = menu.optString("pregunta")
        ui.question.isVisible = question.isNotBlank()
        ui.question.text = question
        val options = menu.getJSONArray("opciones")
        for (i in 0 until options.length()) {
            val option = options.getJSONObject(i)
            val digit = option.getString("tecla")
            val button = layoutInflater.inflate(R.layout.item_option, ui.options, false) as MaterialButton
            button.text = getString(R.string.option, digit, option.getString("texto"))
            if (option.optBoolean("actual")) button.strokeColor = ContextCompat.getColorStateList(this, R.color.x_verde)
            button.setOnClickListener {
                ui.options.removeAllViews()
                ui.question.setText(R.string.sending_answer)
                pressKey(digit)
            }
            ui.options.addView(button)
        }
    }

    private fun send() {
        val text = ui.input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        // Optimistic: the bubble shows at once and the box is free again; the API call runs behind.
        ui.input.setText("")
        val bubble = Item.Msg(text, mine = true, time = "", pending = "Enviando…")
        items += bubble
        adapter.notifyItemInserted(items.size - 1)
        ui.messages.scrollToPosition(items.size - 1)
        fastUntil = System.currentTimeMillis() + 90_000
        lifecycleScope.launch {
            bubble.pending = try {
                api.send(host, session, text)
                "Enviado ✓"
            } catch (e: ApiException) {
                if (ui.input.text.isNullOrEmpty()) ui.input.setText(text) // nothing to retype
                "No se envió: ${e.message}"
            }
            val index = items.indexOf(bubble)
            if (index >= 0) adapter.notifyItemChanged(index)
        }
    }

    private fun pressKey(key: String) {
        lifecycleScope.launch {
            try {
                api.key(host, session, key)
                fastUntil = System.currentTimeMillis() + 90_000
                shownMenu = null
                delay(400)
                poll()
            } catch (e: ApiException) {
                Toast.makeText(this@ChatActivity, e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private sealed interface Item {
        class Msg(val text: String, val mine: Boolean, val time: String, var pending: String? = null) : Item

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
                0 -> ItemMessageBinding.inflate(inflater, parent, false).root
                1 -> ItemToolBinding.inflate(inflater, parent, false).root
                else -> ItemSystemBinding.inflate(inflater, parent, false).root
            }
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val ctx = this@ChatActivity
            when (val item = items[position]) {
                is Item.Msg -> {
                    val b = ItemMessageBinding.bind(holder.itemView)
                    b.text.text = item.text
                    b.time.text = item.pending ?: item.time
                    val params = b.bubble.layoutParams as FrameLayout.LayoutParams
                    params.gravity = if (item.mine) Gravity.END else Gravity.START
                    b.bubble.layoutParams = params
                    b.bubble.maxWidth(resources.displayMetrics.widthPixels * 82 / 100)
                    b.bubble.setBackgroundResource(
                        if (item.mine) R.drawable.bg_bubble_user else R.drawable.bg_bubble_claude
                    )
                    val ink = ContextCompat.getColor(ctx, if (item.mine) R.color.on_bubble_user else R.color.x_mineral)
                    b.text.setTextColor(ink)
                    b.time.setTextColor(if (item.mine) ink else ContextCompat.getColor(ctx, R.color.x_muted))
                }

                is Item.Tool -> {
                    val b = ItemToolBinding.bind(holder.itemView)
                    b.title.text = if (item.summary.isBlank()) "⚙ ${item.name}" else "⚙ ${item.name} · ${item.summary}"
                    b.result.isVisible = !item.result.isNullOrBlank()
                    b.result.text = item.result
                    b.result.setTextColor(
                        ContextCompat.getColor(ctx, if (item.error) android.R.color.holo_red_light else R.color.x_muted)
                    )
                }

                is Item.System -> ItemSystemBinding.bind(holder.itemView).text.text = item.text
            }
        }
    }

    private fun android.view.View.maxWidth(px: Int) {
        if (this is android.widget.LinearLayout) {
            (getChildAt(0) as? android.widget.TextView)?.maxWidth = px - 2 * paddingStart
        }
    }

    companion object {
        private const val EXTRA_HOST = "host"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_SESSION = "session"
        private const val EXTRA_NAME = "name"

        fun intent(context: Context, host: String, label: String, session: String, name: String): Intent =
            Intent(context, ChatActivity::class.java)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_LABEL, label)
                .putExtra(EXTRA_SESSION, session)
                .putExtra(EXTRA_NAME, name)
    }
}
