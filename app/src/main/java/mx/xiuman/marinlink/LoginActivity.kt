package mx.xiuman.marinlink

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import mx.xiuman.marinlink.databinding.ActivityLoginBinding

/** Odoo login; skipped while the stored token is still valid. */
class LoginActivity : AppCompatActivity() {
    private lateinit var ui: ActivityLoginBinding
    private lateinit var api: Api

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(this)
        if (api.token != null) {
            openSessions()
            return
        }
        ui = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.entrar.setOnClickListener { submit() }
        ui.password.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_DONE).also { if (it) submit() }
        }
    }

    private fun submit() {
        val login = ui.login.text?.toString()?.trim().orEmpty()
        val password = ui.password.text?.toString().orEmpty()
        if (login.isEmpty() || password.isEmpty()) return
        ui.error.visibility = View.GONE
        ui.progress.visibility = View.VISIBLE
        ui.entrar.isEnabled = false
        lifecycleScope.launch {
            try {
                api.login(login, password)
                openSessions()
            } catch (e: ApiException) {
                ui.error.text = e.message
                ui.error.visibility = View.VISIBLE
            } finally {
                ui.progress.visibility = View.INVISIBLE
                ui.entrar.isEnabled = true
            }
        }
    }

    private fun openSessions() {
        startActivity(Intent(this, SessionsActivity::class.java))
        finish()
    }
}
