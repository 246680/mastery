package cn.mastery.study

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
fun CampusMail(state: JSONObject, enabled: Boolean, draft: String?, edit: (String) -> Unit,
               send: (String, String, String, Int) -> Unit) {
    val stage = state.getString("stage")
    val editions = state.getJSONArray("editions").rows()
    val original = editions.lastOrNull()?.getString("text").orEmpty()
    val focus = LocalFocusManager.current
    fun submit(action: String, text: String = "", dimension: String = "", edition: Int = 0) {
        focus.clearFocus()
        send(action, text, dimension, edition)
    }
    val review = stage == "review"
    var revising by remember { mutableStateOf(false) }
    val writing = stage == "draft" || stage == "revise" || revising
    val step = when (stage) {
        "draft" -> "1 / 4   独立初稿"
        "probe" -> "2 / 4   收件人来信"
        "constraint" -> "3 / 4   突发情况"
        "revise" -> "4 / 4   修订通知"
        else -> "实战回顾"
    }
    Heading("校园活动改期邮件")
    Text("$step  ·  仅供模拟，不会发送", color = Pine)
    Panel {
        Text(state.getString("brief"))
        if (stage == "draft") Text("请独立完成一封英文通知。提交后才会收到回信。", color = Muted)
    }
    state.getJSONArray("dialogue").rows().forEach { row ->
        Panel {
            Text("志愿者 Alex", color = Pine)
            Text(row.getString("question"))
            row.textOrNull("reply")?.let { Text("我的回复  $it", color = Muted) }
        }
    }
    state.textOrNull("hint")?.let { Text("已使用提示  $it", color = Pine) }
    if (stage in listOf("constraint", "revise") && !state.has("hint")) {
        TextButton({ submit("hint") }, enabled = enabled) { Text("请求思路提示") }
    }
    if (review && !revising) {
        Text("本地量表建议 · 不计入客观题掌握分", color = Muted)
        var selected by remember { mutableIntStateOf(editions.lastIndex) }
        editions.forEachIndexed { index, _ ->
            TextButton({ selected = index }) {
                Text(if (index == 0) "查看初稿" else "查看第 ${index + 1} 版")
            }
        }
        val current = editions[selected]
        Panel {
            Heading("第 ${selected + 1} 版原文")
            Text(current.getString("text"))
            if (selected > 0) {
                HorizontalDivider()
                Text("初稿对照", color = Pine)
                Text(editions.first().getString("text"))
            }
        }
        var challenge by remember(selected) { mutableStateOf("") }
        var reason by remember(selected) { mutableStateOf("") }
        current.getJSONArray("notes").rows().groupBy { it.getString("dimension") }.forEach { (name, notes) ->
            Panel {
                Heading(name)
                notes.forEach { note ->
                    val status = if (note.getBoolean("met")) "已体现" else "需核对"
                    Text("$status · " + note.getString("criterion"), color = Pine)
                    val quote = note.getString("quote")
                    Text(if (quote.isBlank()) "未找到对应原句" else "“$quote”", color = Muted)
                    Text(note.getString("message"))
                }
                TextButton({ challenge = name; reason = "" }) { Text("质疑$name") }
                if (challenge == name) {
                    OutlinedTextField(reason, { reason = it.take(4000) }, label = { Text("质疑理由") },
                        enabled = enabled, modifier = Modifier.fillMaxWidth())
                    Button({ submit("challenge", reason, name, selected + 1) }, enabled = enabled && reason.isNotBlank()) {
                        Text("记录质疑")
                    }
                }
            }
        }
        state.getJSONArray("challenges").rows().forEach {
            Text("待人工复核 · 第 ${it.getInt("edition")} 版 · ${it.getString("dimension")}\n${it.getString("text")}", color = Pine)
        }
        Button({ revising = true }, enabled = enabled) { Text("继续修订") }
    } else {
        val revised = writing && stage != "draft"
        val label = when {
            revised -> "英文修订稿"
            writing -> "英文初稿"
            else -> "回复志愿者"
        }
        if (revised) Text("请结合来信更新整封邮件，保留原来的确认期限。", color = Muted)
        val text = draft ?: if (revised) original else ""
        OutlinedTextField(text, { edit(it.take(4000)) }, label = { Text(label) }, enabled = enabled,
            minLines = if (writing) 6 else 2, maxLines = 14, modifier = Modifier.fillMaxWidth())
        val valid = if (writing) Regex("[A-Za-z]+").findAll(text).count() >= 8 &&
            text.trim() != original.trim() else text.isNotBlank()
        if (!valid && writing) Text(if (revised) "请修改原文后提交，至少 8 个英文单词。" else "至少 8 个英文单词。", color = Muted)
        Button({ submit(if (revised) "revise" else if (writing) "draft" else "reply", text) },
            enabled = enabled && valid, modifier = Modifier.fillMaxWidth()) {
            Text(if (writing) "提交$label" else "提交回复")
        }
        if (revising) TextButton({ revising = false }) { Text("返回量表") }
        if (!writing) Panel { Heading("我的初稿"); Text(original) }
    }
}
