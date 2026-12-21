package cn.mastery.study

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val Pine = Color(0xFFC2410C)
internal val Leaf = Color(0xFFFDBA74)
internal val Ink = Color(0xFF111317)
internal val Muted = Color(0xFF5B6170)
internal val Mist = Color(0xFFFFFFFF)
internal val Round = RoundedCornerShape(22.dp)
internal val stamp = DateTimeFormatter.ofPattern("M 月 d 日  HH:mm").withZone(ZoneId.systemDefault())

private fun Lesson.encode(): String {
    val rows = JSONArray()
    results.forEach {
        rows.put(JSONObject().put("id", it.attemptId).put("item", it.itemVersionId)
            .put("text", it.submittedText).put("key", it.correctOptionId).put("ok", it.correct)
            .put("reason", it.explanation).put("credit", it.credit).put("level", it.hintLevel)
            .put("due", it.dueAt))
    }
    return JSONObject().put("index", index).put("version", version).put("token", token)
        .put("hints", hints).put("selected", selected).put("results", rows).put("feedback", feedback)
        .put("review", reviewing).put("offset", offset).toString()
}

private fun decode(raw: String): Lesson = with(JSONObject(raw)) {
    val rows = getJSONArray("results")
    val results = List(rows.length()) { i ->
        with(rows.getJSONObject(i)) {
            Feedback(getString("id"), getString("item"), getString("text"), getString("key"),
                getBoolean("ok"), getString("reason"), getString("credit"), getInt("level"),
                if (has("due")) getLong("due") else null)
        }
    }
    Lesson(getInt("index"), getInt("version"), getString("token"), getInt("hints"),
        optString("selected").ifEmpty { null }, results, getBoolean("feedback"),
        optString("review").ifEmpty { null }, getLong("offset"))
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = getSharedPreferences("prototype", MODE_PRIVATE)
        val saved = prefs.getString("lesson", null)?.let(::decode) ?: Lesson()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Pine, background = Mist, surface = Mist, onSurface = Ink, onBackground = Ink)) {
                var demo by remember { mutableStateOf(false) }
                if (BuildConfig.DEBUG && demo) {
                    BackHandler { demo = false }
                    StudyApp(remember { SampleRepository() }, saved) {
                        prefs.edit().putString("lesson", it.encode()).apply()
                    }
                } else {
                    OnlineApp(StudyStore.shared(this)) { demo = true }
                }
            }
        }
    }
}

private enum class Page { Home, Exercise, Cards }

@Composable
private fun StudyApp(repo: LearningRepository, saved: Lesson, persist: (Lesson) -> Unit) {
    var state by remember { mutableStateOf(saved) }
    var page by remember { mutableStateOf(Page.Home) }
    var failNext by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var time by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            time = System.currentTimeMillis()
        }
    }
    val now = time + state.offset
    val due = state.due(now)
    fun save(value: Lesson) {
        state = value
        persist(value)
    }
    fun home() {
        page = Page.Home
        failed = false
    }
    BackHandler(page != Page.Home) { home() }
    Surface(color = Mist, modifier = Modifier.fillMaxSize()) {
        key(page, state.token, state.feedback) {
            Column(Modifier.safeDrawingPadding().widthIn(max = 620.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (page == Page.Home) {
                        Text("学有所成", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Pine)
                    } else {
                        TextButton(onClick = ::home) { Text("‹  返回今日") }
                    }
                    Spacer(Modifier.weight(1f))
                    if (page == Page.Home) {
                        DebugMenu({ save(state.copy(offset = state.offset + 86_400_000)) },
                            { failNext = true }, { save(Lesson()); failNext = false })
                    } else if (page == Page.Exercise && !state.feedback) {
                        TextButton(onClick = ::home) { Text("暂停学习") }
                    }
                }
                when (page) {
                    Page.Home -> {
                        Text(stamp.format(Instant.ofEpochMilli(now)), color = Muted)
                        if (failNext) Text("下一次提交将模拟失败", color = Pine)
                        val label = when {
                            state.completed && (state.reviewing == null || state.feedback) -> null
                            state.results.isEmpty() && state.hints == 0 && state.selected == null -> "开始学习"
                            else -> "继续学习"
                        }
                        Hero(state.initial.size, label) { page = Page.Exercise }
                        Heading("复习安排")
                        Panel {
                            Text(if (due.isEmpty()) "暂无到期复习" else "有 ${due.size} 张卡片到期", fontWeight = FontWeight.Bold)
                            val next = state.mistakes.mapNotNull { original ->
                                state.results.last { it.itemVersionId.removePrefix("new") == original.itemVersionId }.dueAt
                            }.minOrNull()
                            if (next != null && due.isEmpty()) Text("下次复习  " + stamp.format(Instant.ofEpochMilli(next)), color = Muted)
                            if (due.isNotEmpty() && state.completed) {
                                Action("开始复测") {
                                    val first = due.first()
                                    val tomorrow = first.dueAt!! - 600_000 + 86_400_000
                                    val id = if (now >= tomorrow) "new" + first.itemVersionId else first.itemVersionId
                                    save(state.next(id))
                                    page = Page.Exercise
                                }
                            }
                            TextButton(onClick = { page = Page.Cards }) { Text("错因卡  ·  ${state.mistakes.size} 张   →") }
                        }
                        Text(if (state.proven) "已在新题中独立答对" else "新题独立答对记录待积累", color = Muted)
                    }
                    Page.Cards -> {
                        Heading("错因卡")
                        if (state.mistakes.isEmpty()) Text("还没有错题，完成练习后再来看看。")
                        state.mistakes.forEach { result ->
                            val q = repo.question(state.next(result.itemVersionId))
                            Panel {
                                Text(q.prompt, fontSize = 20.sp, lineHeight = 28.sp)
                                Text("首次选择  " + result.submittedText, color = Muted)
                                Text(result.explanation, color = Pine)
                                Text("提示 ${result.hintLevel} 次  ·  " + if (result.itemVersionId == "q1-v1") "词义辨认" else "词性与语境", color = Muted)
                            }
                        }
                        Action("回到今日任务", ::home)
                    }
                    Page.Exercise -> {
                        val question = repo.question(state)
                        if (state.feedback) {
                            val result = state.results.last()
                            Heading(if (result.correct) "回答正确" else "再看一下这道题")
                            Panel {
                                Text(question.prompt, fontSize = 21.sp, lineHeight = 30.sp)
                                Text("你的选择  " + result.submittedText, color = Muted)
                                Text("正确答案  " + question.options.single { it.id == result.correctOptionId }.text,
                                    color = Pine, fontWeight = FontWeight.Bold)
                                Text(result.explanation)
                                Text(when (result.credit) {
                                    "assisted" -> "使用过提示，记为辅助练习"
                                    "practice_only" -> "看过解析，本次记为复练"
                                    else -> "独立作答"
                                }, color = Muted)
                                result.dueAt?.let { Text("下次复习  " + stamp.format(Instant.ofEpochMilli(it)), color = Pine) }
                            }
                            if (!result.correct) TextButton(onClick = { page = Page.Cards }) { Text("查看错因卡") }
                            Action(if (state.completed) "完成练习" else "下一题") {
                                if (state.completed) home() else save(state.next())
                            }
                        } else {
                            Text(if (state.reviewing != null) "到期复测" else "今日练习    ${state.index + 1} / 2", color = Pine)
                            Panel {
                                Text(question.prompt, fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 33.sp)
                                question.options.forEach { option ->
                                    val active = state.selected == option.id
                                    Surface(onClick = { save(state.copy(selected = option.id)); failed = false },
                                        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
                                        color = if (active) Pine else Mist) {
                                        Text(option.text, Modifier.padding(16.dp), color = if (active) Color.White else Ink, fontSize = 18.sp)
                                    }
                                }
                            }
                            question.hints.forEach { Text(it, color = Pine) }
                            if (state.hints < 2) TextButton(onClick = { save(repo.hint(state)) }) {
                                Text(if (state.hints == 0) "给我一点提示" else "再给一条提示")
                            }
                            if (failed) Text("提交失败，已保留本次选择。", color = Color(0xFF98372B))
                            Button(onClick = {
                                if (failNext) {
                                    failNext = false
                                    failed = true
                                } else {
                                    val answer = Submission(question.attemptToken, question.version, state.selected!!)
                                    save(repo.submit(state, answer, now))
                                    failed = false
                                }
                            }, enabled = state.selected != null, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                                Text(if (failed) "重试提交" else "提交答案")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Hero(count: Int, label: String?, start: () -> Unit) {
    Surface(color = Pine, shape = Round, modifier = Modifier.fillMaxWidth()) {
        Box {
            Canvas(Modifier.align(Alignment.TopEnd).size(108.dp)) {
                val w = size.width
                drawCircle(Color(0xFF29766A), w * .52f, Offset(w * .77f, w * .27f))
                val plane = Path().apply {
                    moveTo(.19f*w, .49f*w)
                    lineTo(.82f*w, .18f*w)
                    lineTo(.65f*w, .72f*w)
                    lineTo(.47f*w, .52f*w)
                    close()
                }
                drawPath(plane, Leaf)
                drawLine(Pine, Offset(.47f*w,.52f*w), Offset(.82f*w,.18f*w), 3f)
            }
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("今日任务", color = Leaf)
                Spacer(Modifier.height(12.dp))
                Text("用英语写改期通知", color = Color.White, fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
                Text("词义辨认与语境选择     ${count} / 2", color = Color.White)
                LinearProgressIndicator(progress = { count / 2f }, modifier = Modifier.fillMaxWidth(),
                    color = Leaf, trackColor = Color.White.copy(alpha = .22f))
                if (count == 2) Text("今天的任务做完了", color = Leaf)
                if (label != null) {
                    Button(onClick = start, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Leaf, contentColor = Ink)) {
                        Text(label)
                    }
                }
            }
        }
    }
}

@Composable
internal fun Heading(title: String) {
    Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold)
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = Stone, shape = Round, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun Action(label: String, click: () -> Unit) {
    Button(onClick = click, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(label) }
}
