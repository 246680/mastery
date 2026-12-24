package cn.mastery.study

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*
import org.json.JSONObject

private val statusLabels = mapOf("queued" to "排队中", "running" to "命题中", "review" to "待审核",
    "failed" to "生成失败，可练已发布库存题", "published" to "已发布", "closed" to "已关闭")

@Composable
fun QuizPage(user: Account, goal:String, enabled: Boolean, snapshot: JSONObject, library:()->Unit, submit: (JSONObject) -> Unit) {
    val scope = rememberCoroutineScope()
    var pool by remember { mutableStateOf<JSONObject?>(null) }
    var notice by remember { mutableStateOf("") }
    var citation by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var showQuestion by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(goal,snapshot,refresh) {
        do {
            loading=true
            try {
                retry?.let { job ->
                    val body=JSONObject()
                    listOf("source_id","version","position","skill","difficulty").forEach { body.put(it,job.get(it)) }
                    withContext(Dispatchers.IO) {
                        request(user.host,"quiz-jobs",user.token,body.toString(),java.util.UUID.randomUUID().toString())
                    }
                    retry=null
                }
                val loaded = withContext(Dispatchers.IO) { request(user.host, "quiz-jobs?goal_id=$goal", user.token) }
                val polling=loaded.getJSONArray("jobs").rows().any { it.optString("state") in listOf("queued","running","review") }
                val changed=pool?.toString()!=loaded.toString()
                pool = loaded
                notice = quizFeedback(changed,loaded.optInt("available"))
                if (!polling) break
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                retry=null
                notice=when(e) {
                    is java.net.SocketTimeoutException -> quizFeedback(false,0,"连接超时")
                    is ApiError -> quizFeedback(false,0,if(e.status==429)"已达命题额度" else "服务返回 ${e.status}")
                    else -> quizFeedback(false,0,"请检查网络或重新登录")
                }
                break
            } finally { loading=false }
            delay(3000)
        } while (isActive)
    }
    Heading("材料测验")
    Text("在私人资料库打开引用，选择「用此段生成测验」。仅审核通过的题目可练习。", color = Muted)
    TextButton({ if(!loading) {loading=true;refresh++;citation=""} },enabled=!loading) {
        Text(if(loading)"正在刷新…" else if(notice.startsWith("刷新失败"))"重试刷新题库" else "刷新题库")
    }
    if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (notice.isNotBlank()) Text(notice)
    val data = pool ?: return
    fun valid(item:JSONObject):Boolean {
        val options=item.optJSONArray("options") ?: return false
        return !item.textOrNull("prompt").isNullOrBlank() && !item.textOrNull("item").isNullOrBlank() &&
            options.length()>=2 && (0 until options.length()).all { !options.optJSONObject(it)?.textOrNull("text").isNullOrBlank() }
    }
    val next = data.optJSONObject("next")?.takeIf(::valid)
    val history = data.optJSONArray("history")?.rows().orEmpty().filter(::valid)
    if (showQuestion && next != null) {
        key(next.getString("item")) {
            var selected by remember { mutableIntStateOf(-1) }
            Panel {
                Text(next.getString("name") + " · v" + next.getInt("version"), color = Pine)
                Heading(next.getString("prompt"))
                next.getJSONArray("options").rows().forEachIndexed { index, option ->
                    OutlinedButton({ selected = index }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                        Text((if (selected == index) "✓ " else "") + ('A'+index) + ". " + option.getString("text"))
                    }
                }
                Button({
                    showQuestion = false
                    citation = ""
                    submit(JSONObject().put("item", next.getString("item")).put("picked", selected))
                }, enabled = enabled && selected >= 0) { Text("提交材料答案") }
            }
        }
    } else if (next != null) {
        Button({ showQuestion = true; citation = "" }, enabled = enabled) { Text("继续材料测验") }
    } else Text("当前没有待答题目", color = Muted)
    if (history.isNotEmpty()) {
        var chosen by remember(history.first().getString("item")) { mutableIntStateOf(0) }
        val last = history[chosen.coerceAtMost(history.lastIndex)]
        Panel {
            Heading(if (last.getBoolean("correct")) "回答正确" else "已生成错卡")
            Text(last.getString("prompt"))
            val options = last.getJSONArray("options")
            Text("原答  " + options.getJSONObject(last.getInt("picked")).getString("text"))
            Text("正确答案  " + options.getJSONObject(last.getInt("solution")).getString("text"))
            Text(last.getString("diagnosis"), color = Pine)
            Text(last.getString("reason"))
            Text("依据  " + last.getString("evidence"), color = Muted)
            TextButton({
                scope.launch {
                    val path = "sources/${last.getString("source_id")}/${last.getInt("version")}/${last.getInt("position")}"
                    citation = try {
                        val lines = withContext(Dispatchers.IO) { request(user.host, path, user.token).getJSONArray("lines").rows() }
                        val line = lines.first { it.getInt("position") == last.getInt("position") }
                        val where = if (line.isNull("page")) "第 ${line.getInt("paragraph")} 段" else "第 ${line.getInt("page")} 页"
                        "原文定位 · ${last.getString("name")} · $where\n${line.getString("body")}"
                    } catch (e: java.io.IOException) { "来源已变化或连接失败，请刷新。" }
                }
            }) { Text("定位讲义原段") }
            if (citation.isNotBlank()) Text(citation)
            if (history.size > 1) TextButton({ chosen = (chosen+1)%history.size; citation = "" }) { Text("切换作答记录") }
        }
    }
    Heading("命题任务")
    val jobs=data.getJSONArray("jobs").rows()
    if(jobs.isEmpty()) Text("还没有命题任务。选择一段资料即可生成题目。",color=Muted)
    if(next==null) OutlinedButton(library,enabled=enabled){Text("去资料库生成题目")}
    if(jobs.any{it.optString("state") in listOf("queued","running")}) LinearProgressIndicator(Modifier.fillMaxWidth())
    jobs.forEach {
        if(it.optString("state")=="failed") {
            Text(when(it.optString("error")){
                "lease","timeout"->"命题超时"
                "provider"->"命题服务未能响应"
                ""->"没有生成新的有效题目"
                else->"命题服务或题目校验失败"
            })
            if(it.has("source_id")) TextButton({if(!loading){loading=true;retry=it;refresh++}},enabled=enabled && !loading){Text("重新命题")}
        }
        val skill = if (it.getString("skill") == "detail") "细节" else "应用"
        val level = if (it.getString("difficulty") == "basic") "基础" else "进阶"
        Text(it.getString("name")+" · $skill · $level · "+statusLabels[it.getString("state")])
    }
}
