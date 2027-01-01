package cn.mastery.study

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

private fun JSONObject.points() = optJSONArray("points")?.rows().orEmpty()

private fun JSONObject.nextPoint(): JSONObject? {
    val id = optJSONObject("lesson")?.optString("point") ?: optJSONArray("agenda")?.optString(0)
    return points().firstOrNull { it.optString("id") == id }
}

@Composable
internal fun DailyProgress(course: JSONObject, open: () -> Unit) {
    val points = course.points()
    val mastered = points.count { it.optString("status") == "已掌握" }
    val weak = points.count { it.optString("status") == "需补强" }
    val next = course.nextPoint()
    val log = course.optJSONObject("practice_log")
    Surface(onClick = open, shape = Round, color = Stone) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("知识点专项", fontWeight = FontWeight.Bold)
            Text("掌握 $mastered / ${points.size}   ·   需补强 $weak", color = Pine)
            LinearProgressIndicator(progress = { mastered.toFloat() / points.size.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth(), color = Pine)
            if (log != null && log.optString("day") == course.optString("study_day")) {
                Text("今日通过 ${log.optInt("passed")} / ${log.optInt("attempts")} 次 · 预计用时 ${log.optInt("minutes")} 分钟")
            }
            Text(next?.let { "下一项 · " + it.getString("title") } ?: "今天暂无待练专项")
            if (next != null) Text(if (course.has("lesson")) "继续专项  →" else "开始专项  →", color = Pine, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun KnowledgeList(course: JSONObject, module: Int) {
    val refs = course.optJSONArray("references")?.rows().orEmpty()
    course.points().filter { it.optInt("module") == module }.forEach { point ->
        HorizontalDivider()
        Text(point.getString("id") + "  " + point.getString("title"), fontWeight = FontWeight.Bold)
        Text(point.getString("status") + " · 专项通过 ${point.optInt("passed")} / ${point.optInt("attempts")} 次", color = Pine)
        Text("验收 · " + point.getString("criterion"))
        val ref = refs.firstOrNull { it.optInt("ref") == point.optInt("ref") }
        Text(if (ref == null) "依据 · 课程规划，未关联原文" else
            "资料 #${ref.optInt("ref")} · ${ref.optString("name")} · 第 ${ref.optInt("paragraph")} 段",
            color = Muted, fontSize = 13.sp)
        if (point.has("mistake")) Text("上次错因 · " + point.getString("mistake"))
        if (point.has("due")) Text("复测日期 · " + point.getString("due"), color = Muted)
    }
}

@Composable
internal fun PracticePage(user: Account, course: JSONObject, enabled: Boolean, busy: Boolean,
                          notice: String, turn: (String, String, Int) -> Unit, reload: () -> Unit, close: () -> Unit) {
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("practice", 0)
    val key = user.host + "/" + user.id + "/" + course.getString("id")
    var entered by rememberSaveable { mutableStateOf(false) }
    val pending = course.optJSONObject("lesson")
    val next = course.nextPoint()
    LaunchedEffect(enabled, entered) {
        if (!entered && enabled) {
            entered = true
            if (pending == null && next != null && course.optInt("remaining_minutes") > 0) {
                val mode = prefs.getString("mode/" + key, null) ?: if (next.optInt("attempts") > 0) "review" else "basic"
                turn("lesson", mode, 0)
            }
        }
    }
    key(pending?.optString("question"), pending?.optString("kind"), pending?.optString("day"), pending?.optString("point")) {
        DailyLesson(user, course, enabled, notice, { action, value, index ->
            if (action == "lesson") prefs.edit().putString("mode/" + key, value).apply()
            turn(action, value, index)
        }, close, busy, reload)
    }
}

@Composable
private fun Explanation(title: String, body: String) {
    var show by rememberSaveable { mutableStateOf(false) }
    Surface(shape = Control, color = Stone) {
        Column(Modifier.fillMaxWidth()) {
            TextButton({ show = !show }, modifier = Modifier.fillMaxWidth()) {
                Text(if (show) "收起" + title else "查看" + title, Modifier.weight(1f))
                Glyph(if (show) R.drawable.ui_arrow_up else R.drawable.ui_chevron_down, Pine, 18)
            }
            androidx.compose.animation.AnimatedVisibility(show) {
                ExerciseMath(body, Modifier.padding(14.dp))
            }
        }
    }
}

@Composable
private fun DailyResult(result: JSONObject) {
    val correct = result.optBoolean("correct")
    Surface(shape = Tile, color = if (correct) androidx.compose.ui.graphics.Color(0xFFE6F4F1) else Tint) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (correct) "本次通过" else "还需补强", color = if (correct) Success else Pine,
                style = MaterialTheme.typography.headlineSmall)
            Text(if (correct) "下次复测 · " + result.optString("due") else "已加入错卡 · " + result.optString("mistake"))
        }
    }
    Explanation("原题和作答", result.getString("question") + "\n\n你的答案\n" + result.getString("response"))
    result.optJSONArray("steps")?.rows()?.forEachIndexed { index, step ->
        val ok = step.optBoolean("correct")
        Panel {
            Text("第 " + (index + 1) + " 步  ·  " + if (ok) "正确" else "需要修正", color = if (ok) Success else Pine)
            ExerciseMath(step.getString("comment"))
        }
    }
    SectionTitle("解析")
    ExerciseMath(result.getString("feedback"))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DailyLesson(user: Account, course: JSONObject, enabled: Boolean, notice: String,
                         turn: (String, String, Int) -> Unit, close: () -> Unit,
                         busy: Boolean = false, reload: () -> Unit = {}) {
    val lesson = course.optJSONObject("lesson")
    val next = course.nextPoint()
    val latest = course.optJSONArray("messages")?.rows()?.lastOrNull()
    val result = course.optJSONObject("assessment")
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("practice", 0)
    val accountKey = user.host + "/" + user.id + "/" + course.getString("id")
    val draft = "draft/" + accountKey
    val identity = org.json.JSONArray(listOf(lesson?.optString("point"), lesson?.optString("day"),
        lesson?.optString("question"), lesson?.optString("kind"), lesson?.optJSONArray("options"),
        lesson?.optString("unit"), next?.optInt("attempts"))).toString()
    val cached = remember { if (lesson != null && prefs.getString(draft + "/id", null) == identity)
        prefs.getString(draft, "").orEmpty() else "" }
    var answer by rememberSaveable { mutableStateOf(cached) }
    val kind = lesson?.optString("kind", "text")
    var pending by remember { mutableStateOf(false) }
    // Local reference photos still need the leave warning, but do not block a typed answer.
    val needsRecognition = pending && course.optBoolean("vision_ready")
    var scanned by rememberSaveable { mutableStateOf(cached.isNotBlank() && prefs.getBoolean(draft + "/scan", false)) }
    var uncertain by rememberSaveable { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }
    var skip by remember { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var question by rememberSaveable { mutableStateOf("") }
    fun clear() { prefs.edit().remove(draft).remove(draft + "/id").remove(draft + "/scan").apply() }
    LaunchedEffect(answer, scanned, lesson == null) {
        if (lesson == null || answer.isEmpty()) clear()
        else prefs.edit().putString(draft + "/id", identity).putString(draft, answer)
            .putBoolean(draft + "/scan", scanned).apply()
    }
    fun leave() {
        if (pending || answer.isNotBlank()) exiting = true else close()
    }
    androidx.activity.compose.BackHandler { leave() }
    if (exiting || skip) AlertDialog(onDismissRequest = { exiting = false; skip = false },
        title = { Text(if (skip) "今天跳过这题？" else "离开本次练习？") },
        text = { Text(if (skip) "跳过不计成绩，当前草稿将被移除。" else
            "已输入的文字会在本机保留。未上传的照片不会保存。") },
        confirmButton = { TextButton({
            if (skip) { skip = false; turn("defer", "", 0) } else { exiting = false; close() }
        }) { Text(if (skip) "确认跳过" else "保留并返回") } },
        dismissButton = { TextButton({ exiting = false; skip = false }) { Text("继续作答") } })
    if (asking) ModalBottomSheet(onDismissRequest = { asking = false }) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(Gutter),
            verticalArrangement = Arrangement.spacedBy(Gap)) {
            Heading(if (lesson == null) "追问解析" else "请 AI 提示思路")
            StudyNotice(notice, busy, reload)
            if (latest?.optString("action") == "explain") AssistantReply(latest.getString("reply"))
            OutlinedTextField(question, { question = it.take(1000) }, label = { Text("具体哪里有疑问？") },
                modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 4)
            PrimaryAction("发送问题", enabled && question.isNotBlank()) { turn("explain", question.trim(), 0) }
            TextButton({ asking = false }) { Text("返回练习") }
        }
    }
    val valid = when (kind) {
        "numeric" -> validNumber(answer)
        else -> answer.isNotBlank() && answer.length <= 2500 && !answer.contains("[?]")
    }
    val scroll = rememberScrollState()
    val remaining = course.optInt("remaining_minutes")
    val points = course.points()
    val passed = points.count { it.optString("status") == "已掌握" }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.heightIn(min = 58.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            IconButton(::leave) { Glyph(R.drawable.ui_arrow_left, label = "返回") }
            Text(if (lesson != null) "今日专项" else if (result != null) "批改结果" else "专项练习",
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (points.isNotEmpty()) Text("掌握 " + passed + " / " + points.size, color = Muted)
        }
        if (points.isNotEmpty()) StudyProgress(passed.toFloat() / points.size)
        StudyNotice(notice, busy, reload)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(Gap)) {
            if (lesson == null && result != null) {
                DailyResult(result)
                TextButton({ asking = true }) { Text("向 AI 追问") }
                HorizontalDivider()
            } else if (latest?.optString("action") in listOf("check", "defer")) {
                ExerciseMath(latest!!.getString("reply"))
            }
            if (next != null) {
                Text(if (lesson == null) "下一项 · " + next.getString("title") else next.getString("title"),
                    style = MaterialTheme.typography.titleLarge)
                Text(next.getString("criterion"), color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (lesson != null) {
                Badge(when (kind) {
                    "choice" -> "单选题"
                    "numeric" -> "数值题"
                    "work" -> "过程题 · 请写出步骤"
                    else -> "简答题"
                } + "  ·  约 " + lesson.optInt("minutes") + " 分钟")
                ExerciseMath(lesson.getString("question"))
                Explanation("要点", lesson.getString("concept"))
                Explanation("例题", lesson.getString("example"))
                SectionTitle("我的解答")
                when (kind) {
                    "choice" -> {
                        val items = lesson.getJSONArray("options")
                        repeat(items.length()) { i ->
                            val label = ('A' + i).toString()
                            Row(Modifier.fillMaxWidth().selectable(
                                selected = answer == label, enabled = enabled, role = Role.RadioButton,
                                onClick = { answer = label }
                            ).padding(vertical = 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RadioButton(answer == label, null, enabled = enabled)
                                Text(label, Modifier.padding(horizontal = 10.dp))
                                ExerciseMath(items.getString(i), Modifier.weight(1f))
                            }
                        }
                    }
                    "numeric" -> {
                        OutlinedTextField(answer, { answer = it.take(48).replace(',', '.') },
                            enabled = enabled, label = { Text("输入数值") }, singleLine = true,
                            suffix = { Text(lesson.optString("unit")) },
                            isError = answer.isNotEmpty() && !valid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth())
                        Row {
                            TextButton({ answer += "-" }, enabled = enabled && (answer.isEmpty() || answer.endsWith("e"))) { Text("负号 −") }
                            TextButton({ answer += "e" }, enabled = enabled && valid && !answer.contains("e", true)) { Text("×10ⁿ") }
                        }
                        if (!valid && answer.isNotEmpty()) Text("请输入小数或科学计数法，如 -1.2e3。单位无需填写。", color = Muted)
                    }
                    else -> {
                        AnswerPhotos(user, course, enabled, { pending = it }, reload) { text, unclear ->
                            answer = listOf(answer, text).filter { it.isNotBlank() }.joinToString("\n")
                            scanned = true
                            uncertain = unclear
                            confirmed = false
                        }
                        if (scanned) Text(if (uncertain || answer.contains("[?]"))
                            "部分笔迹不清，请对照原稿修正 [?] 及遗漏内容。" else "请核对识别内容，可直接修改并补充说明。", color = Pine)
                        OutlinedTextField(answer, {
                            answer = it
                            confirmed = false
                        }, enabled = enabled && !needsRecognition, isError = answer.length > 2500,
                            label = { Text(if (scanned) "核对并修改解法" else "写下你的解法") },
                            supportingText = { Text(answer.length.toString() + " / 2500") },
                            modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 8)
                        if (scanned) {
                            var preview by remember { mutableStateOf("") }
                            LaunchedEffect(answer) {
                                kotlinx.coroutines.delay(500)
                                preview = answer
                            }
                            if (preview.contains('$') && preview.length <= 2500) ExerciseMath(preview)
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Checkbox(confirmed, { confirmed = it }, enabled = enabled && valid && !needsRecognition)
                                Text("已核对，按以上文字批改")
                            }
                        }
                    }
                }
                TextButton({
                    if (pending || answer.isNotBlank()) skip = true else turn("defer", "", 0)
                }, enabled = enabled) { Text("今天跳过，不计成绩") }
            } else if (next != null && remaining > 0) {
                Text("剩余约 " + remaining + " 分钟 · 选择下一题模式", color = Muted)
                listOf("basic" to "零基础 · 分步讲解", "review" to "复习 · 迁移练习",
                    "target" to "目标冲刺 · 诊断练习").forEach { (mode, label) ->
                    OutlinedButton({ turn("lesson", mode, 0) }, enabled = enabled,
                        shape = Control, modifier = Modifier.fillMaxWidth()) { Text(label) }
                }
            } else {
                Text(if (remaining == 0) "今日专项时间已用完，明天继续。" else "今天暂无待练专项。")
                course.points().mapNotNull { it.optString("due").takeIf { day -> day > course.optString("study_day") } }
                    .minOrNull()?.let { Text("下次复测 · " + it, color = Pine) }
            }
        }
        HorizontalDivider(color = Line)
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (lesson != null) {
                TextButton({ asking = true }, enabled = enabled) { Text("提示") }
                PrimaryAction("提交专项", enabled && valid && !needsRecognition && (!scanned || confirmed), Modifier.weight(1f)) {
                    turn("check", answer.trim(), 0)
                }
            } else {
                TextButton(close) { Text("返回") }
                if (next != null && remaining > 0) {
                    val retry = next.optString("status") == "需补强"
                    PrimaryAction(if (retry) "再练一题" else "下一题", enabled, Modifier.weight(1f)) {
                        turn("lesson", if (retry) "review" else prefs.getString("mode/" + accountKey, "basic") ?: "basic", 0)
                    }
                }
            }
        }
    }
}

private val decimal = Regex("""[+−-]?(?:[0-9]{1,20}(?:\.[0-9]{0,16})?|\.[0-9]{1,16})(?:[eE][+−-]?[0-9]{1,2})?""")
internal fun validNumber(value: String) = decimal.matches(value.trim())
