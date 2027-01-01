package cn.mastery.study

import androidx.compose.runtime.saveable.rememberSaveable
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
    var register by remember { mutableStateOf(false) }
    var name by remember(register) { mutableStateOf("") }
    var invite by remember(register) { mutableStateOf("") }
    var password by remember(register) { mutableStateOf("") }
    var confirmation by remember(register) { mutableStateOf("") }
    var submitted by remember(register) { mutableStateOf(false) }
    var tooLong by remember(register) { mutableStateOf(emptySet<String>()) }
    fun limit(field:String): (Boolean)->Unit = { tooLong=if(it) tooLong+field else tooLong-field }
    val needsInvite = register && BuildConfig.CLOUD_HOST.isNotEmpty()
    val invalidPassword = if(register) passwordError(password) else if(password.characters()<8) "请输入至少 8 位密码" else ""
    val mismatch = register && confirmation!=password
    var busy by remember { mutableStateOf(false) }
    var wait by remember { mutableIntStateOf(0) }
    LaunchedEffect(wait) { if(wait>0){delay(1000);wait--} }
    var message by remember { mutableStateOf(if (expired) "登录已过期，请重新登录以继续同步。" else "") }
    val scope = rememberCoroutineScope()
    fun enter(register: Boolean) {
        submitted=true
        if (busy || name.isBlank() || invalidPassword.isNotEmpty() || mismatch || (needsInvite && invite.isBlank()) || tooLong.isNotEmpty()) return
        busy = true
        scope.launch {
            try {
                authenticated(withContext(Dispatchers.IO) { store.login(host, name.trim(), password, register, invite.trim()) })
            } catch (e: ApiError) {
                message = when (e.status) {
                    403 -> "请核对注册邀请码。"
                    409 -> "该用户名已注册，请直接登录。"
                    401 -> "用户名或密码有误。"
                    429 -> { wait=e.retryAfter.takeIf{it>0} ?: 60; "操作过于频繁，请稍后重试。" }
                    422 -> if(e.code=="PASSWORD_POLICY") PASSWORD_RULE else "请检查用户名、密码和邀请码。"
                    else -> "登录失败，请检查服务和输入。"
                }
            } catch (e: java.io.IOException) {
                message = if (BuildConfig.CLOUD_HOST.isNotEmpty()) "连接失败，请检查网络、系统时间及服务状态。" else "连接失败，请检查电脑后端和端口转发。"
            } finally {
                busy = false
            }
        }
    }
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
        key(register) {
            AuthField("用户名",if(register)"设置用户名" else "输入用户名",name,!busy,limit=NAME_LIMIT,overflow=limit("name")){name=it;message=""}
            if(submitted && name.isBlank()) Text("请输入用户名",color=MaterialTheme.colorScheme.error)
            AuthField("密码",if(register)"设置密码" else "输入密码",password,!busy,true,overflow=limit("password")){password=it;message=""}
            if(register) Text(PASSWORD_RULE,color=Muted,fontSize=13.sp)
            if(submitted && invalidPassword.isNotBlank())
                Text(if(register)"密码不符合长度或空白字符要求" else invalidPassword,color=MaterialTheme.colorScheme.error)
            if(register) {
                AuthField("确认密码","再次输入密码",confirmation,!busy,true,overflow=limit("confirm")){confirmation=it;message=""}
                if(submitted && mismatch) Text("两次输入的密码不一致",color=MaterialTheme.colorScheme.error)
            }
            if(needsInvite) {
                AuthField("注册邀请码（必填）","输入邀请码",invite,!busy,limit=INVITE_LIMIT,overflow=limit("invite")){invite=it;message=""}
                if(submitted && invite.isBlank()) Text("请输入注册邀请码",color=MaterialTheme.colorScheme.error)
            }
        }
        if(wait>0) Text("请在 $wait 秒后重试",color=Muted)
        if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.error)
        Button({enter(register)},enabled=!busy && wait==0 && tooLong.isEmpty(),shape=Tile,modifier=Modifier.fillMaxWidth().height(52.dp)){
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

@Composable
private fun Dashboard(store: StudyStore, user: Account, logout: (Boolean) -> Unit) {
    var data by remember { mutableStateOf(JSONObject()) }
    var mapSource by remember { mutableStateOf<JSONObject?>(null) }
    var taskTab by rememberSaveable { mutableIntStateOf(0) }
    var rootQuery by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var online by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var streaming by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var backgroundSync by remember { mutableStateOf<Job?>(null) }
    fun refresh(path: String? = null, body: JSONObject? = null, automatic: Boolean = false,
                after: (JSONObject) -> Unit = {}) {
        val previous = backgroundSync
        val silent = automatic && data.has("session")
        if (busy || (silent && previous?.isActive == true)) return
        if (!silent) busy = true
        val job = scope.launch {
            try {
                // A tap during a poll must still reach the server, in order.
                previous?.join()
                val displayed = data
                val updated = withContext(Dispatchers.IO) {
                    val result = store.sync(user, path, body) { text ->
                        if (!silent) scope.launch { streaming = text }
                    }
                    if (silent && result.toString() == displayed.toString()) displayed else result
                }
                if (silent && busy) return@launch
                data = updated
                online = true
                notice = ""
                after(updated)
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
                if (!silent) {
                    streaming = ""
                    busy = false
                }
            }
        }
        if (silent) backgroundSync = job
    }
    LaunchedEffect(user) {
        data = JSONObject(withContext(Dispatchers.IO) { store.cached(user).snapshot })
        refresh(automatic = true)
    }
    if (!data.has("session")) {
        Column(Modifier.safeDrawingPadding().fillMaxSize().padding(Gutter), verticalArrangement = Arrangement.spacedBy(Gap)) {
            Heading("今日")
            StudyNotice(notice, busy) { refresh() }
            if (notice.isEmpty()) repeat(3) {
                Spacer(Modifier.fillMaxWidth().height(if (it == 0) 162.dp else 84.dp).background(Stone, Tile))
            }
        }
        return
    }
    StudyNavigation { nav, entry, screen, selectedGoal ->
        fun go(next: Screen, id: String = selectedGoal) {
            if (nav.currentBackStackEntry == entry) nav.open(next, id)
        }
        fun up() { if (nav.currentBackStackEntry == entry) nav.popBackStack() }
        fun sync(path: String? = null, body: JSONObject? = null, target: Screen = screen) {
            refresh(path, body) { result ->
                if (nav.currentBackStackEntry == entry && target != screen) {
                    val next = if (target == Screen.Question && !result.has("question")) Screen.Home else target
                    nav.open(next, selectedGoal, replace = screen == Screen.Question)
                }
            }
        }
        LaunchedEffect(online, screen) {
            while (true) {
                delay(if (online) 30000 else 8000)
                if (nav.currentBackStackEntry == entry &&
                    (!online || screen in roots || screen in listOf(Screen.Home, Screen.Course, Screen.Words))) {
                    refresh(automatic = true)
                }
            }
        }
        var managing by remember { mutableStateOf<JSONObject?>(null) }
        var chooser by remember { mutableStateOf<Screen?>(null) }
    val englishId = data.optJSONObject("session")?.optString("goal_id").orEmpty()
    val isEnglish = selectedGoal == englishId
    val courses = data.optJSONArray("courses")?.rows().orEmpty().filter {
        it.optString("id")!=englishId && it.optBoolean("confirmed",it.optString("stage") in
            listOf("coach","retell","exam","case","defend","final","repair","done"))
    }
    val plans=data.optJSONArray("drafts")?.rows().orEmpty()
    val hidden=data.optJSONArray("shelved")?.rows().orEmpty()
    val course = (courses+plans).find { it.optString("id")==selectedGoal }
    if (screen !in roots && course == null && !isEnglish && screen != Screen.Chat) {
        LaunchedEffect(Unit) {
            if (nav.currentBackStackEntry == entry) {
                notice = "课程已移出列表，可在学习页查看归档和回收站。"
                nav.open(Screen.Tasks)
            }
        }
        return@StudyNavigation
    }
    val canChat = data.has("drafts")
    val deck=data.optJSONObject("word_decks")?.optJSONObject(selectedGoal)
    fun openGoal(id: String?) {
        val next = if (id == null || plans.any { it.optString("id") == id }) Screen.Chat else Screen.Course
        go(next, id ?: java.util.UUID.randomUUID().toString())
    }
    fun tool(next: Screen) {
        if (next == Screen.Maps) mapSource = null
        go(next)
    }
    fun choose(next: Screen) {
        val targets = if (next == Screen.Upload) courses + plans else courses
        if (targets.isEmpty() && next == Screen.Ask) openGoal(null)
        else if (targets.size == 1 && next == Screen.Ask) go(next, targets.first().getString("id"))
        else chooser = next
    }
    chooser?.let { action ->
        CoursePicker(if (action == Screen.Upload) courses + plans else courses, englishId, action, { chooser = null }) { id ->
            chooser = null
            if (id == null) openGoal(null) else go(action, id)
        }
    }
    val drafts = rememberSaveable(saver = draftSaver) { mutableStateMapOf<String, String>() }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val selected=chosen?.let { org.json.JSONArray(it).rows() } ?: course?.optJSONArray("sources")?.rows().orEmpty()
    var duplicate by remember(selectedGoal) { mutableStateOf<Pair<JSONObject,JSONObject>?>(null) }
    fun sendTurn(body:JSONObject) {
        val action=body.getString("action")
        val next = when {
            action == "draft" -> Screen.Library
            action == "revisit" -> Screen.Chat
            else -> screen
        }
        sync("courses/turns", body, next)
    }
    fun organize(row:JSONObject,action:String,target:String) {
        sync("courses/organize",JSONObject().put("id",row.getString("id")).put("version",row.getInt("version"))
            .put("action",action).put("target",target),Screen.Tasks)
    }
    managing?.let { row ->
        ManageTask(row,courses,hidden.any{it.optString("merged_into")==row.optString("id")},{managing=null}) { action,target ->
            managing=null
            organize(row,action,target)
        }
    }
    duplicate?.let { (existing,body) ->
        AlertDialog(onDismissRequest={duplicate=null},title={Text("已有相似任务")},text={
            Column {
                Text(existing.title())
                TextButton({duplicate=null;openGoal(existing.getString("id"))}){Text("继续已有任务")}
                if(course!=null) TextButton({duplicate=null;managing=course}){Text("合并任务")}
                else if(existing.optBoolean("confirmed")) {
                    Text("合并会把本次规划作为可恢复的草稿，保留在已有任务下。",color=Muted)
                    TextButton({
                        duplicate=null
                        sync("courses/turns",body.put("merge_into",existing.getString("id")),Screen.Tasks)
                    },enabled=online && !busy){Text("合并任务")}
                }
            }
        },confirmButton={TextButton({duplicate=null;sendTurn(body)},enabled=online && !busy){Text("仍要新建")}},
            dismissButton={TextButton({duplicate=null}){Text("取消")}})
    }
    fun turn(action:String,value:String,index:Int) {
        val body=JSONObject().put("id",selectedGoal).put("action",action)
            .put("version",course?.optInt("version")?:0).put("value",value).put("index",index)
        if(action in listOf("start","plan","answer","ask")) body.put("sources",org.json.JSONArray(selected.map {
            JSONObject().put("id",it.getString("id")).put("version",it.getInt("version"))
        }))
        val match=when(action){
            "start" -> similarCourse(value,null,courses+plans)
            "confirm","plan" -> similarCourse("",course,courses)
            else -> null
        }
        if(match!=null) duplicate=match to body else sendTurn(body)
    }
    val question = data.optJSONObject("question")
    val feedback = data.optJSONObject("feedback")
    val cards = data.optJSONArray("mistakes")?.rows().orEmpty()
    val due = data.optJSONArray("due")?.rows().orEmpty()
    val reviewing = data.optBoolean("reviewing")
    val enabled = online && !busy
    val count = if (reviewing || question == null) 2 else if (question.getString("item_version_id") == "q1-v1") 0 else 1
    val campus = data.optJSONObject("campus")
    val allCards = data.optJSONArray("memory")?.rows().orEmpty()
    val memories = allCards.filter { it.textOrNull("goal_id")==selectedGoal || (isEnglish && it.textOrNull("goal_id")==null) }
    val ready = memories.count { it.getBoolean("due") }
    val mailVersion = if (screen == Screen.Campus) campus?.optInt("version") else null
    var mailText by rememberSaveable(user.id, campus?.optString("stage"), campus?.optJSONArray("editions")?.length()) {
        mutableStateOf<String?>(null)
    }
    fun openMail() { if (!busy) go(Screen.Campus) }
    val notes = data.optJSONArray("notes")?.rows().orEmpty()
    val avatar = data.optJSONObject("profile")?.textOrNull("avatar")
    val canEdit = enabled && canChat
    if (screen == Screen.Chat || screen == Screen.Ask) {
        GoalChat(user,selectedGoal,selected,{ chosen = org.json.JSONArray(it).toString() },drafts,course,isEnglish,
            screen == Screen.Ask,busy,enabled,notice,{ sync() },::up,::turn,::tool)
        return@StudyNavigation
    }
    if (screen == Screen.Practice && course != null) {
        PracticePage(user, course, enabled, busy, notice, ::turn, { sync() }, ::up)
        return@StudyNavigation
    }
    Box(Modifier.fillMaxSize().imePadding()) {
        when {
            screen == Screen.Profile -> ProfilePage(user,data,enabled,busy,notice,::up,{sync()}, { profile ->
                data=JSONObject(data.toString()).put("profile",profile)
                sync()
            },logout)
            screen == Screen.Course -> CourseWorkspace(user,selectedGoal,course,isEnglish,ready,memories.size,canChat,
                enabled,busy,notice,deck,notes.filter { it.optString("goal_id") == selectedGoal }, ::up,
                { sync() }, { managing=course }, { if(isEnglish) openGoal(null) else go(Screen.Chat) },
                ::turn, ::tool) { mapSource=it;go(Screen.Maps) }
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=Gutter,vertical=12.dp),
                verticalArrangement = Arrangement.spacedBy(Gap)) {
            when (screen) {
                Screen.Goals -> Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        val date=java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("M 月 d 日 · E", java.util.Locale.CHINA))
                        Text(date, color=Muted, style=MaterialTheme.typography.bodyMedium)
                        Text("今日", style=MaterialTheme.typography.headlineMedium)
                    }
                    Badge("连续 " + data.optInt("streak") + " 天",false,R.drawable.ui_flame)
                    Spacer(Modifier.width(8.dp))
                    ProfileButton(avatar,!busy) { go(Screen.Profile) }
                }
                Screen.Tasks -> Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("学习", Modifier.weight(1f), style=MaterialTheme.typography.headlineMedium)
                    TextButton({choose(Screen.Upload)},enabled=enabled) { Text("上传资料") }
                    Button({openGoal(null)},enabled=canEdit,shape=Control) { Text("新建课程") }
                }
                Screen.Review -> Text("复习",style=MaterialTheme.typography.headlineMedium)
                else -> TextButton(::up) { Glyph(R.drawable.ui_arrow_left); Text(" 返回") }
            }
            StudyNotice(notice,busy) { sync() }
            if (busy && streaming.isNotBlank()) Text(streaming, color = Pine)
            if(!canChat) Text("请更新服务以使用课程规划。", color=Muted)
            val advisor = data.optJSONObject("advisor")
            val english = data.optJSONObject("english")
            fun openEnglish() {
                if (!busy) go(Screen.English)
            }
            when (screen) {
                Screen.Ask, Screen.Chat, Screen.Practice, Screen.Profile, Screen.Course -> Unit
                Screen.Tasks -> {
                    GoalSearch(rootQuery, {rootQuery=it}, courses+plans, englishId, allCards,
                        data.optJSONObject("word_decks"),notes,::openGoal)
                    if (rootQuery.isBlank()) TaskList(courses,plans,hidden,englishId,canEdit,taskTab,{ taskTab = it },::openGoal,{managing=it})
                }
                Screen.Goals -> {
                    TodayHub(data,courses,englishId,enabled,::go,{openGoal(null)},{choose(Screen.Upload)},{choose(Screen.Ask)})
                    if(plans.isNotEmpty()) StudyRow("继续规划",plans.size.toString()+" 份课程草稿",R.drawable.ui_note) {
                        rootQuery = ""
                        taskTab = 1
                        go(Screen.Tasks)
                    }
                }
                Screen.Review -> ReviewHub(data,courses,englishId,enabled,::go)
                Screen.Words -> WordPage(deck,isEnglish,enabled,{go(Screen.Home)}) { card, rating ->
                    sync("word-reviews",JSONObject().put("goal_id",selectedGoal)
                        .put("word",card.getString("word")).put("version",card.getInt("version")).put("rating",rating))
                }
                Screen.Week -> data.optJSONObject("week")?.let { WeekPage(it, enabled) { body -> sync("followup",body) } }
                Screen.Quiz -> QuizPage(user, selectedGoal, enabled, data,{go(Screen.Library)}) { answer -> sync("quiz-attempts", answer) }
                Screen.Library, Screen.Upload -> LibraryPage(user, selectedGoal, screen == Screen.Upload) {
                    mapSource = it
                    go(Screen.Maps)
                }
                Screen.Maps -> MapsPage(user,selectedGoal,isEnglish, mapSource) { go(Screen.Library) }
                Screen.Memory, Screen.Due -> {
                    memories.filter { it.optString("phase")=="learn" && !it.isNull("module") }.distinctBy { it.optInt("module") }.forEach {
                        val i=it.getInt("module")
                        OutlinedButton({ turn("revisit","",i) },enabled=enabled){ Text("回到模块 ${i+1} 补学") }
                    }
                    MemoryPage(memories, enabled, screen == Screen.Due, { store.exportCards(user,selectedGoal,isEnglish) }) { sync("reviews", it) }
                }
                Screen.Campus -> if (campus != null) key(mailVersion) {
                    CampusMail(campus, enabled, mailText, { mailText = it }) { action, text, dimension, edition ->
                        sync("cases/campus/submissions", JSONObject().put("version", campus.getInt("version"))
                            .put("action", action).put("text", text).put("dimension", dimension).put("edition", edition))
                    }
                }
                Screen.English -> if (english != null) key(english.optInt("version")) {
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
                        Button({ go(Screen.Week) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                            Text(if(week.optJSONObject("next") != null) "七日复测 · 有待答任务" else "七日复测")
                        }
                    }
                    if (advisor != null && (!canChat || BuildConfig.DEBUG || advisor.optInt("version")>0) && due.isEmpty()) {
                        MapEntry(advisor) { if (!busy) go(Screen.Advisor) }
                    }
                    val label = when {
                        reviewing -> "继续复测"
                        question == null -> null
                        !online -> "查看缓存题目"
                        count == 0 && question.getInt("hint_level") == 0 -> "开始学习"
                        else -> "继续学习"
                    }
                    Hero(count, label) { if (!busy) go(Screen.Question) }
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
                        TextButton({ go(Screen.Cards) }) { Text("错因卡  ·  ${cards.size} 张") }
                    }
                    if (feedback != null) TextButton({ go(Screen.Result) }) { Text("查看上次反馈") }
                    if (advisor != null && (!canChat || BuildConfig.DEBUG || advisor.optInt("version")>0) && due.isNotEmpty()) {
                        MapEntry(advisor) { if (!busy) go(Screen.Advisor) }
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
                    if (!feedback.getBoolean("correct")) TextButton({ go(Screen.Cards) }) { Text("查看错因卡") }
                    Action(if (question == null) "完成练习" else "下一题") {
                        if (question == null) up() else nav.open(Screen.Question, selectedGoal, replace=true)
                    }
                }
                Screen.Question -> if (question != null) {
                    var selected by rememberSaveable(question.optString("attempt_token")) { mutableStateOf<String?>(null) }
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
    }
}
