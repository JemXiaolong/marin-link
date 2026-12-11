package mx.xiuman.marinlink

import android.content.Context
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Shared formatting: session state labels and colors, times in the phone's zone. */
object Format {
    private val hour = DateTimeFormatter.ofPattern("HH:mm")
    private val day = DateTimeFormatter.ofPattern("dd/MM")

    fun state(state: String): String = when (state) {
        "idle" -> "En espera"
        "working", "busy" -> "Trabajando…"
        "waiting" -> "Espera tu respuesta"
        else -> state
    }

    fun stateColor(context: Context, state: String): Int = ContextCompat.getColor(
        context,
        when (state) {
            "working", "busy" -> R.color.x_neon
            "waiting" -> R.color.x_verde
            else -> R.color.x_muted
        },
    )

    fun epoch(seconds: Long): String {
        val time = Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault())
        return if (time.toLocalDate() == LocalDate.now()) hour.format(time) else day.format(time)
    }

    fun iso(value: String?): String = value?.let {
        runCatching { hour.format(Instant.parse(it).atZone(ZoneId.systemDefault())) }.getOrNull()
    }.orEmpty()
}
