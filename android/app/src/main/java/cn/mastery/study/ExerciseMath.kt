package cn.mastery.study

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import org.json.JSONObject

private val delimiters = Regex("""\$.+?\$|\\\(|\\\[""", RegexOption.DOT_MATCHES_ALL)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ExerciseMath(text: String, modifier: Modifier = Modifier) {
    if (!delimiters.containsMatchIn(text)) {
        Text(text, modifier)
        return
    }
    key(text) {
        var height by remember { mutableIntStateOf(0) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(5000)
            if (height == 0) failed = true
        }
        if (height == 0 || failed) Text(text, modifier)
        if (!failed) AndroidView(
            modifier = modifier.fillMaxWidth().height(height.coerceIn(1, 1200).dp)
                .semantics { if (height > 0) contentDescription = "数学公式 · " + text },
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(Color.WHITE)
                    settings.apply {
                        javaScriptEnabled = true
                        allowContentAccess = false
                        allowFileAccess = false
                        blockNetworkLoads = true
                        domStorageEnabled = false
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = true
                        override fun onPageFinished(view: WebView, url: String?) {
                            view.evaluateJavascript("window.showExercise(" + JSONObject.quote(text) + ")", null)
                        }
                        override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                            failed = true
                            return true
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onReceivedTitle(view: WebView, title: String?) {
                            if (title?.startsWith("math:") == true)
                                title.substringAfter(':').toIntOrNull()?.let { height = it + 4 }
                        }
                    }
                    val html = runCatching {
                        ctx.assets.open("math.html").bufferedReader().use { it.readText() }
                    }.getOrNull()
                    if (html == null) failed = true
                    else loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                }
            },
            onRelease = { it.destroy() }, update = {}
        )
    }
}
