package cn.mastery.study

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

private val causes = linkedMapOf("syntax" to "情态动词后结构", "meaning" to "近形词混淆", "uncertain" to "待辨因")

@Composable
fun EnglishPractice(state: JSONObject, enabled: Boolean, send: (String, String) -> Unit) {
    val stage = state.getString("stage")
    val menu = stage == "menu"
    val reviewing = stage == "feedback" || stage == "done"
    Heading(if (menu) "英语训练" else state.getString("role") + " · 英语训练")
    if (menu) {
        Panel {
            Heading("先想一想，再看提示")
            Text("用一则改期通知练习选词、解释和迁移。", color = Muted)
            Button({ send("tutor", "") }, enabled = enabled) { Text("导师引导") }
        }
        Panel {
            Heading("考官测验")
            Text("选词库练识词和拼写，有配套例句时再做语境题。专项复测提供两组新题，建议隔天完成。", color = Muted)
            OutlinedButton({ send("retest", "") }, enabled = enabled) { Text("改期通知专项复测") }
            state.getJSONArray("books").rows().forEach { row ->
                val book = row.getString("book")
                OutlinedButton({ send("exam", book) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                    Text("$book  ·  ${row.getInt("size")} 个义项")
                }
            }
        }
        return
    }
    state.textOrNull("book")?.let {
        Text("$it  /  第 ${state.getInt("chapter")} 组  /  ${state.getString("pos")}", color = Muted)
    }
    val item = state.getString("item")
    val hints = state.getJSONArray("hints")
    Panel {
        Text(state.getString("prompt"), fontSize = 21.sp, lineHeight = 29.sp)
        state.textOrNull("first")?.let {
            Text("导师题首答  $it", color = Muted)
        }
        if (reviewing) {
            val last = state.getJSONArray("records").rows().last()
            Text("你的回答  " + last.getString("answer"))
            if (last.getInt("hints") > 0) Text("提示后作答", color = Muted)
        }
        state.optString("notice").takeIf { it.isNotBlank() }?.let { Text(it, color = Pine) }
        if (state.optBoolean("repeat")) Text("原题复练，不重复计分", color = Muted)
        repeat(hints.length()) { Text(hints.getString(it), color = Pine) }
        if (stage == "question" || stage == "probe" || stage == "retell") {
            val options = state.getJSONArray("options")
            if (options.length() > 0) {
                repeat(options.length()) { i ->
                    val option = options.getString(i)
                    OutlinedButton({ send("answer", option) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                        Text(option)
                    }
                }
            } else {
                val retell = stage == "retell"
                var answer by remember {
                    mutableStateOf(if (retell) state.getJSONArray("retellings").rows().lastOrNull()?.getString("text").orEmpty() else "")
                }
                OutlinedTextField(answer, { answer = it.take(500) }, enabled = enabled,
                    label = { Text(if (retell) "用自己的话复述" else "英文拼写") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false,
                        keyboardType = if (retell) KeyboardType.Text else KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth())
                val focus = LocalFocusManager.current
                Button({
                    focus.clearFocus()
                    send(if (retell) "retell" else "answer", answer)
                },
                    enabled = enabled && answer.isNotBlank()) {
                    Text(if (retell) "提交复述" else "提交拼写")
                }
            }
            if (hints.length() < 2 && (stage == "probe" || item in listOf("transfer", "context2", "context3"))) {
                TextButton({ send("hint", "") }, enabled = enabled) {
                    Text(if (hints.length() == 0) "申请线索" else "再给一条线索")
                }
            }
            if (stage == "probe") TextButton({ send("explain", "") }, enabled = enabled) { Text("查看解析") }
        }
    }
    if (reviewing) {
        state.textOrNull("diagnosis")?.let { evidence ->
            Panel {
                Heading("错因复核")
                Text(evidence)
                Text("当前归因  " + causes[state.getString("cause")], color = Pine)
                var editing by remember { mutableStateOf(false) }
                TextButton({ editing = !editing }) { Text("更正归因") }
                if (editing) causes.forEach { (code, title) ->
                    OutlinedButton({ send("correct", code) }, enabled = enabled) { Text(title) }
                }
            }
        }
        if (stage == "feedback") {
            Button({ send("next", "") }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text(when (state.getString("next")) {
                    "syntax_drill" -> "补练句法"
                    "meaning_drill" -> "补练辨义"
                    "spell_drill" -> "加练拼写"
                    else -> "继续下一题"
                })
            }
        } else Text("本轮任务已完成", color = Pine)
        Panel {
            Heading("本知识点的掌握度")
            state.getJSONArray("scores").rows().forEach { score ->
                val grade = if (score.getInt("count") < 3) "" else "  ${score.getDouble("score")} 分"
                Text("${score.getString("skill")}  ·  ${score.getInt("count")} 题$grade  ·  ${score.getString("status")}")
            }
            Text("至少 3 条有效记录，达到 80 分且跨日独立答对新题后推进。", color = Muted)
        }
        Panel {
            Heading("本轮回看")
            state.textOrNull("first")?.let {
                Text("首次选择 $it，使用 ${state.optInt("used_hints")} 条提示")
                Text(if (state.getBoolean("first_correct")) "首答正确" else "首答有误")
                state.textOrNull("revision")?.let { revised -> Text("追问后选择 $revised") }
                Text("may 后用动词原形，affect 在本句表示影响。", color = Muted)
            }
            state.getJSONArray("retellings").rows().forEach {
                Text(it.getString("text"))
                if (it.getString("issue").isNotBlank()) Text(it.getString("issue"), color = Muted)
            }
            state.getJSONArray("records").rows().forEach {
                Text(it.getString("skill") + " · " + it.getString("answer") + if (it.getBoolean("correct")) "  ✓" else "  ✗")
                Text(it.getString("why"), color = Muted)
            }
        }
    }
    TextButton({ send("menu", "") }, enabled = enabled) { Text("结束本轮并选词库") }
}
