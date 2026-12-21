package cn.mastery.study

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
fun OnlineApp(store: StudyStore, demo: () -> Unit) {
    var account by remember { mutableStateOf(store.account()) }
    val trialPort = if (BuildConfig.APPLICATION_ID.endsWith(".studio")) 8016 else if (BuildConfig.APPLICATION_ID.endsWith(".week") || BuildConfig.APPLICATION_ID.endsWith(".rehearsal")) 8014 else 8000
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
    var register by remember { mutableStateOf(false) }
    Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.height(44.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(34.dp).background(Ink,CircleShape),contentAlignment=Alignment.Center) {
                Text("知",color=Leaf,fontWeight=FontWeight.Bold,fontSize=20.sp)
            }
            Text("学有所成",fontWeight=FontWeight.Bold,fontSize=20.sp)
        }
        Row(Modifier.fillMaxWidth().background(Stone,CircleShape).padding(4.dp)){
            for(tab in listOf(false,true)) {
                val active=tab==register
                Surface({register=tab;message=""},enabled=!busy,shape=CircleShape,
                    modifier=Modifier.weight(1f).height(44.dp),color=if(active) Ink else Stone){
                    Box(contentAlignment=Alignment.Center){
                        Text(if(tab)"注册" else "登录",color=if(active) Color.White else Muted,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(1.dp))
        AuthField("用户名",if(register)"设置用户名" else "输入用户名",name,!busy){name=it}
        AuthField("密码",if(register)"设置密码（至少 8 位）" else "输入密码",password,!busy,true){password=it}
        if(register && BuildConfig.CLOUD_HOST.isNotEmpty()) AuthField("注册邀请码","输入邀请码",invite,!busy){invite=it}
        if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.error)
        Button({enter(register)},enabled=!busy,shape=Tile,modifier=Modifier.fillMaxWidth().height(52.dp)){
            Text(if(busy)"请稍候…" else if(register)"注册" else "登录",fontWeight=FontWeight.Bold,fontSize=16.sp)
        }
        if (BuildConfig.DEBUG) {
            Text("开发服务器  $host", color = Muted)
            TextButton({ changeHost(if (host.startsWith("127.")) "10.0.2.2:8000" else "127.0.0.1:8000") },
                enabled = !busy) { Text(if (host.startsWith("127.")) "切换至标准模拟器地址" else "切换至 USB 转发地址") }
            TextButton(demo, enabled = !busy) { Text("本地演示") }
        }
    }
}

internal enum class Screen { Goals, Profile, Course, Words, Chat, Plan, Home, Question, Result, Cards, Advisor, English, Campus, Memory, Library, Quiz, Maps, Week }

@Composable
private fun Dashboard(store: StudyStore, user: Account, logout: (Boolean) -> Unit) {
    var data by remember { mutableStateOf(JSONObject()) }
    var mapSource by remember { mutableStateOf<JSONObject?>(null) }
    var screen by remember { mutableStateOf(Screen.Goals) }
    var profileParent by remember { mutableStateOf(Screen.Goals) }
    var selectedGoal by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var toolParent by remember { mutableStateOf(Screen.Course) }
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
                online = e.status == 503 || e.status == 422
                notice = if(e.status==409 && path=="courses/turns") "进度或资料版本已变化，请重新同步并检查所选资料。" else if (e.status==503) "AI 暂时无法完成这轮对话，进度已保留，请重试。" else if (e.status==422) "请检查输入或刷新后重试。" else if (e.status in 400..499) "进度已变化，请刷新后继续。" else "服务暂不可用，当前只读。"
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
            if (!online || screen in listOf(Screen.Home, Screen.Goals, Screen.Course, Screen.Words)) sync()
        }
    }
    val englishId = data.optJSONObject("session")?.optString("goal_id").orEmpty()
    val isEnglish = selectedGoal == englishId
    val courses = data.optJSONArray("courses")?.rows().orEmpty()
    val course = courses.find { it.optString("id")==selectedGoal }
    val canChat = data.has("courses")
    val deck=data.optJSONObject("word_decks")?.optJSONObject(selectedGoal)
    fun up() {
        screen = when(screen) {
            Screen.Profile -> profileParent
            Screen.Course, Screen.Goals -> Screen.Goals
            Screen.Chat, Screen.Plan -> if (course==null && !isEnglish) Screen.Goals else Screen.Course
            Screen.Home -> Screen.Course
            Screen.Question, Screen.Result, Screen.Cards, Screen.Advisor, Screen.Campus, Screen.Week, Screen.English -> Screen.Home
            else -> toolParent
        }
    }
    fun tool(next:Screen) {
        if (busy) return
        toolParent=screen
        mapSource=null
        screen=next
    }
    BackHandler(screen != Screen.Goals) { if (!busy) up() }
    val drafts=remember(selectedGoal){mutableStateMapOf<String,String>()}
    var chosen by remember(selectedGoal) { mutableStateOf<List<JSONObject>?>(null) }
    val selected=chosen ?: course?.optJSONArray("sources")?.rows().orEmpty()
    fun turn(action:String,value:String,index:Int) {
        val body=JSONObject().put("id",selectedGoal).put("action",action)
            .put("version",course?.optInt("version")?:0).put("value",value).put("index",index)
        if(action in listOf("start","plan","answer","ask")) body.put("sources",org.json.JSONArray(selected.map {
            JSONObject().put("id",it.getString("id")).put("version",it.getInt("version"))
        }))
        if(action=="draft") toolParent=Screen.Chat
        sync("courses/turns",body,if(action=="draft") Screen.Library else Screen.Chat)
    }
    val question = data.optJSONObject("question")
    val feedback = data.optJSONObject("feedback")
    val cards = data.optJSONArray("mistakes")?.rows().orEmpty()
    val due = data.optJSONArray("due")?.rows().orEmpty()
    val reviewing = data.optBoolean("reviewing")
    val enabled = online && !busy
    val count = if (reviewing || question == null) 2 else if (question.getString("item_version_id") == "q1-v1") 0 else 1
    val englishVersion = if (screen == Screen.English) data.optJSONObject("english")?.optInt("version") else null
    val campus = data.optJSONObject("campus")
    val allCards = data.optJSONArray("memory")?.rows().orEmpty()
    val memories = allCards.filter { it.textOrNull("goal_id")==selectedGoal || (isEnglish && it.textOrNull("goal_id")==null) }
    val ready = memories.count { it.getBoolean("due") }
    val mailVersion = if (screen == Screen.Campus) campus?.optInt("version") else null
    var mailText by remember(user.id, campus?.optString("stage"), campus?.optJSONArray("editions")?.length()) {
        mutableStateOf<String?>(null)
    }
    fun openMail() { if (!busy) screen = Screen.Campus }
    if (screen == Screen.Chat || screen == Screen.Plan) {
        GoalChat(user,selectedGoal,selected,{chosen=it},drafts,course,isEnglish,screen==Screen.Plan,busy,enabled,notice,{ sync() },{ up() },::turn,::tool)
        return
    }
    if(screen==Screen.Profile) {
        ProfilePage(user,data,enabled,busy,notice,::up,{sync()}, { profile ->
            data=JSONObject(data.toString()).put("profile",profile)
            sync()
        },logout)
        return
    }
    val avatar=data.optJSONObject("profile")?.textOrNull("avatar")
    fun profile() {
        profileParent=screen
        screen=Screen.Profile
    }
    val tabbed=screen in listOf(Screen.Goals,Screen.Course)
    Column(Modifier.safeDrawingPadding().fillMaxSize()){
    key(screen, question?.optString("attempt_token"), englishVersion, mailVersion) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if(screen==Screen.Goals) {
                    Column(Modifier.weight(1f)){
                        val date=java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("M 月 d 日 · E", java.util.Locale.CHINA))
                        Text(date,color=Muted,fontSize=13.sp)
                        Text("学有所成",fontSize=28.sp,fontWeight=FontWeight.Bold)
                    }
                    Badge("连续 ${data.optInt("streak")} 天",icon=R.drawable.ui_flame)
                    ProfileButton(avatar,!busy,::profile)
                } else if(screen==Screen.Course){
                    TextButton({up()},enabled=!busy){Glyph(R.drawable.ui_arrow_left);Text(" 首页",color=Ink)}
                    Spacer(Modifier.weight(1f))
                    Badge("●  "+(course?.phase() ?: "待规划"))
                } else {
                    TextButton({ up() }, enabled = !busy) {
                        val interviewing = screen == Screen.Advisor && data.optJSONObject("advisor")?.isNull("field") == false
                        Text(when {
                            screen==Screen.Course -> "‹  全部目标"
                            screen == Screen.Question || interviewing -> "暂停学习"
                            screen==Screen.Home -> "‹  英语学习"
                            screen==Screen.Words -> "‹  返回任务"
                            screen in listOf(Screen.Maps,Screen.Quiz,Screen.Memory,Screen.Library) -> when(toolParent){Screen.Chat,Screen.Plan->"‹  返回对话";Screen.Home->"返回今日";else->"‹  返回"}
                            else -> "返回今日"
                        })
                    }
                    if(screen==Screen.Home) {
                        Spacer(Modifier.weight(1f))
                        ProfileButton(avatar,!busy,::profile)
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
                Screen.Chat, Screen.Plan, Screen.Profile -> Unit
                Screen.Goals -> GoalList(query,{ query=it },courses,englishId,allCards,canChat,enabled) { id ->
                    if(!busy) {
                        selectedGoal=id ?: java.util.UUID.randomUUID().toString()
                        screen=if(id==null) Screen.Chat else Screen.Course
                    }
                }
                Screen.Course -> GoalOverview(user.id,course,isEnglish,ready,memories.size,canChat,enabled,
                    { screen=Screen.Chat }, { screen=Screen.Plan }, deck,::tool)
                Screen.Words -> WordPage(deck,isEnglish,enabled,{screen=Screen.Home}) { card, rating ->
                    sync("word-reviews",JSONObject().put("goal_id",selectedGoal)
                        .put("word",card.getString("word")).put("version",card.getInt("version")).put("rating",rating))
                }
                Screen.Week -> data.optJSONObject("week")?.let { WeekPage(it, enabled) { body -> sync("followup",body) } }
                Screen.Quiz -> QuizPage(user, selectedGoal, enabled, data) { answer -> sync("quiz-attempts", answer) }
                Screen.Library -> LibraryPage(user, selectedGoal) {
                    mapSource = it
                    screen = Screen.Maps
                }
                Screen.Maps -> MapsPage(user,selectedGoal,isEnglish, mapSource) { screen=Screen.Library }
                Screen.Memory -> {
                    memories.filter { it.optString("phase")=="learn" && !it.isNull("module") }.distinctBy { it.optInt("module") }.forEach {
                        val i=it.getInt("module")
                        OutlinedButton({ turn("revisit","",i) },enabled=enabled){ Text("回到模块 ${i+1} 补学") }
                    }
                    MemoryPage(memories, enabled, { store.exportCards(user,selectedGoal,isEnglish) }) { sync("reviews", it) }
                }
                Screen.Campus -> if (campus != null) {
                    CampusMail(campus, enabled, mailText, { mailText = it }) { action, text, dimension, edition ->
                        sync("cases/campus/submissions", JSONObject().put("version", campus.getInt("version"))
                            .put("action", action).put("text", text).put("dimension", dimension).put("edition", edition))
                    }
                }
                Screen.English -> if (english != null) {
                    if (english.getString("stage") == "menu") {
                        TextButton({ tool(Screen.Quiz) }, enabled = enabled) { Text("练习已审核的材料题") }
                    }
                    EnglishPractice(english, enabled) { action, value ->
                        sync("english/turns", JSONObject().put("version", english.getInt("version"))
                            .put("action", action).put("value", value))
                    }
                }
                Screen.Advisor -> if (advisor != null) {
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
                    if (advisor != null && (!canChat || BuildConfig.DEBUG || advisor.optInt("version")>0) && due.isEmpty()) {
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
                    Button({ tool(Screen.Quiz) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                        Text("材料测验")
                    }
                    Button({ tool(Screen.Library) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                        Text("私人资料库")
                    }
                    Button({ mapSource = null; tool(Screen.Maps) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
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
                        Button({ tool(Screen.Memory) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("记忆卡 · $ready 张到期 / 共 ${memories.size} 张")
                        }
                    }
                    Panel {
                        Text(if (due.isEmpty()) "固定题 · 暂无到期复习" else "固定题 · 有 ${due.size} 张卡片到期")
                        if (cards.isNotEmpty() && due.isEmpty()) {
                            stamp.reviewTime(cards.first().textOrNull("due_at"))?.let { Text("下次复习  $it") }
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
                    if (advisor != null && (!canChat || BuildConfig.DEBUG || advisor.optInt("version")>0) && due.isNotEmpty()) {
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
                            stamp.reviewTime(card.textOrNull("due_at"))?.let { Text("下次复习  $it") }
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
                        stamp.reviewTime(feedback.textOrNull("due_at"))?.let { Text("下次复习  $it") }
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
    if(tabbed && data.has("session")) Tabs(screen,!busy){ target ->
        if (selectedGoal.isEmpty() || (course==null && !isEnglish)) selectedGoal=englishId
        screen=target
    }
    }
}
