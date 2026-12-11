package mx.xiuman.marinlink

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity

/** The open session: only in memory, so closing the app ends it. */
object Session {
    private const val AWAY_MS = 2 * 60_000L
    private var expires = 0L
    private var visible = 0
    private var leftAt = 0L
    var locking = false

    var token: String? = null
        private set

    fun open(value: String, seconds: Long) {
        token = value
        expires = SystemClock.elapsedRealtime() + seconds * 1000
        leftAt = 0
    }

    fun close() {
        token = null
    }

    fun started(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now >= expires || (visible == 0 && leftAt > 0 && now - leftAt > AWAY_MS)) close()
        visible++
        return token != null
    }

    fun stopped() {
        visible--
        if (visible == 0) leftAt = SystemClock.elapsedRealtime()
    }
}

/** A screen that shows nothing new without an open session: it sends the user to unlock. */
abstract class LockedActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The list of recent apps shows a blank card instead of the conversation.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
    }

    override fun onStart() {
        super.onStart()
        if (!Session.started()) lock()
    }

    override fun onStop() {
        super.onStop()
        Session.stopped()
    }

    /** Unlock on top of this screen, which stays as it was (a half-written message included). */
    protected fun lock() {
        Session.close()
        if (Session.locking) return
        Session.locking = true
        startActivity(Intent(this, LoginActivity::class.java).putExtra(LoginActivity.RETURN, true))
    }
}
