package cn.mastery.study

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

private const val supported = "PDF、DOCX、PPT、PPTX、XLSX、TXT、MD、CSV"
private val extensions = setOf("pdf", "docx", "ppt", "pptx", "xlsx", "txt", "md", "csv")

// Some file managers label Office documents as generic binary files.
// Keep the picker unfiltered and validate the selected filename before reading bytes.
private fun documentIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT)
    .addCategory(Intent.CATEGORY_OPENABLE)
    .setType("*/*")

private fun documentName(resolver: ContentResolver, uri: Uri): String {
    val display = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: throw IllegalArgumentException()
    var name = display.trim()
    if ('.' !in name) {
        val mime = resolver.getType(uri)?.lowercase()?.substringBefore(';')
        val suffix = mime?.let { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        if (suffix != null && suffix in extensions) name += ".$suffix"
    }
    require(name.length in 1..220 && name.substringBeforeLast('.').isNotBlank())
    require(name.substringAfterLast('.', "").lowercase() in extensions) {
        "暂不支持此文件类型。可导入 $supported。"
    }
    return name
}

private val states = mapOf("queued" to "排队中", "parsing" to "解析中", "indexing" to "建立索引中",
    "ready" to "可用", "failed" to "失败")

private fun JSONObject.ref() = JSONObject().put("id", getString("id")).put("version", getInt("version"))
private fun JSONObject.locator(): String {
    if (isNull("page")) return "第 ${getInt("paragraph")} 段"
    val unit = when (optString("name").substringAfterLast('.').lowercase()) {
        "ppt", "pptx" -> "张幻灯片"
        "xlsx" -> "个工作表"
        else -> "页"
    }
    return "第 ${getInt("page")} $unit"
}

@Composable
fun LibraryPage(user: Account, goal: String, startUpload: Boolean = false, openMap: (JSONObject) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var files by remember { mutableStateOf(emptyList<JSONObject>()) }
    var selection by remember { mutableStateOf(emptySet<String>()) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var original by remember { mutableStateOf<JSONObject?>(null) }
    var replacing by remember { mutableStateOf<JSONObject?>(null) }
    var deleting by remember { mutableStateOf<JSONObject?>(null) }
    var progress by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<JSONObject?>(null) }
    var application by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var fileLabel by remember { mutableStateOf("") }
    val idle = progress.isBlank() && !picking && pendingUri==null
    fun fetch(path: String, body: JSONObject? = null) = request(user.host, path, user.token,
        body?.toString(), if (body != null) UUID.randomUUID().toString() else null)
    fun runTask(label: String, work: suspend () -> Unit) {
        if (progress.isNotEmpty()) return
        focus.clearFocus()
        progress = label
        error = ""
        scope.launch {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                result = null
                original = null
                error = when (e) {
                    is IllegalArgumentException -> e.message?.takeIf { it.startsWith("暂不支持") }
                        ?: "请选择 10 MB 以内的非空文件，文件名不超过 220 个字符。"
                    is ApiError -> when (e.status) {
                        401 -> "登录已过期，请重新登录。"
                        429 -> "已达 24 小时命题额度，请先练习库存题。"
                        else -> "资料已变化或格式不支持，请刷新。"
                    }
                    else -> "无法读取文件或连接后端，请刷新重试。"
                }
            } finally { progress = "" }
        }
    }
    suspend fun refresh() {
        val next = withContext(Dispatchers.IO) { fetch("sources").getJSONArray("items").rows().filter { it.optString("goal_id")==goal } }
        val available = next.map { it.ref().toString() }.toSet()
        if (!available.containsAll(selection)) {
            result = null
            original = null
        }
        selection = selection.intersect(available)
        files = next
    }
    fun change(action: String, source: JSONObject?, uri: Uri? = null) {
        runTask(if (uri == null) "正在更新" else "上传中") {
            val response = withContext(Dispatchers.IO) {
                val body = (source?.ref() ?: JSONObject()).put("action", action).put("goal_id", goal)
                if (uri != null) {
                    val resolver = context.contentResolver
                    val name = documentName(resolver, uri)
                    val out = ByteArrayOutputStream()
                    requireNotNull(resolver.openInputStream(uri)).use { input ->
                        val buf = ByteArray(16384)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            require(out.size() + n <= 10485760)
                            out.write(buf, 0, n)
                        }
                    }
                    require(out.size() > 0)
                    body.put("name", name).put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                }
                fetch("sources", body)
            }
            if (source != null && action in listOf("delete","replace")) clearMaps(context,user,source.getString("id"))
            original = null
            result = null
            if (action != "delete") selection = setOf(response.ref().toString())
            refresh()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        val uri = answer.data?.data?.takeIf { answer.resultCode == Activity.RESULT_OK }
        picking=false
        if(uri==null) replacing=null
        else runTask("正在读取文件信息") {
            fileLabel=withContext(Dispatchers.IO) {
                val resolver=context.contentResolver
                val size=resolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use {
                    if(it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
                }
                require(size==null || size in 1..10485760)
                documentName(resolver,uri)+" · "+(size?.let{"$it 字节"} ?: "文件管理器未提供大小")
            }
            pendingUri=uri
        }
    }
    fun pick(old:JSONObject?) {
        if(picking || !idle) return
        picking=true
        replacing=old
        error=""
        try { picker.launch(documentIntent()) }
        catch(e:android.content.ActivityNotFoundException) { picking=false;error="未找到可用的文件管理器" }
    }
    pendingUri?.let { uri ->
        fun cancel() { pendingUri=null;replacing=null }
        AlertDialog(onDismissRequest=::cancel,title={Text(if(replacing==null)"确认导入资料？" else "确认替换资料？")},
            text={Text(fileLabel)},dismissButton={TextButton(::cancel){Text("取消")}},
            confirmButton={TextButton({
                val old=replacing
                cancel()
                change(if(old==null)"upload" else "replace",old,uri)
            }){Text("确认上传")}})
    }
    var launched by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(user.id, goal) {
        runTask("读取资料") { refresh() }
    }
    LaunchedEffect(startUpload, idle, files, error) {
        if (startUpload && idle && !launched && error.isBlank()) {
            launched = true
            pick(null)
        }
    }
    val pending = files.any { it.getString("state") !in listOf("ready","failed") }
    LaunchedEffect(pending) {
        while (pending) {
            delay(1300)
            if (!picking && pendingUri==null && progress.isBlank() && error.isBlank()) {
                try { refresh() } catch (e: java.io.IOException) { error = "加载失败，请刷新。" }
            }
        }
    }
    Heading("私人资料库")
    if (submitted) Text("命题已提交，请返回今日查看材料测验。", color = Pine)
    target?.let { hit ->
        AlertDialog(onDismissRequest = { target = null }, title = { Text("从这段原文命题") },
            text = { Column {
                Text(hit.getString("body").take(110))
                Text("默认考查细节，基础难度。发布前需电脑端审核。")
                Row(Modifier.fillMaxWidth().toggleable(application, role = Role.Checkbox) { application = it }) {
                    Checkbox(application, null)
                    Text("考查应用")
                }
                Row(Modifier.fillMaxWidth().toggleable(advanced, role = Role.Checkbox) { advanced = it }) {
                    Checkbox(advanced, null)
                    Text("进阶难度")
                }
            } },
            confirmButton = { TextButton({
                target = null
                runTask("提交中") {
                    val body = JSONObject().put("source_id", hit.getString("source_id"))
                        .put("version", hit.getInt("version")).put("position", hit.getInt("position"))
                        .put("skill", if (application) "application" else "detail")
                        .put("difficulty", if (advanced) "advanced" else "basic")
                    withContext(Dispatchers.IO) { fetch("quiz-jobs", body) }
                    submitted = true
                }
            }) { Text("提交命题") } },
            dismissButton = { TextButton({ target = null }) { Text("取消") } })
    }
    Text("仅本人可见 · 每份最多 10 MB\n$supported\n文本文件请用 UTF-8，图片课件需先转文字。", color = Muted)
    if (picking || progress.isNotEmpty()) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(if(picking)"正在打开文件选择器…" else progress) }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    val page = original
    if (page != null) {
        TextButton({ original = null }) { Text("返回检索结果") }
        val hit = page.getJSONObject("hit")
        Heading(hit.getString("name") + " · " + hit.locator())
        Text("原文摘录 · " + hit.getString("chapter"), color = Pine)
        Button({ target = hit }, enabled = idle && hit.getString("body").length >= 8) { Text("用此段生成测验") }
        page.getJSONArray("lines").rows().sortedByDescending { it.getInt("position") == hit.getInt("position") }.forEach {
            val active = it.getInt("position") == hit.getInt("position")
            if (active) Panel { Text("引用段落", color = Pine); Text(it.getString("body")) }
            else Text(it.getString("body"), color = Muted)
        }
        return
    }
    Row {
        Button({ pick(null) }, enabled = idle) { Text("导入资料") }
        TextButton({ runTask("刷新中") { refresh() } }, enabled = idle) { Text("刷新列表") }
    }
    if (files.isEmpty() && idle) Text("从文件中选择一份讲义，建好索引后即可提问。")
    files.forEach { source ->
        val state = source.getString("state")
        val ref = source.ref().toString()
        Panel {
            Row {
                Checkbox(ref in selection, { checked ->
                    selection = if (checked) selection + ref else selection - ref
                    result = null
                }, enabled = idle && state == "ready")
                Text(source.getString("name") + " · v" + source.getInt("version") + " · " + states[state])
            }
            if (state == "failed") Text(source.getString("error"))
            Row {
                if (state == "ready") TextButton({ openMap(source) }, enabled = idle, modifier = Modifier.weight(1f)) {
                    Text("思维导图 · " + source.getString("name"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (state == "failed") TextButton({ change("retry", source) }, enabled = idle) { Text("重试解析") }
                TextButton({ pick(source) }, enabled = idle) { Text("替换") }
                TextButton({ deleting = source }, enabled = idle) { Text("删除") }
            }
        }
    }
    deleting?.let { file ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除 " + file.getString("name") + "？") },
            text = { Text("应用内原文和索引将移除，相关题目暂停。应用宝等外部文件传输服务仍可能保留副本，请到对应服务单独删除。") },
            confirmButton = { TextButton({ deleting = null; change("delete", file) }) { Text("确认删除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
    }
    val chosen = files.filter { it.ref().toString() in selection && it.getString("state") == "ready" }
    OutlinedTextField(query, { query = it.take(400); result = null }, label = { Text("向资料提问") },
        enabled = idle, modifier = Modifier.fillMaxWidth())
    Button({
        runTask("检索原文中") {
            val body = JSONObject().put("sources", JSONArray(chosen.map { it.ref() })).put("question", query)
            result = withContext(Dispatchers.IO) { fetch("sources/search", body) }
        }
    }, enabled = idle && query.isNotBlank() && chosen.size in 1..20) { Text("检索已选资料 · ${chosen.size} 份") }
    result?.let { answer ->
        Text("查找范围  " + answer.getJSONArray("scope").rows().joinToString { it.getString("name") + " v" + it.getInt("version") })
        Panel { Heading("原文依据"); Text(answer.getString("answer")) }
        answer.getJSONArray("hits").rows().forEachIndexed { i, hit ->
            Panel {
                Text(hit.getString("body"))
                TextButton({
                    runTask("定位中") {
                        val path = "sources/${hit.getString("source_id")}/${hit.getInt("version")}/${hit.getInt("position")}"
                        original = withContext(Dispatchers.IO) { fetch(path).put("hit", hit) }
                    }
                }, enabled = idle) { Text("查看引用 ${i+1} · " + hit.getString("name") + " · " + hit.locator()) }
            }
        }
    }
}
