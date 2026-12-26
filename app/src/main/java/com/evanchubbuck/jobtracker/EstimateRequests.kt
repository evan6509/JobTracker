package com.evanchubbuck.jobtracker

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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

private suspend fun estimateCall(serverUrl: String, serverKey: String, method: String, path: String): String =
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
            when (val code = connection.responseCode) {
                200 -> connection.inputStream.bufferedReader().use { it.readText() }
                401 -> throw EstimateException("The server rejected the password. Check it in Settings.")
                404 -> throw EstimateException("That server doesn't have estimate requests. Check the address in Settings.")
                else -> throw EstimateException("The server couldn't do that (error $code).")
            }
        } finally { connection.disconnect() }
    }

internal suspend fun fetchEstimates(serverUrl: String, serverKey: String): List<EstimateRequest> =
    parseEstimates(estimateCall(serverUrl, serverKey, "GET", "/api/estimates"))

internal suspend fun deleteEstimate(serverUrl: String, serverKey: String, id: String) {
    estimateCall(serverUrl, serverKey, "DELETE", "/api/estimates/$id")
}

/** The requests that came in after [lastSeen], oldest first. */
internal fun unseen(requests: List<EstimateRequest>, lastSeen: Long) =
    requests.filter { it.receivedAt > lastSeen }.sortedBy { it.receivedAt }

/** Notifications for new requests. Android runs [EstimateCheckService] about every 15 minutes, less often when the phone is idle. */
internal object EstimateAlerts {
    const val OPEN_REQUESTS = "open_requests"
    private const val CHANNEL = "estimate_requests"
    private const val JOB_ID = 4201
    private const val INTERVAL = 15 * 60 * 1000L
    private fun prefs(context: Context) = context.getSharedPreferences("estimate_alerts", Context.MODE_PRIVATE)

    fun enabled(context: Context) = prefs(context).getBoolean("enabled", false) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun turnOn(context: Context) {
        prefs(context).edit().putBoolean("enabled", true).apply()
        schedule(context)
    }

    /** Keeps an existing schedule, because replacing it would start the wait over. */
    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!enabled(context) || scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, EstimateCheckService::class.java))
            .setPeriodic(INTERVAL).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
    }

    /** Requests already shown in the app don't need a notification. */
    fun markSeen(context: Context, requests: List<EstimateRequest>) {
        val newest = requests.maxOfOrNull { it.receivedAt } ?: return
        if (newest > prefs(context).getLong("last_seen", 0)) prefs(context).edit().putLong("last_seen", newest).commit()
    }

    suspend fun check(context: Context) {
        if (!enabled(context)) return
        val settings = context.getSharedPreferences("job_tracker_settings", Context.MODE_PRIVATE)
        val requests = fetchEstimates(settings.getString("requests_server_url", "").orEmpty(),
            settings.getString("requests_server_key", "").orEmpty())
        unseen(requests, prefs(context).getLong("last_seen", 0)).forEach { show(context, it.id, it.project) }
        markSeen(context, requests)
    }

    @SuppressLint("MissingPermission") // areNotificationsEnabled is false without the permission.
    private fun show(context: Context, id: String, project: String) {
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

class EstimateCheckService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            // Offline or a server problem: the next check tries again, and the app shows the error when it is opened.
            runCatching { EstimateAlerts.check(this@EstimateCheckService) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
