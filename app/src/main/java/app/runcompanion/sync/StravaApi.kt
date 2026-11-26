package app.runcompanion.sync

import android.net.Uri
import app.runcompanion.BuildConfig
import app.runcompanion.core.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** A non-2xx reply from Strava. 401 means the sign-in is no longer valid; 429 and 5xx are worth retrying. */
class StravaHttpException(val code: Int, val body: String) : IOException("Strava replied $code: ${body.take(300)}")

data class StravaUpload(val id: Long, val activityId: Long?, val error: String?, val status: String?)

/**
 * The few Strava API calls the app needs: OAuth sign-in, token refresh, and FIT upload.
 * Uses the personal Strava API app whose keys are in local.properties (see README).
 */
object StravaApi {
    private const val BASE = "https://www.strava.com"
    const val REDIRECT_URI = "runcompanion://localhost/strava"
    const val SCOPE = "activity:write"

    val clientId: String get() = BuildConfig.STRAVA_CLIENT_ID
    private val clientSecret: String get() = BuildConfig.STRAVA_CLIENT_SECRET

    /** False until the Strava API keys have been added to local.properties and the app rebuilt. */
    val configured: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    /** The sign-in page. Opens in the Strava app if it's installed, otherwise in the browser. */
    fun authorizeUri(state: String): Uri = Uri.parse("$BASE/oauth/mobile/authorize").buildUpon()
        .appendQueryParameter("client_id", clientId)
        .appendQueryParameter("redirect_uri", REDIRECT_URI)
        .appendQueryParameter("response_type", "code")
        .appendQueryParameter("approval_prompt", "auto")
        .appendQueryParameter("scope", SCOPE)
        .appendQueryParameter("state", state)
        .build()

    fun exchangeCode(code: String): StravaAccount = tokenRequest(
        mapOf("client_id" to clientId, "client_secret" to clientSecret, "code" to code, "grant_type" to "authorization_code"),
        previous = null,
    )

    fun refresh(account: StravaAccount): StravaAccount = tokenRequest(
        mapOf("client_id" to clientId, "client_secret" to clientSecret, "refresh_token" to account.refreshToken, "grant_type" to "refresh_token"),
        previous = account,
    )

    fun deauthorize(accessToken: String) {
        request("POST", "$BASE/oauth/deauthorize", token = accessToken, form = emptyMap())
    }

    /** Send a FIT file. Strava processes it in the background; poll [uploadStatus] until it has an activity id or an error. */
    fun upload(accessToken: String, fit: ByteArray, name: String, description: String, externalId: String): StravaUpload {
        val boundary = "----RunCompanion" + UUID.randomUUID().toString().replace("-", "")
        val body = ByteArrayOutputStream()
        fun field(key: String, value: String) {
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n".toByteArray())
            body.write(value.toByteArray())
            body.write("\r\n".toByteArray())
        }
        field("data_type", "fit")
        field("name", name)
        field("description", description)
        field("external_id", externalId)
        body.write(
            ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$externalId.fit\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
        )
        body.write(fit)
        body.write("\r\n--$boundary--\r\n".toByteArray())
        val reply = request(
            "POST", "$BASE/api/v3/uploads", token = accessToken,
            rawBody = body.toByteArray(), contentType = "multipart/form-data; boundary=$boundary",
        )
        return parseUpload(reply)
    }

    fun uploadStatus(accessToken: String, uploadId: Long): StravaUpload =
        parseUpload(request("GET", "$BASE/api/v3/uploads/$uploadId", token = accessToken))

    // ---- plumbing ----

    private fun tokenRequest(form: Map<String, String>, previous: StravaAccount?): StravaAccount {
        val m = Json.parse(request("POST", "$BASE/oauth/token", form = form)) as? Map<*, *>
            ?: throw IOException("Unexpected reply from Strava")
        val athlete = m["athlete"] as? Map<*, *>
        val name = athlete?.let { listOfNotNull(it["firstname"] as? String, it["lastname"] as? String).joinToString(" ").trim() }
        return StravaAccount(
            accessToken = m["access_token"] as? String ?: throw IOException("Strava sent no access token"),
            refreshToken = m["refresh_token"] as? String ?: previous?.refreshToken ?: throw IOException("Strava sent no refresh token"),
            expiresAt = (m["expires_at"] as? Number)?.toLong() ?: 0L,
            athleteName = name?.takeIf { it.isNotEmpty() } ?: previous?.athleteName ?: "Strava athlete",
            athleteId = (athlete?.get("id") as? Number)?.toLong() ?: previous?.athleteId ?: 0L,
            scope = previous?.scope ?: SCOPE,
        )
    }

    private fun parseUpload(text: String): StravaUpload {
        val m = Json.parse(text) as? Map<*, *> ?: throw IOException("Unexpected reply from Strava")
        return StravaUpload(
            id = (m["id"] as? Number)?.toLong() ?: (m["id_str"] as? String)?.toLongOrNull() ?: throw IOException("Strava sent no upload id"),
            activityId = (m["activity_id"] as? Number)?.toLong(),
            error = (m["error"] as? String)?.takeIf { it.isNotBlank() },
            status = m["status"] as? String,
        )
    }

    private fun request(
        method: String,
        url: String,
        token: String? = null,
        form: Map<String, String>? = null,
        rawBody: ByteArray? = null,
        contentType: String? = null,
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("Accept", "application/json")
            token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            val body = rawBody ?: form?.entries?.joinToString("&") { (k, v) ->
                URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
            }?.toByteArray()
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType ?: "application/x-www-form-urlencoded")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().decodeToString() } ?: ""
            if (code !in 200..299) throw StravaHttpException(code, text)
            return text
        } finally {
            conn.disconnect()
        }
    }
}
