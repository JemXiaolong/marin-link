package mx.xiuman.marinlink

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Error the API answered (or a network failure), with the message to show as is. */
class ApiException(val code: Int, message: String) : Exception(message)

/** Client of marin-link-api. The phone stores its device id; the session token is only in [Session]. */
class Api(context: Context) {
    private val prefs = context.getSharedPreferences("marin_link", Context.MODE_PRIVATE)
    private val json = "application/json; charset=utf-8".toMediaType()

    init {
        if (prefs.contains("token")) prefs.edit { clear() } // up to 0.2.0: password login
    }

    val device: String? get() = prefs.getString("dispositivo", null)
    val userName: String? get() = prefs.getString("nombre", null)

    suspend fun pair(activity: Activity, code: String) {
        val key = withContext(Dispatchers.Default) { DeviceKey.create() }
        val signature = DeviceKey.sign(activity, "Vincular este cel", "marin-link:vincular:$code")
        val res = call(
            "POST",
            "/vincular",
            JSONObject().put("codigo", code).put("llave", key).put("firma", signature)
                .put("modelo", "${Build.MANUFACTURER} ${Build.MODEL}"),
            auth = false
        )
        prefs.edit {
            putString("dispositivo", res.getString("dispositivo"))
            putString("nombre", res.getString("nombre"))
        }
    }

    suspend fun unlock(activity: Activity) {
        val id = device ?: return
        try {
            val challenge = call("POST", "/reto", JSONObject().put("dispositivo", id), auth = false).getString("reto")
            val signature = DeviceKey.sign(activity, "Desbloquear Marin Link", "marin-link:abrir:$id:$challenge")
            val res = call(
                "POST",
                "/abrir",
                JSONObject().put("dispositivo", id).put("reto", challenge).put("firma", signature),
                auth = false
            )
            Session.open(res.getString("token"), res.getLong("segundos"))
        } catch (e: ApiException) {
            if (e.code == 403) forget()
            throw e
        }
    }

    /** Unpair on the server, then drop the key; offline it fails, so the server never keeps a phone we forgot. */
    suspend fun unpair() {
        call("POST", "/desvincular", JSONObject())
        forget()
    }

    fun forget() {
        Session.close()
        prefs.edit { clear() }
        DeviceKey.delete()
    }

    suspend fun sessions(): JSONObject = call("GET", "/sesiones")

    suspend fun events(host: String, session: String, offset: Long): JSONObject =
        call("GET", "/eventos?equipo=$host&sesion=$session&offset=$offset")

    suspend fun send(host: String, session: String, text: String) {
        call("POST", "/enviar", JSONObject().put("equipo", host).put("sesion", session).put("texto", text))
    }

    suspend fun key(host: String, session: String, key: String) {
        call("POST", "/tecla", JSONObject().put("equipo", host).put("sesion", session).put("tecla", key))
    }

    suspend fun newSession(host: String): String =
        call("POST", "/nueva", JSONObject().put("equipo", host)).getString("sesion")

    private suspend fun call(method: String, path: String, body: JSONObject? = null, auth: Boolean = true): JSONObject =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(BuildConfig.API_BASE + path)
            if (auth) {
                val token = Session.token ?: throw ApiException(401, "Desbloquea la app.")
                builder.header("Authorization", "Bearer $token")
            }
            if (method == "POST") builder.post((body ?: JSONObject()).toString().toRequestBody(json))
            try {
                http.newCall(builder.build()).execute().use { resp ->
                    val text = resp.body.string()
                    val data = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
                    if (!resp.isSuccessful) {
                        if (resp.code == 401 && auth) Session.close()
                        throw ApiException(resp.code, data.optString("error", "Error ${resp.code}"))
                    }
                    data
                }
            } catch (e: IOException) {
                throw ApiException(0, "Sin conexión con el servidor.")
            }
        }

    companion object {
        /** One connection pool for the API and the updates. */
        val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
