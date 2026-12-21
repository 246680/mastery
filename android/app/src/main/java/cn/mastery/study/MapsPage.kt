package cn.mastery.study

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

private fun cache(context: Context, user: Account) =
    context.getSharedPreferences("maps-${user.host}-${user.id}", Context.MODE_PRIVATE)

fun clearMaps(context: Context, user: Account, id: String) {
    val prefs = cache(context,user)
    val editor = prefs.edit()
    prefs.all.keys.filter { it.startsWith("$id/") }.forEach { editor.remove(it) }
    editor.apply()
}

@Composable
fun MapsPage(user: Account, goal:String, legacy:Boolean, initial: JSONObject?, library: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(user) { cache(context,user) }
    var source by remember { mutableStateOf(initial) }
    var kind by remember { mutableStateOf("") }
    var doc by remember { mutableStateOf<JSONObject?>(null) }
    var selected by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf("") }
    var original by remember { mutableStateOf(false) }
    var offline by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var citation by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun fetch(path: String, body: JSONObject? = null) = request(user.host,path,user.token,body?.toString(),
        body?.let { UUID.randomUUID().toString() })
    fun load(action: String = "", text: String = "") {
        val file = source ?: return
        val id = file.getString("id")
        val version = file.getInt("version")
        val key = "$id/$version/$kind"
        val revision = doc?.optInt("revision") ?: 0
        busy = true
        error = ""
        citation = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (action.isNotEmpty() && action != "locate") {
                        fetch("maps", JSONObject().put("action",action).put("id",id).put("version",version)
                            .put("revision",revision).put("kind",kind).put("text",text).put("index",selected))
                    }
                    if (action == "locate") fetch("sources/$id/$version/$text") else fetch("maps/$key")
                }
                if (action == "locate") {
                    val lines = result.getJSONArray("lines").rows()
                    citation = lines.joinToString("\n") {
                        (if (it.getInt("position") == text.toInt()) "▶ " else "") + it.getString("body")
                    }
                } else {
                    doc = result
                    offline = false
                    if (result.getInt("revision") > 0) prefs.edit().putString(key,result.put("goal_id",goal).toString()).apply()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: ApiError) {
                if (e.status == 409) {
                    prefs.edit().remove(key).apply()
                    doc = null
                }
                error = when(e.status) {
                    409 -> "资料或导图已变化，请重载或返回资料库。"
                    422 -> "请检查每行长度和节点数量。"
                    else -> "请求失败，请检查登录和服务状态。"
                }
            } catch (e: java.io.IOException) {
                offline = true
                doc = prefs.getString(key,null)?.let { JSONObject(it) }
                error = if (doc == null) "离线，尚未缓存此图。" else "离线只读 · 显示上次保存的版本"
            } finally { busy = false }
        }
    }
    Heading("思维导图")
    val file = source
    if (file == null) {
        Button(library) { Text("从资料库开始") }
        Text("最近保存 · 支持离线阅读", color = Pine)
        prefs.all.toSortedMap().values.forEach { raw ->
            val saved = JSONObject(raw.toString())
            if(saved.optString("goal_id")!=goal && !(legacy && !saved.has("goal_id"))) return@forEach
            TextButton({
                source = saved
                kind = saved.getString("kind")
                load()
            }, enabled = !busy) {
                Text(saved.getString("name") + if(saved.getString("kind") == "auto") " · 资料图" else " · 复述图")
            }
        }
        return
    }
    Text(file.getString("name") + " · v" + file.getInt("version"), color = Pine)
    if (kind.isEmpty()) {
        Text("资料图按章节提取最多 48 个原文片段。想检验记忆，可以先独立复述。")
        Button({ kind = "auto"; load() }) { Text("生成或打开资料图") }
        OutlinedButton({ kind = "recall"; load() }) { Text("独立复述") }
        return
    }
    Row {
        TextButton({
            kind = ""; doc = null; selected = 0; citation = null; error = ""; original = false
        }, enabled = !busy) { Text("切换导图") }
        TextButton({ load() },enabled = !busy) { Text("重新加载") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error.isNotBlank()) Text(error, color = Muted)
    val state = doc ?: return
    val revision = state.getInt("revision")
    val writable = !busy && !offline && !original
    if (revision == 0) {
        if (kind == "auto") {
            LaunchedEffect(state) { load("start") }
        } else {
            Text("先凭记忆写大纲，每行一个节点，最多 32 行，每行 420 字。提交后保留原稿。")
            OutlinedTextField(draft,{ draft = it.take(6000) },minLines = 4,label = { Text("我的空白大纲") },
                modifier = Modifier.fillMaxWidth())
            Button({ load("start",draft) }, enabled = writable && draft.isNotBlank()) { Text("提交大纲") }
        }
        return
    }
    val nodes = state.getJSONArray(if(original) "original" else "nodes").rows()
    val current = nodes[selected]
    Row {
        TextButton({ original = !original; citation = null },enabled = !busy) {
            Text(if(original) "返回修订版" else "查看原稿")
        }
        TextButton({ load("undo") },enabled = writable && state.getInt("previous") > 0) { Text("撤销上次修改") }
    }
    Text(if(original) "原稿 · 只读" else "第 $revision 版 · ${nodes.size} 个节点", color = Pine)
    fun choose(i: Int) { if (!busy && i in nodes.indices) { selected = i; citation = null } }
    MapView(outlineTree(file.getString("name"),nodes),::choose)
    Panel {
        Heading("节点 ${selected+1} · " + current.getString("chapter"))
        var title by remember(selected,revision,original) { mutableStateOf(current.getString("title")) }
        if (original || offline) Text(title)
        else {
            OutlinedTextField(title, { title = it.take(420) },label = { Text("节点内容") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            TextButton({ load("edit",title) },enabled = writable && title.isNotBlank() && title != current.getString("title")) {
                Text("保存改写")
            }
        }
        if (!original && current.getString("tip").isNotBlank()) {
            Text(current.getString("tip"), color = Pine)
            Text(current.getString("replacement"))
            Button({ load("accept") },enabled = writable) { Text("采纳此项") }
        }
        if (current.isNull("position")) Text("没有匹配的原段，请自行核对。")
        else {
            val where = if (current.isNull("page")) "第 ${current.getInt("paragraph")} 段" else "第 ${current.getInt("page")} 页"
            TextButton({ load("locate",current.getString("position")) },enabled = !busy && !offline) {
                Text("定位原文 · $where")
            }
            citation?.let { Text(it) }
        }
    }
    Heading("文本大纲")
    nodes.forEachIndexed { i,n ->
        TextButton({ choose(i) },enabled = !busy) {
            Text("${i+1} · " + n.getString("chapter") + " / " + n.getString("title"),modifier = Modifier.fillMaxWidth())
        }
    }
}
