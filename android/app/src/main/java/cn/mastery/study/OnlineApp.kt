package cn.mastery.study

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant

@Composable
fun OnlineApp(store: StudyStore, demo: () -> Unit) {
    var account by remember { mutableStateOf(store.account()) }
    val trialPort = if (BuildConfig.APPLICATION_ID.endsWith(".week") || BuildConfig.APPLICATION_ID.endsWith(".rehearsal")) 8014 else 8000
    var host by remember { mutableStateOf(account?.host ?: BuildConfig.CLOUD_HOST.ifEmpty { "127.0.0.1:$trialPort" }) }
    var expired by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = Mist) {
        val user = account
        if (user == null) {
            Login(store, host, expired, demo, { host = it }) {
                expired = false
                account = it
            }
        } else key(user.id) {
            Dashboard(store, user) {
                expired = it
                store.logout()
                account = null
            }
        }
    }
}

@Composable
private fun Login(store: StudyStore, host: String, expired: Boolean, demo: () -> Unit,
                  changeHost: (String) -> Unit, authenticated: (Account) -> Unit) {
    var name by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(if (expired) "登录已过期，请重新登录以继续同步。" else "") }
    val scope = rememberCoroutineScope()
    fun enter(register: Boolean) {
        if (name.isBlank() || password.length < 8) {
            message = "请填写用户名和至少 8 位密码。"
            return
        }
        busy = true
        scope.launch {
            try {
                authenticated(withContext(Dispatchers.IO) { store.login(host, name.trim(), password, register, invite.trim()) })
            } catch (e: ApiError) {
                message = when (e.status) {
                    403 -> "请核对注册邀请码。"
                    409 -> "该用户名已注册，请直接登录。"
                    401 -> "用户名或密码有误。"
                    else -> "登录失败，请检查服务和输入。"
                }
            } catch (e: java.io.IOException) {
                message = if (BuildConfig.CLOUD_HOST.isNotEmpty()) "连接失败，请检查网络、系统时间及服务状态。" else "连接失败，请检查电脑后端和端口转发。"
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Spacer(Modifier.height(28.dp))
        Text("学有所成", fontSize = 32.sp, color = Pine)
        Heading("登录后继续学习")
        Panel {
            OutlinedTextField(name, { name = it }, label = { Text("用户名") }, singleLine = true,
                enabled = !busy, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("密码") }, singleLine = true,
                enabled = !busy, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            if (BuildConfig.CLOUD_HOST.isNotEmpty()) {
                OutlinedTextField(invite, { invite = it }, label = { Text("注册邀请码（登录可空）") },
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                Text("云端试用 · 生成学习地图及资料题时会将学习描述或选中片段发送给 DeepSeek。请勿提交敏感信息。", color = Muted)
            }
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            Button({ enter(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("登录") }
            TextButton({ enter(true) }, enabled = !busy) { Text("注册并登录") }
        }
        if (BuildConfig.DEBUG) {
            Text("开发服务器  $host", color = Muted)
            TextButton({ changeHost(if (host.startsWith("127.")) "10.0.2.2:8000" else "127.0.0.1:8000") },
                enabled = !busy) { Text(if (host.startsWith("127.")) "切换至标准模拟器地址" else "切换至 USB 转发地址") }
            TextButton(demo, enabled = !busy) { Text("本地演示") }
        }
    }
}

private enum class Screen { Home, Question, Result, Cards, Advisor, English, Campus, Memory, Library, Quiz, Maps, Week }

@Composable
private fun Dashboard(store: StudyStore, user: Account, logout: (Boolean) -> Unit) {
    var data by remember { mutableStateOf(JSONObject()) }
    var mapSource by remember { mutableStateOf<JSONObject?>(null) }
    var screen by remember { mutableStateOf(Screen.Home) }
    var busy by remember { mutableStateOf(false) }
    var online by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var streaming by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun sync(path: String? = null, body: JSONObject? = null, target: Screen = screen) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    store.sync(user, path, body) { text -> scope.launch { streaming = text } }
                }
                data = updated
                online = true
                notice = ""
                screen = if (target == Screen.Question && !updated.has("question")) Screen.Home else target
            } catch (e: TurnError) {
                notice = e.message ?: "请刷新后重试"
            } catch (e: ApiError) {
                if (e.status == 401) logout(true)
                online = false
                notice = if (e.status in 400..499) "进度已变化，请刷新后继续。" else "服务暂不可用，当前只读。"
            } catch (e: java.io.IOException) {
                online = false
                notice = "离线只读 · 连接恢复后请重新同步"
            } catch (e: org.json.JSONException) {
                online = false
                notice = "响应不完整，请重新同步。"
            } finally {
                streaming = ""
                busy = false
            }
        }
    }
    LaunchedEffect(user) {
        data = JSONObject(withContext(Dispatchers.IO) { store.cached(user).snapshot })
        sync()
    }
    LaunchedEffect(user, online, screen) {
        while (true) {
            delay(if (online) 30000 else 8000)
            if (!online || screen == Screen.Home) sync()
        }
    }
    BackHandler(screen != Screen.Home) { if (!busy) screen = Screen.Home }
    val question = data.optJSONObject("question")
    val feedback = data.optJSONObject("feedback")
    val cards = data.optJSONArray("mistakes")?.rows().orEmpty()
    val due = data.optJSONArray("due")?.rows().orEmpty()
    val reviewing = data.optBoolean("reviewing")
    val enabled = online && !busy
    val count = if (reviewing || question == null) 2 else if (question.getString("item_version_id") == "q1-v1") 0 else 1
    val englishVersion = if (screen == Screen.English) data.optJSONObject("english")?.optInt("version") else null
    val campus = data.optJSONObject("campus")
    val memories = data.optJSONArray("memory")?.rows().orEmpty()
    val ready = memories.count { it.getBoolean("due") }
    val mailVersion = if (screen == Screen.Campus) campus?.optInt("version") else null
    var mailText by remember(user.id, campus?.optString("stage"), campus?.optJSONArray("editions")?.length()) {
        mutableStateOf<String?>(null)
    }
    fun openMail() { if (!busy) screen = Screen.Campus }
    key(screen, question?.optString("attempt_token"), englishVersion, mailVersion) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (screen == Screen.Home) {
                    Text(user.name, color = Pine, fontSize = 20.sp, modifier = Modifier.weight(1f))
                    TextButton({ sync() }, enabled = !busy) { Text("刷新") }
                    TextButton({ logout(false) }, enabled = !busy) { Text("退出账号") }
                } else {
                    TextButton({ screen = Screen.Home }, enabled = !busy) {
                        val interviewing = screen == Screen.Advisor && data.optJSONObject("advisor")?.isNull("field") == false
                        Text(if (screen == Screen.Question || interviewing) "暂停学习" else "返回今日")
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (busy && streaming.isNotBlank()) Text(streaming, color = Pine)
            if (notice.isNotEmpty()) {
                Text(notice, color = Muted)
                TextButton({ sync() }, enabled = !busy) { Text("重新同步") }
            }
            if (!data.has("session")) return@Column
            val advisor = data.optJSONObject("advisor")
            val english = data.optJSONObject("english")
            fun openEnglish() {
                if (!busy) screen = Screen.English
            }
            when (screen) {
                Screen.Week -> data.optJSONObject("week")?.let { WeekPage(it, enabled) { body -> sync("followup",body) } }
                Screen.Quiz -> QuizPage(user, enabled, data) { answer -> sync("quiz-attempts", answer) }
                Screen.Library -> LibraryPage(user, data.getJSONObject("session").getString("goal_id")) {
                    mapSource = it
                    screen = Screen.Maps
                }
                Screen.Maps -> MapsPage(user, mapSource) { screen = Screen.Library }
                Screen.Memory -> MemoryPage(memories, enabled, { store.exportCards(user) }) {
                    sync("reviews", it)
                }
                Screen.Campus -> if (campus != null) {
                    CampusMail(campus, enabled, mailText, { mailText = it }) { action, text, dimension, edition ->
                        sync("cases/campus/submissions", JSONObject().put("version", campus.getInt("version"))
                            .put("action", action).put("text", text).put("dimension", dimension).put("edition", edition))
                    }
                }
                Screen.English -> if (english != null) {
                    if (english.getString("stage") == "menu") {
                        TextButton({ screen = Screen.Quiz }, enabled = enabled) { Text("练习已审核的材料题") }
                    }
                    EnglishPractice(english, enabled) { action, value ->
                        sync("english/turns", JSONObject().put("version", english.getInt("version"))
                            .put("action", action).put("value", value))
                    }
                }
                Screen.Advisor -> if (advisor != null) {
                    if (campus != null && advisor.getString("role") == "案例") {
                        TextButton(onClick = ::openMail) { Text("进入改期邮件实战") }
                    }
                    if (english != null && advisor.getString("role") in listOf("导师", "考官")) {
                        TextButton(onClick = ::openEnglish) { Text("进入英语训练") }
                    }
                    key(advisor.getInt("version")) {
                        Advisor(advisor, enabled) { body ->
                            sync("advisor/turns", body.put("version", advisor.getInt("version")))
                        }
                    }
                }
                Screen.Home -> {
                    data.optJSONObject("week")?.let { week ->
                        Button({ screen = Screen.Week }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                            Text(if(week.optJSONObject("next") != null) "七日复测 · 有待答任务" else "七日复测")
                        }
                    }
                    if (advisor != null && due.isEmpty()) {
                        MapEntry(advisor) { if (!busy) screen = Screen.Advisor }
                    }
                    val label = when {
                        reviewing -> "继续复测"
                        question == null -> null
                        !online -> "查看缓存题目"
                        count == 0 && question.getInt("hint_level") == 0 -> "开始学习"
                        else -> "继续学习"
                    }
                    Hero(count, label) { if (!busy) screen = Screen.Question }
                    Button({ screen = Screen.Quiz }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                        Text("材料测验")
                    }
                    Button({ screen = Screen.Library }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                        Text("私人资料库")
                    }
                    Button({ mapSource = null; screen = Screen.Maps }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("思维导图")
                    }
                    if (english != null) {
                        Button(::openEnglish, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text(if (english.getString("stage") == "menu") "英语训练" else "继续英语训练")
                        }
                    }
                    if (campus != null) {
                        Button(::openMail, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text(when (campus.getString("stage")) {
                            "draft" -> "改期邮件实战"
                            "review" -> "回看改期邮件"
                            else -> "继续改期邮件"
                            })
                        }
                    }
                    Heading("复习安排")
                    if (data.has("memory")) {
                        Button({ screen = Screen.Memory }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("记忆卡 · $ready 张到期 / 共 ${memories.size} 张")
                        }
                    }
                    Panel {
                        Text(if (due.isEmpty()) "固定题 · 暂无到期复习" else "固定题 · 有 ${due.size} 张卡片到期")
                        if (cards.isNotEmpty() && due.isEmpty()) {
                            Text("下次复习  " + stamp.format(Instant.parse(cards.first().getString("due_at"))))
                        }
                        if (due.isNotEmpty() && !reviewing && question == null) {
                            Button({
                                val card = due.first()
                                sync("sessions", JSONObject().put("goal_id", card.getString("goal_id"))
                                    .put("mode", "review").put("card_id", card.getString("card_id")), Screen.Question)
                            }, enabled = enabled) { Text("开始复测") }
                        }
                        TextButton({ screen = Screen.Cards }) { Text("错因卡  ·  ${cards.size} 张") }
                    }
                    if (feedback != null) TextButton({ screen = Screen.Result }) { Text("查看上次反馈") }
                    if (advisor != null && due.isNotEmpty()) {
                        MapEntry(advisor) { if (!busy) screen = Screen.Advisor }
                    }
                }
                Screen.Cards -> {
                    Heading("错因卡")
                    if (cards.isEmpty()) Text("还没有错题。")
                    cards.forEach { card ->
                        val result = card.getJSONObject("feedback")
                        Panel {
                            Text(card.getString("prompt"), fontSize = 20.sp)
                            Text("原答  " + result.getString("submitted_text"))
                            Text(result.getString("explanation"), color = Pine)
                            Text("下次复习  " + stamp.format(Instant.parse(card.getString("due_at"))))
                        }
                    }
                }
                Screen.Result -> if (feedback != null) {
                    Heading(if (feedback.getBoolean("correct")) "回答正确" else "再看一下这道题")
                    Panel {
                        Text("你的选择  " + feedback.getString("submitted_text"))
                        Text(feedback.getString("explanation"), color = Pine)
                        Text(when (feedback.getString("credit")) {
                            "assisted" -> "使用过提示，记为辅助练习"
                            "practice_only" -> "看过解析，本次记为复练"
                            else -> "独立作答"
                        }, color = Muted)
                        feedback.textOrNull("due_at")?.let { Text("下次复习  " + stamp.format(Instant.parse(it))) }
                    }
                    if (!feedback.getBoolean("correct")) TextButton({ screen = Screen.Cards }) { Text("查看错因卡") }
                    Action(if (question == null) "完成练习" else "下一题") {
                        screen = if (question == null) Screen.Home else Screen.Question
                    }
                }
                Screen.Question -> if (question != null) {
                    var selected by remember { mutableStateOf<String?>(null) }
                    fun command() = JSONObject().put("attempt_token", question.getString("attempt_token"))
                        .put("expected_version", question.getInt("version"))
                    Text(if (reviewing) "到期复测" else "今日练习    ${count + 1} / 2", color = Pine)
                    Panel {
                        Text(question.getString("prompt"), fontSize = 23.sp, lineHeight = 32.sp)
                        question.getJSONArray("options").rows().forEach { option ->
                            val id = option.getString("id")
                            Surface(onClick = { selected = id }, enabled = enabled, shape = Round,
                                modifier = Modifier.fillMaxWidth(), color = if (id == selected) Pine else Mist) {
                                Text(option.getString("text"), Modifier.padding(16.dp),
                                    color = if (id == selected) Color.White else Ink, fontSize = 18.sp)
                            }
                        }
                    }
                    val hints = question.getJSONArray("hints")
                    repeat(hints.length()) { Text(hints.getString(it), color = Pine) }
                    if (hints.length() < 2) TextButton({
                        sync("sessions/${question.getString("session_id")}/hints", command())
                    }, enabled = enabled) { Text(if (hints.length() == 0) "给我一点提示" else "再给一条提示") }
                    Button({ sync("attempts", command().put("option_id", selected), Screen.Result) },
                        enabled = enabled && selected != null, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text("提交答案")
                    }
                }
            }
        }
    }
}
