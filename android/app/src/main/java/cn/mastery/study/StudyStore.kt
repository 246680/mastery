package cn.mastery.study

import android.content.Context
import androidx.room.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

@Entity
data class LocalStudy(
    @PrimaryKey val account: String,
    val snapshot: String = "{}",
    val pending: String? = null
)

@Dao
interface StudyDao {
    @Query("SELECT * FROM LocalStudy WHERE account = :account")
    fun read(account: String): LocalStudy?

    @Upsert
    fun put(row: LocalStudy)
}

@Database(entities = [LocalStudy::class], version = 1, exportSchema = false)
abstract class StudyDatabase : RoomDatabase() {
    abstract fun studies(): StudyDao
}

class ApiError(val status: Int, val code: String, val retryAfter:Int = 0) : IOException(code)
class TurnError(message: String) : IOException(message)

private fun endpoint(host: String): String {
    if (BuildConfig.CLOUD_HOST.isEmpty()) return "http://$host"
    require(host == BuildConfig.CLOUD_HOST)
    return "https://$host"
}

internal fun request(
    host: String, path: String, token: String? = null,
    body: String? = null, key: String? = null, invite: String = "", device:String? = null
): JSONObject {
    val connection = URL("${endpoint(host)}/api/v1/$path").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = if (BuildConfig.CLOUD_HOST.isEmpty()) 3000 else 12000
        connection.readTimeout = when {
            path in listOf("courses/turns", "reviews") -> 165000
            path == "courses/transcribe" -> 75000
            path.startsWith("courses/photos") -> 45000
            path.startsWith("sources") -> 45000
            else -> 5000
        }
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        if (invite.isNotEmpty()) connection.setRequestProperty("X-Invite", invite)
        device?.let { connection.setRequestProperty("X-Device-ID", it) }
        token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        key?.let { connection.setRequestProperty("Idempotency-Key", it) }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            val bytes = body.toByteArray()
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        val status = connection.responseCode
        if (status !in 200..299) {
            val error = connection.errorStream?.bufferedReader()?.use { it.readText() }
            val code = error?.let { runCatching { JSONObject(it).getString("code") }.getOrNull() }
            throw ApiError(status, code ?: "HTTP_$status", connection.getHeaderFieldInt("Retry-After",0))
        }
        return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
        connection.disconnect()
    }
}

fun JSONArray.rows() = List(length()) { getJSONObject(it) }

fun JSONObject.textOrNull(key: String): String? = if (isNull(key)) null else getString(key)

data class Account(val host: String, val name: String, val id: String, val token: String)

class StudyStore(context: Context) {
    fun exportCards(user: Account, goal:String, legacy:Boolean) = request(user.host, "cards/export?goal_id=$goal&include_legacy=$legacy", user.token).getString("tsv")
    // In-place upgrades from the USB trial must not replay its pending commands to the cloud.
    private val storage = if (BuildConfig.CLOUD_HOST.isNotEmpty() && BuildConfig.APPLICATION_ID.endsWith(".studio"))
        "cloud-" + BuildConfig.CLOUD_HOST.replace(':', '-') + "-" else ""
    private val prefs = context.getSharedPreferences(storage + "auth", Context.MODE_PRIVATE)
    private val install = context.getSharedPreferences("installation", Context.MODE_PRIVATE)
    private val database = Room.databaseBuilder(context, StudyDatabase::class.java, storage + "lessons.db").build()
    private val dao get() = database.studies()

    fun account(): Account? {
        val token = prefs.getString("token", null) ?: return null
        return Account(prefs.getString("host", null)!!, prefs.getString("name", null)!!,
            prefs.getString("id", null)!!, token)
    }

    fun logout() = prefs.edit().clear().apply()

    fun login(host: String, name: String, password: String, register: Boolean, invite: String = ""): Account {
        val body = JSONObject().put("username", name).put("password", password).toString()
        if (register) request(host, "auth/register", body = body, invite = invite)
        val device = install.getString("id", null) ?: UUID.randomUUID().toString().also {
            install.edit().putString("id", it).apply()
        }
        val data = request(host, "auth/login", body = body, device = device)
        val account = Account(host, name, data.getString("user_id"), data.getString("access_token"))
        prefs.edit().putString("host", host).putString("name", name)
            .putString("id", account.id).putString("token", account.token).apply()
        return account
    }

    fun cached(user: Account) = dao.read(user.id) ?: LocalStudy(user.id)

    // Persist the exact command before sending. Only a confirmed snapshot clears it.
    @Synchronized
    fun sync(user: Account, path: String? = null, body: JSONObject? = null,
             progress: (String) -> Unit = {}): JSONObject {
        var local = cached(user)
        fun get(route: String) = request(user.host, route, user.token)
        fun send(route: String, payload: JSONObject, key: String) =
            request(user.host, route, user.token, payload.toString(), key)

        if (path != null && local.pending == null) {
            // A dropped connection since the last screen refresh must not enqueue a new offline answer.
            get("reviews/due")
            val command = JSONObject().put("path", path).put("body", body)
                .put("key", UUID.randomUUID().toString())
            local = local.copy(pending = command.toString())
            dao.put(local)
        }
        val sent = local.pending?.let { raw ->
            val command = JSONObject(raw)
            try {
                if (command.getString("path") == "advisor/turns") {
                    stream(user, command, local, progress)
                    null
                } else send(command.getString("path"), command.getJSONObject("body"), command.getString("key"))
            } catch (error: TurnError) {
                dao.put(local.copy(pending = null))
                throw error
            } catch (error: ApiError) {
                if (error.status in listOf(404, 409, 422) || (command.getString("path") in listOf("courses/turns","reviews") && error.status==503)) dao.put(local.copy(pending = null))
                throw error
            }
        }

        var study = get("study")
        val sid = study.textOrNull("session_id") ?: run {
            // Stable keys allow a failed first login to resume setup.
            val goal = send("goals", JSONObject().put("title", "用英语写改期通知")
                .put("daily_minutes", 20), "starter-goal-v1")
            val session = send("sessions", JSONObject().put("goal_id", goal.getString("goal_id"))
                .put("mode", "practice"), "starter-session-v1")
            study = get("study")
            session.getString("session_id")
        }
        val session = get("sessions/$sid")
        study.put("session", session)
        if (session.getString("state") == "waiting") study.put("question", get("sessions/$sid/next"))
        val feedback = if (sent?.has("attempt_id") == true) sent else
            (study.textOrNull("latest_attempt_id") ?: session.textOrNull("last_attempt_id"))
                ?.let { get("attempts/$it") }
        study.put("feedback", feedback)
        study.put("due", get("reviews/due").getJSONArray("items"))
        dao.put(LocalStudy(user.id, study.toString()))
        return study
    }

    private fun stream(user: Account, command: JSONObject, local: LocalStudy, progress: (String) -> Unit) {
        val connection = URL("${endpoint(user.host)}/api/v1/advisor/turns").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = if (BuildConfig.CLOUD_HOST.isEmpty()) 3000 else 12000
            connection.readTimeout = 80000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "text/event-stream")
            connection.setRequestProperty("Authorization", "Bearer ${user.token}")
            connection.setRequestProperty("Idempotency-Key", command.getString("key"))
            command.textOrNull("cursor")?.let { connection.setRequestProperty("Last-Event-ID", it) }
            connection.outputStream.use { it.write(command.getJSONObject("body").toString().toByteArray()) }
            if (connection.responseCode != 200) throw ApiError(connection.responseCode, "TURN_FAILED")
            var id = ""
            var event = ""
            connection.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: throw IOException("Incomplete turn")
                    when {
                        line.startsWith("id:") -> id = line.substringAfter(':').trim()
                        line.startsWith("event:") -> event = line.substringAfter(':').trim()
                        line.startsWith("data:") -> {
                            val payload = JSONObject(line.substringAfter(':'))
                            when (event) {
                                "committed" -> return
                                "error" -> throw TurnError(payload.getString("text"))
                                "delta" -> {
                                    progress(payload.getString("text"))
                                    command.put("cursor", id)
                                    dao.put(local.copy(pending = command.toString()))
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        @Volatile private var instance: StudyStore? = null
        fun shared(context: Context) = instance ?: synchronized(this) {
            instance ?: StudyStore(context.applicationContext).also { instance = it }
        }
    }
}
