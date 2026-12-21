package cn.mastery.study

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import org.json.JSONObject
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun WeekPage(state: JSONObject, enabled: Boolean, send: (JSONObject) -> Unit) {
    Heading("七日复测")
    val time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
    fun command(action: String) = JSONObject().put("action",action)
    when (state.getString("status")) {
        "left" -> Text("已退出本轮试点。普通学习与记忆卡仍可使用。")
        "invited" -> {
            Text("自愿参加 · 不影响日常学习",color = Pine)
            Text("请先阅读负责人提供的试用说明并完成知情同意。参加后，系统记录 affect / effect 指定题的首错、复测正误、提示和时间，并统计计划、复习及命题表现。负责人可导出脱敏汇总。")
            Text("首错满 6 天至未满 9 天可复测。先答新题，再做原题。可随时退出，退出后删除本轮复测任务，普通学习记录和已导出的汇总保留。")
            Button({ send(command("join")) },enabled=enabled) { Text("已知情，自愿参加") }
        }
        else -> {
            val tasks=state.getJSONArray("tasks").rows()
            val question=state.optJSONObject("next")
            if (tasks.isEmpty()) Text("已参加。正常完成今日练习或英语训练，指定识别、拼写和应用题首次出错后才会安排复测。无需故意答错。")
            if (question != null) {
                val kind=question.getString("kind")
                val task=question.getString("task")
                fun submit(action:String)=command(action).put("kind",kind).put("task",task)
                var value by remember(task,kind) { mutableStateOf("") }
                Panel {
                    Heading(question.getString("skill") + if(kind=="transfer") " · 同技能新题" else " · 原题重做")
                    Text(question.getString("prompt"))
                    val options=question.getJSONArray("options")
                    if (options.length()==0) {
                        OutlinedTextField(value,{value=it.take(500)},enabled=enabled,label={Text("独立拼写")})
                    } else repeat(options.length()) { i ->
                        val option=options.getString(i)
                        OutlinedButton({value=option}, enabled=enabled, modifier=Modifier.fillMaxWidth()) {
                            Text(if(value==option) "✓ $option" else option)
                        }
                    }
                    if (question.isNull("hint")) {
                        TextButton({send(submit("hint"))},enabled=enabled) { Text("查看提示（将标记辅助）") }
                    } else Text("已用提示 · "+question.getString("hint"),color=Pine)
                    Button({send(submit("answer").put("value",value.trim()))},enabled=enabled && value.isNotBlank()) { Text("提交七日答案") }
                    Text("仅记录首次提交。两题完成后显示结果。",color=Muted)
                }
            }
            tasks.forEach { row ->
                Panel {
                    val status=when {
                        row.getInt("done")==2 -> "已完成"
                        row.getString("phase")=="closed" -> "窗口已结束"
                        row.getString("phase")=="open" -> "可作答"
                        else -> "等待开放"
                    }
                    Text(row.getString("skill")+" · "+status+" · "+row.getInt("done")+"/2",color=Pine)
                    val opens = time.reviewTime(row.textOrNull("opens"))
                    val closes = time.reviewTime(row.textOrNull("closes"))
                    Text(if (opens != null && closes != null) "$opens 至 $closes 前" else "复测时间待同步")
                    row.optJSONArray("result")?.rows()?.forEach { result ->
                        val label=if(result.getString("kind")=="transfer") "新题" else "原题"
                        val grade=when {
                            result.isNull("correct") -> "未提交"
                            !result.getBoolean("correct") -> "答错"
                            result.getBoolean("hinted") -> "提示后答对"
                            else -> "独立答对"
                        }
                        Text("$label · $grade")
                    }
                }
            }
            Text("试点反馈 · 只保留最后一项")
            listOf("难度合适","题目有歧义","提示不清楚","复测时间不便","使用遇到问题").forEach { choice ->
                TextButton({send(command("feedback").put("value",choice))},enabled=enabled) {
                    Text(if(state.optString("feedback")==choice) "已反馈 · $choice" else choice)
                }
            }
            var confirm by remember { mutableStateOf(false) }
            TextButton({confirm=true},enabled=enabled) { Text("退出本轮试点") }
            if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("确认退出？")},
                text={Text("将删除本轮复测任务和反馈，不能重新参加本轮。普通学习记录保留。")},
                confirmButton={TextButton({confirm=false;send(command("leave"))}, enabled=enabled){Text("确认退出")}},
                dismissButton={TextButton({confirm=false}){Text("取消")}})
        }
    }
}
