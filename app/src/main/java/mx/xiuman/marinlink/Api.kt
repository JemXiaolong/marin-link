package mx.xiuman.marinlink

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Error the API answered (or a network failure), with the message to show as is. */
class ApiException(val code: Int, message: String) : Exception(message)

/** Client of marin-link-api: the token lives in the app's private preferences. */
class Api(context: Context) {
    private val prefs = context.getSharedPreferences("marin_link", Context.MODE_PRIVATE)
    private val json = "application/json; charset=utf-8".toMediaType()

    var token: String?
        get() = prefs.getString("token", null)
        private set(value) = prefs.edit().putString("token", value).apply()

    var userName: String?
        get() = prefs.getString("nombre", null)
        private set(value) = prefs.edit().putString("nombre", value).apply()

    suspend fun login(login: String, password: String) {
        val res = call("POST", "/login", JSONObject().put("login", login).put("password", password), auth = false)
        token = res.getString("token")
        userName = res.optString("nombre", login)
    }

    suspend fun logout() {
        runCatching { call("POST", "/logout", JSONObject()) }
        prefs.edit().clear().apply()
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
            if (auth) token?.let { builder.header("Authorization", "Bearer $it") }
            if (method == "POST") builder.post((body ?: JSONObject()).toString().toRequestBody(json))
            try {
                http.newCall(builder.build()).execute().use { resp ->
                    val text = resp.body.string()
                    val data = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
                    if (!resp.isSuccessful) {
                        if (resp.code == 401 && auth) prefs.edit().clear().apply()
                        throw ApiException(resp.code, data.optString("error", "Error ${resp.code}"))
                    }
                    data
                }
            } catch (e: IOException) {
                throw ApiException(0, "Sin conexión con el servidor.")
            }
        }

    companion object {
        private val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
