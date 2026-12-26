package com.evanchubbuck.jobtracker

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A free-estimate request sent from the company website. The server keeps these; the app only reads them. */
internal data class EstimateRequest(
    val id: String, val receivedAt: Long, val name: String, val phone: String, val email: String,
    val address: String, val project: String, val timing: String, val details: String
)

internal fun parseEstimates(json: String): List<EstimateRequest> {
    val array = JSONObject(json).optJSONArray("estimates") ?: JSONArray()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.map {
        EstimateRequest(it.getString("id"), it.optLong("receivedAt"), it.optString("name"), it.optString("phone"),
            it.optString("email"), it.optString("address"), it.optString("project"), it.optString("timing"), it.optString("details"))
    }
}

/** A draft job with the customer's answers filled in. A phone number the editor would reject goes in the description. */
internal fun EstimateRequest.toDraftJob(): Job {
    val digits = phone.filter(Char::isDigit).let { if (it.length == 11 && it.startsWith("1")) it.drop(1) else it }
    val clientPhone = when {
        digits.length == 10 -> digits
        validPhone(phone) -> phone
        else -> ""
    }
    val notes = listOf(details, if (timing.isBlank()) "" else "Timing: $timing", if (email.isBlank()) "" else "Email: $email",
        if (clientPhone.isBlank()) "Phone: $phone" else "")
    return Job(title = "$project, $name", clients = listOf(Person(name, clientPhone)), address = address,
        description = notes.filter { it.isNotBlank() }.joinToString("\n"))
}

internal fun isServerUrl(url: String) = url.trim().startsWith("https://")

internal class EstimateException(message: String) : Exception(message)

private suspend fun estimateCall(serverUrl: String, serverKey: String, method: String, path: String, body: JSONObject? = null): String =
    withContext(Dispatchers.IO) {
        if (!isServerUrl(serverUrl) || serverKey.isBlank()) {
            throw EstimateException("Add your server address and password in Settings first.")
        }
        val connection = (URL(serverUrl.trim().trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("X-Upload-Key", serverKey.trim())
        }
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            when (val code = connection.responseCode) {
                200 -> connection.inputStream.bufferedReader().use { it.readText() }
                401 -> throw EstimateException("The server rejected the password. Check it in Settings.")
                404 -> throw EstimateException("This isn't set up on your server yet.")
                else -> throw EstimateException("The server couldn't do that (error $code).")
            }
        } finally { connection.disconnect() }
    }

internal suspend fun fetchEstimates(serverUrl: String, serverKey: String): List<EstimateRequest> =
    parseEstimates(estimateCall(serverUrl, serverKey, "GET", "/api/estimates"))

internal suspend fun deleteEstimate(serverUrl: String, serverKey: String, id: String) {
    estimateCall(serverUrl, serverKey, "DELETE", "/api/estimates/$id")
}

/**
 * Notifications for new requests. The Firebase settings come from the server instead of the build,
 * so the app builds and runs normally without a Firebase project.
 */
internal object EstimateAlerts {
    const val OPEN_REQUESTS = "open_requests"
    private const val CHANNEL = "estimate_requests"
    private val configKeys = listOf("projectId", "senderId", "appId", "apiKey")
    private fun prefs(context: Context) = context.getSharedPreferences("estimate_alerts", Context.MODE_PRIVATE)

    fun enabled(context: Context) = prefs(context).getBoolean("enabled", false) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** Must run at every process start: a push can start the app with no screen open. */
    fun initialize(context: Context): Boolean {
        if (FirebaseApp.getApps(context).isNotEmpty()) return true
        val saved = configKeys.associateWith { prefs(context).getString(it, "").orEmpty() }
        if (saved.values.any { it.isBlank() }) return false
        FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setProjectId(saved.getValue("projectId")).setGcmSenderId(saved.getValue("senderId"))
            .setApplicationId(saved.getValue("appId")).setApiKey(saved.getValue("apiKey")).build())
        return true
    }

    /** Gets the Firebase settings from the server, then tells the server to notify this phone. */
    suspend fun register(context: Context, serverUrl: String, serverKey: String) {
        val config = JSONObject(estimateCall(serverUrl, serverKey, "GET", "/api/push-config?app=${context.packageName}"))
        prefs(context).edit().apply { configKeys.forEach { putString(it, config.getString(it)) } }.commit()
        val token = withContext(Dispatchers.IO) {
            check(initialize(context)) { "Firebase settings are missing." }
            Tasks.await(FirebaseMessaging.getInstance().token)
        }
        sendToken(serverUrl, serverKey, token)
        prefs(context).edit().putBoolean("enabled", true).apply()
    }

    suspend fun sendToken(serverUrl: String, serverKey: String, token: String) {
        estimateCall(serverUrl, serverKey, "POST", "/api/devices", JSONObject().put("token", token))
    }

    @SuppressLint("MissingPermission") // areNotificationsEnabled is false without the permission.
    fun show(context: Context, id: String, project: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName("Estimate requests").build())
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).putExtra(OPEN_REQUESTS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(id.hashCode(), NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_schedule)
            .setContentTitle("New estimate request" + if (project.isBlank()) "" else ": $project")
            .setContentText("Tap to see the details.").setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true).setContentIntent(open).build())
    }
}

class JobTrackerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        EstimateAlerts.initialize(this)
    }
}

class EstimateMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] == "estimate") {
            EstimateAlerts.show(this, message.data["id"].orEmpty(), message.data["project"].orEmpty())
        }
    }

    // Called on a background thread. If this fails, the app registers again the next time it opens.
    override fun onNewToken(token: String) {
        if (!EstimateAlerts.enabled(this)) return
        val settings = getSharedPreferences("job_tracker_settings", MODE_PRIVATE)
        runCatching {
            runBlocking {
                EstimateAlerts.sendToken(settings.getString("requests_server_url", "").orEmpty(),
                    settings.getString("requests_server_key", "").orEmpty(), token)
            }
        }
    }
}
