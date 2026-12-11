package mx.xiuman.marinlink

import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import mx.xiuman.marinlink.databinding.ActivityLoginBinding

/** The door: pairs the phone with a single-use code the first time, then unlocks with fingerprint or PIN. */
class LoginActivity : AppCompatActivity() {
    private lateinit var ui: ActivityLoginBinding
    private lateinit var api: Api
    private val updates by lazy { UpdateDialog(this) }
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(this)
        if (Session.token != null) {
            enter()
            return
        }
        ui = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.entrar.setOnClickListener { submit() }
        ui.codigo.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_DONE).also { if (it) submit() }
        }
        // Back must not uncover the locked screen below.
        onBackPressedDispatcher.addCallback(this) { moveTaskToBack(true) }
        ui.toolbar.menu.add(0, 1, 0, R.string.buscar_actualizacion)
        ui.toolbar.setOnMenuItemClickListener { updates.check(manual = true); true }
        show()
        // Paired, the fingerprint comes first and the session list looks for updates.
        if (api.device != null) submit() else updates.check(manual = false, always = true)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) Session.locking = false
    }

    private fun show() {
        val paired = api.device != null
        ui.codigoCaja.isVisible = !paired
        ui.ayuda.setText(if (paired) R.string.desbloquea_ayuda else R.string.vincula_ayuda)
        ui.entrar.setText(if (paired) R.string.desbloquear else R.string.vincular)
    }

    private fun submit() {
        val code = ui.codigo.text?.toString().orEmpty().uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        if (busy || (api.device == null && code.isEmpty())) return
        busy = true
        ui.error.isVisible = false
        ui.progress.isInvisible = false
        ui.entrar.isEnabled = false
        lifecycleScope.launch {
            try {
                if (api.device == null) {
                    api.pair(this@LoginActivity, code)
                    show()
                }
                api.unlock(this@LoginActivity)
                enter()
            } catch (e: ApiException) {
                fail(e.message)
            } catch (e: UnlockException) {
                if (e.lost) api.forget()
                fail(e.message)
            } finally {
                busy = false
                ui.progress.isInvisible = true
                ui.entrar.isEnabled = true
            }
        }
    }

    private fun fail(message: String?) {
        show()
        ui.error.text = message
        ui.error.isVisible = true
    }

    private fun enter() {
        if (!intent.getBooleanExtra(RETURN, false)) startActivity(Intent(this, SessionsActivity::class.java))
        finish()
    }

    companion object {
        const val RETURN = "volver"
    }
}
