package cn.mastery.study

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private val labels = linkedMapOf(
    "goal" to "目标", "level" to "基础", "minutes" to "每日分钟",
    "constraint" to "约束", "baseline" to "基线题"
)

@Composable
fun MapEntry(state: JSONObject, open: () -> Unit) {
    val done = state.getJSONArray("completed").length()
    val modules = state.getJSONArray("active").rows()
    val label = when {
        state.getInt("version") == 0 -> "制定学习地图"
        !state.isNull("field") -> "继续顾问访谈"
        state.getJSONArray("draft").length() > 0 -> "核对地图草稿"
        else -> "我的学习地图"
    }
    Panel {
        if (modules.isNotEmpty()) {
            val next = modules.getOrNull(done)
            Text(next?.let { "今日先修  " + it.getString("title") } ?: "模块任务已完成", color = Pine)
            if (next != null) Text(next.getString("task"))
        } else Text("从你的英语目标开始", color = Pine)
        Button(open) { Text(label) }
    }
}

private fun turn(action: String, value: String = "") =
    JSONObject().put("action", action).put("value", value)

@Composable
fun Advisor(state: JSONObject, enabled: Boolean, send: (JSONObject) -> Unit) {
    val profile = state.getJSONObject("profile")
    val field = state.textOrNull("field")
    var input by remember { mutableStateOf("") }
    var showAnswers by remember { mutableStateOf(false) }
    Heading(if (field != null) "课程顾问" else "学习地图")
    if (field != null) {
        Text("已了解 ${profile.length()} / 5", color = Muted)
        Panel {
            Text(state.getString("question"))
            if (field == "baseline") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in listOf("change", "changes")) {
                        Button({ send(turn("answer", choice)) }, enabled = enabled) { Text(choice) }
                    }
                }
            } else {
                OutlinedTextField(input, { input = it.take(500) }, enabled = enabled,
                    label = { Text(labels.getValue(field)) }, modifier = Modifier.fillMaxWidth())
                Button({ send(turn("answer", input.trim())) }, enabled = enabled && input.isNotBlank()) {
                    Text("提交回答")
                }
            }
            TextButton({ send(turn("skip")) }, enabled = enabled) { Text("跳过这一步") }
        }
    } else {
        val draft = state.getJSONArray("draft").rows()
        val modules = draft.ifEmpty { state.getJSONArray("active").rows() }
        val done = state.getJSONArray("completed").length()
        val version = state.getInt("plan_version")
        val budget = profile.textOrNull("minutes") ?: "20"
        var minutes by remember { mutableStateOf(budget) }
        Text(if (draft.isNotEmpty()) "草稿 · ${modules.size} 个模块" else "已启用第 $version 版 · 已完成 $done / ${modules.size}", color = Pine)
        if (draft.isEmpty() && modules.isNotEmpty()) {
            var chosen by remember(version) { mutableIntStateOf(-1) }
            MapView(planTree(modules)) { chosen = it }
            modules.getOrNull(chosen)?.let { selected ->
                Panel {
                    Heading("已定位模块 ${chosen+1}")
                    Text(selected.getString("title"))
                    Text(selected.getString("purpose"))
                    Text("任务 · " + selected.getString("task"))
                }
            }
        }
        Text(state.getString("diagnosis"))
        Text(state.getString("source"), color = Muted)
        if (profile.isNull("minutes")) Text("暂按每天 20 分钟安排，可在下方修改。")
        if (draft.isNotEmpty()) {
            Button({ send(turn("confirm")) }, enabled = enabled) { Text("确认学习地图") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(minutes, { minutes = it.take(4) }, enabled = enabled,
                label = { Text("每天分钟数") }, modifier = Modifier.weight(1f))
            TextButton({ send(turn("budget", minutes)) }, enabled = enabled && minutes != budget) {
                Text("重排时间")
            }
        }
        if (draft.isEmpty()) {
            Row {
                for (role in listOf("导师","考官","案例")) {
                    TextButton({ send(turn("role", role)) }, enabled = enabled) { Text(role) }
                }
            }
            state.textOrNull("question")?.let { Text(state.getString("role") + " · " + it) }
        }
        modules.forEachIndexed { i, module ->
            ModulePanel(i, module, enabled, i < done, draft.isEmpty() && i == done, send)
        }
    }
    if (profile.length() > 0) {
        TextButton({ showAnswers = !showAnswers }) { Text("回看与修改回答") }
        if (showAnswers) labels.forEach { (key, title) ->
            if (profile.has(key)) {
                Text(title + " · " + (profile.textOrNull(key) ?: "已跳过"))
                TextButton({ send(turn("revise", key)) }, enabled = enabled) { Text("修改$title") }
            }
        }
    }
}

@Composable
private fun ModulePanel(index: Int, module: JSONObject, enabled: Boolean, done: Boolean,
                        current: Boolean, send: (JSONObject) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val fields = linkedMapOf("title" to "模块名称", "purpose" to "意义", "prerequisite" to "先修序号（0 为无）",
        "pitfall" to "易错点", "minutes" to "预计分钟", "task" to "课后任务", "evidence" to "达标证据")
    val values = remember { mutableStateMapOf<String,String>().apply {
        fields.keys.forEach { put(it, module.getString(it)) }
    } }
    var extra by remember(module.toString()) { mutableStateOf(module.optJSONArray("extra_prerequisites")?.join(",").orEmpty()) }
    Panel {
        Heading("${index + 1}. " + module.getString("title"))
        if (editing) {
            fields.forEach { (key, title) ->
                OutlinedTextField(values.getValue(key), { values[key] = it.take(500) },
                    label = { Text(title) }, modifier = Modifier.fillMaxWidth())
            }
            if (index >= 2) OutlinedTextField(extra, { extra = it.take(20) },
                label = { Text("其他先修序号，用逗号分隔") })
            val others = if (extra.isBlank()) emptyList() else extra.replace('，', ',').split(',').map { it.trim().toIntOrNull() ?: -1 }
            val before = values["prerequisite"]?.toIntOrNull() ?: -1
            val length = values["minutes"]?.toIntOrNull() ?: 0
            Button({
                val edited = JSONObject(values.toMap()).put("prerequisite", before).put("minutes", length)
                edited.put("extra_prerequisites", org.json.JSONArray(others))
                send(turn("edit").put("module", edited).put("index", index))
            }, enabled = enabled && others.distinct().size == others.size && others.all { it in 1..index && it != before } && before in 0..index && length in 1..1440 && values.values.none { it.isBlank() }) {
                Text("保存模块")
            }
            TextButton({ editing = false }) { Text("取消") }
        } else {
            val prerequisite = module.getInt("prerequisite")
            Text("${module.getInt("minutes")} 分钟  ·  " +
                if (prerequisite == 0) "无前置要求" else "先修模块 $prerequisite", color = Pine)
            if (extra.isNotEmpty()) Text("其他先修模块 $extra", color = Pine)
            for (key in listOf("purpose","pitfall","task","evidence")) Text("${fields[key]}  ${module.getString(key)}")
            if (done) Text("任务已完成", color = Pine)
            else TextButton({ editing = true }, enabled = enabled) { Text("编辑模块 ${index + 1}") }
            if (current) Button({ send(turn("complete").put("index", index)) }, enabled = enabled) {
                Text("记录任务完成")
            }
        }
    }
}
