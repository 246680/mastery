package cn.mastery.study

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private fun branch(title: String) = JSONObject().put("title", title).put("children", JSONArray())

fun outlineTree(name: String, nodes: List<JSONObject>): JSONObject {
    val root = branch(name)
    val groups = mutableMapOf<String,JSONObject>()
    nodes.forEachIndexed { i, item ->
        val group = groups.getOrPut(item.getString("chapter")) {
            branch(item.getString("chapter")).also { root.getJSONArray("children").put(it) }
        }
        val title = item.getString("title")
        group.getJSONArray("children").put(branch("${i+1} · " + title.take(65) + if(title.length>65) "…" else "").put("index", i))
    }
    return root
}

fun planTree(modules: List<JSONObject>): JSONObject {
    val tree = mutableListOf(branch("学习计划"))
    modules.forEachIndexed { i, module ->
        val extra = module.optJSONArray("extra_prerequisites")?.join("、").orEmpty()
        val title = "${i+1} · " + module.getString("title") + if(extra.isEmpty()) "" else "（另需 $extra）"
        val item = branch(title).put("index", i)
        tree[module.getInt("prerequisite")].getJSONArray("children").put(item)
        tree.add(item)
    }
    return tree.first()
}

// Keep every module visible at first fit, even when prerequisites form a long chain.
internal fun courseTree(goal: String, modules: List<JSONObject>, completed: Int): JSONObject {
    val root = branch(goal)
    modules.forEachIndexed { i, module ->
        val prefix = if (i < completed) "✓ " else ""
        val node = branch("$prefix${i+1} · " + module.getString("title"))
            .put("index", i).put("collapsed", true)
        node.getJSONArray("children").put(branch(module.getString("task")).put("index", i))
        root.getJSONArray("children").put(node)
    }
    return root
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun MapView(tree: JSONObject, select: (Int) -> Unit) {
    val raw = tree.toString()
    val latest by rememberUpdatedState(select)
    key(raw) {
        var browser by remember { mutableStateOf<WebView?>(null) }
        var status by remember { mutableStateOf("加载导图中") }
        var fallback by remember { mutableStateOf(false) }
        LaunchedEffect(raw) {
            delay(8000)
            if(status == "加载导图中") fallback = true
        }
        if (fallback) {
            Text("导图未能显示，请使用下方文本大纲。")
        } else {
            AndroidView(modifier = Modifier.fillMaxWidth().height(300.dp), factory = { context ->
                WebView(context).apply {
                    browser = this
                    settings.apply {
                        javaScriptEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        blockNetworkLoads = true
                        domStorageEnabled = false
                    }
                    webViewClient = object: WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            fallback = true
                            return true
                        }
                    }
                    webChromeClient = object: WebChromeClient() {
                        override fun onReceivedTitle(view: WebView, title: String?) {
                            if (title?.startsWith("map:") != true) return
                            when (val event = title.split(':')[1]) {
                                "ready" -> status = "导图就绪"
                                "fold" -> status = "分支已折叠"
                                "expand" -> status = "分支已展开"
                                else -> event.toIntOrNull()?.let(latest)
                            }
                        }
                    }
                    setOnTouchListener { v,e ->
                        v.parent.requestDisallowInterceptTouchEvent(e.actionMasked !in listOf(MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL))
                        false
                    }
                    val script = runCatching { context.assets.open("map.js").bufferedReader().use { it.readText() } }.getOrNull()
                    if(script == null) fallback = true
                    else {
                        val data = raw.replace("<","\\u003c").replace(">","\\u003e")
                        val html = """<!doctype html><meta charset="utf-8">
                          <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
                          <meta name="viewport" content="width=device-width,initial-scale=1">
                          <style>body{margin:0;background:#f5faf8}svg{width:100vw;height:100vh;display:block}span{color:#193d38}</style>
                          <svg width="100%" height="100%"></svg><script>$script
                          draw($data)</script>"""
                        loadDataWithBaseURL(null,html,"text/html","UTF-8",null)
                    }
                }
            }, onRelease = { it.destroy() }, update = {})
            Text("$status · 拖动或双指缩放，点圆点收放，点文字选中", color = Muted)
            Row {
                listOf("fold" to "折叠","expand" to "展开","zoom" to "放大","fit" to "居中").forEach { (cmd,label) ->
                    TextButton({ browser?.evaluateJavascript("control('$cmd')",null) }, enabled = status != "加载导图中") { Text(label) }
                }
            }
        }
    }
}
