package cn.mastery.study

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun MemoryPage(cards: List<JSONObject>, enabled: Boolean, startDue: Boolean, export: () -> String, send: (JSONObject) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/tab-separated-values")) { uri ->
        if (uri != null) scope.launch {
            message = try {
                withContext(Dispatchers.IO) {
                    val data = export()
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use { it.write(data) }
                }
                "已保存 TSV，导入后再逐卡确认交接。"
            } catch (e: Exception) { "保存失败，请检查连接和文件权限。" }
        }
    }
    var selected by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(if (startDue) cards.firstOrNull { it.optBoolean("due") }?.optString("id").orEmpty() else "")
    }
    val card = cards.find { it.getString("id") == selected }
    val zone = ZoneId.systemDefault()
    val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
    Heading("记忆卡")
    Text("按设备时区 $zone 显示 · 自评不计入客观题掌握分", color = Muted)
    if (card == null) {
        if (cards.isEmpty()) Text("还没有错卡。练习中的真实错答会归入这里。")
        else {
            OutlinedButton({ save.launch("mastery.tsv") }, enabled = enabled) { Text("导出本目标到 Anki · TSV") }
            if (message.isNotBlank()) Text(message)
        }
        cards.sortedByDescending { it.getBoolean("due") }.forEachIndexed { index, c ->
            val status = when (c.getString("mode")) {
                "anki" -> "Anki · 外部进度未知"
                "paused" -> "已暂停"
                else -> if (c.getBoolean("due")) "现在复习" else date.reviewTime(c.textOrNull("due_at")) ?: "时间待同步"
            }
            OutlinedButton({ selected = c.getString("id") }, modifier = Modifier.fillMaxWidth()) {
                Text("卡片 ${index+1} · ${c.getString("source")} · $status")
            }
        }
        return
    }
    TextButton({ selected = "" }) { Text("全部记忆卡") }
    key(selected, card.getInt("version")) {
        val focus = LocalFocusManager.current
        fun act(a: String, value: String = "", back: String = "") {
            focus.clearFocus()
            send(JSONObject().put("id", selected).put("version", card.getInt("version"))
                .put("action", a).put("value", value).put("back", back))
        }
        var flipped by remember { mutableStateOf(false) }
        var editing by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf(false) }
        val mode = card.getString("mode")
        val phase = card.getString("phase")
        val front = card.getString("front")
        val back = card.getString("back")
        val due = card.getBoolean("due")
        Text(card.getString("source") + " · ${card.getJSONArray("evidence").length()} 条错答证据")
        Text(when (mode) {
            "anki" -> "已交给 Anki · 外部进度未知"
            "paused" -> "提醒已暂停"
            else -> "第 ${card.getInt("level")} 档 · 到期 " + (date.reviewTime(card.textOrNull("due_at")) ?: "时间待同步")
        }, color = Pine)
        if ((!due || phase=="learn") && card.getString("result").isNotBlank()) Text(card.getString("result"))
        val courseCard = !card.isNull("module")
        val testing = phase == "test" || phase == "baseline"
        if (courseCard && due && !editing && !flipped && phase != "learn") {
            Panel {
                Heading(if (testing) "独立复测" else "主动回忆")
                Text(front)
                var answer by remember { mutableStateOf("") }
                OutlinedTextField(answer, { answer = it.take(500) }, label = { Text("不看答案，先写下来") }, enabled = enabled)
                Button({ act("check", answer) }, enabled = enabled && answer.isNotBlank()) { Text("交给 AI 核对") }
                if (!testing) TextButton({flipped=true},enabled=enabled) { Text("翻面自评") }
            }
        } else if (testing && due) {
            Panel {
                Heading(if (phase == "test") "换题复测" else "基线复测")
                Text(card.getString("quiz"))
                var answer by remember { mutableStateOf("") }
                OutlinedTextField(answer, { answer = it.take(500) }, label = { Text("复测答案") }, enabled = enabled)
                Button({ act("answer", answer) }, enabled = enabled && answer.isNotBlank()) { Text("提交复测") }
            }
        } else if (!editing) {
            Panel {
                Heading(if (phase == "learn") "重学知识点" else "先回忆，再翻面")
                Text(front)
                if (!flipped && phase != "learn") Button({ flipped = true }) { Text("翻面查看") }
                else {
                    HorizontalDivider()
                    Text(back, color = Pine)
                    val evidence = card.getJSONArray("evidence")
                    repeat(evidence.length()) { Text(evidence.getString(it), color = Muted) }
                    if (due && phase == "learn") Button({ act("learn") }, enabled = enabled) { Text(if(courseCard) "已重学，独立复测" else "已重学，换题验证") }
                    else if (due) {
                        Button({ act("known") }, enabled = enabled) { Text("独立答对") }
                        OutlinedButton({ act("hint") }, enabled = enabled) { Text("提示后答对") }
                        OutlinedButton({ act("forgot") }, enabled = enabled) { Text("忘记了") }
                    }
                }
            }
            TextButton({ editing = true }) { Text("编辑问答") }
        } else {
            var question by remember { mutableStateOf(front) }
            var answer by remember { mutableStateOf(back) }
            OutlinedTextField(question, { question = it.take(1000) }, label = { Text("卡片正面") })
            OutlinedTextField(answer, { answer = it.take(1000) }, label = { Text("卡片背面") })
            Button({ act("edit", question, answer) }, enabled = enabled && question.isNotBlank() && answer.isNotBlank()) { Text("保存问答") }
            TextButton({ editing = false }) { Text("取消编辑") }
        }
        if (mode == "anki") {
            Button({ act("return") }, enabled = enabled) { Text("切回应用并做基线题") }
        } else {
            TextButton({ act(if (mode == "app") "pause" else "resume") }, enabled = enabled) {
                Text(if (mode == "app") "暂停提醒" else "恢复提醒")
            }
            TextButton({ confirm = true }, enabled = enabled) { Text("交给 Anki 复习") }
            if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                title = { Text("已在 Anki 导入这张卡？") },
                text = { Text("确认后本应用停止提醒，无法读取外部进度。") },
                confirmButton = { TextButton({ act("anki") }, enabled = enabled) { Text("确认交接") } },
                dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
        }
    }
}
