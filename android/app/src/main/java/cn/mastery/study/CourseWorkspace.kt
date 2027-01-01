package cn.mastery.study

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal val draftSaver = mapSaver(
    save = { state: androidx.compose.runtime.snapshots.SnapshotStateMap<String, String> -> state.toMap() },
    restore = { values -> mutableStateMapOf<String,String>().apply {
        values.forEach { (key, value) -> put(key, value as String) }
    } }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CoursePicker(rows: List<JSONObject>, english: String, action: Screen, close: () -> Unit, select: (String?) -> Unit) {
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Gutter, vertical = Gap),
            verticalArrangement = Arrangement.spacedBy(Gap)) {
            Heading(if (action == Screen.Upload) "上传到哪门课程？" else "选择提问的课程")
            rows.forEach { row ->
                StudyRow(row.title(), row.phase(), R.drawable.ui_book) { select(row.getString("id")) }
            }
            if (action == Screen.Upload) StudyRow("英语学习", "基础练习资料", R.drawable.ui_files) { select(english) }
            OutlinedButton({ select(null) }, modifier = Modifier.fillMaxWidth(), shape = Control) { Text("新建课程") }
        }
    }
}

@Composable
internal fun CourseWorkspace(user: Account, goalId: String, course: JSONObject?, english: Boolean, ready: Int, total: Int,
    supported: Boolean, enabled: Boolean, busy: Boolean, notice: String, deck: JSONObject?, notes: List<JSONObject>,
    up: () -> Unit, reload: () -> Unit, manage: () -> Unit, chat: () -> Unit,
    turn: (String, String, Int) -> Unit, tool: (Screen) -> Unit, map: (JSONObject) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val state = rememberSaveableStateHolder()
    val labels = if (english) listOf("概览", "资料") else listOf("概览", "地图", "资料", "笔记")
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 58.dp)) {
            IconButton(up) { Glyph(R.drawable.ui_arrow_left, label = "返回") }
            Text(course?.title() ?: "英语学习", Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            if (!english) {
                IconButton(chat) { Glyph(R.drawable.ui_message, label = "学习助手") }
                TextButton(manage, enabled = enabled) { Text("管理") }
            }
        }
        SegmentBar(labels, tab) { tab = it }
        StudyNotice(notice, busy, reload)
        state.SaveableStateProvider(tab) {
            if (tab == 1 && !english && course != null && course.optJSONArray("modules")?.length() != 0) {
                Outline(user, course, false, enabled, turn)
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Gap),
                verticalArrangement = Arrangement.spacedBy(Gap)) {
                when (labels[tab]) {
                    "概览" -> GoalOverview(user.id, course, english, ready, total, supported,
                        enabled, chat, { tab = 1 }, deck) { if (it == Screen.Library) tab = labels.indexOf("资料") else tool(it) }
                    "资料" -> LibraryPage(user, goalId, openMap = map)
                    "笔记" -> {
                        var draft by rememberSaveable { mutableStateOf("") }
                        LaunchedEffect(notes.size) {
                            if (notes.firstOrNull()?.optString("input") == draft.trim()) draft = ""
                        }
                        OutlinedTextField(draft, { draft = it.take(2500) }, label = { Text("记录错因或解题思路") },
                            modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8, enabled = !busy)
                        PrimaryAction("保存并请 AI 整理", enabled && draft.isNotBlank()) { turn("notes", draft.trim(), 0) }
                        val latest = course?.optJSONArray("messages")?.rows()?.lastOrNull()
                        if (latest?.optString("action") == "notes") Panel { AssistantReply(latest.getString("reply")) }
                        if (notes.isEmpty()) EmptyPanel("还没有笔记", "在这里记录的内容可以在学习页搜索。")
                        notes.forEach { note -> Panel { ExerciseMath(note.getString("input")) } }
                    }
                    else -> EmptyPanel("地图尚未生成", "请先完成课程规划。")
                }
            }
        }
    }
}

// Only render text, math and fenced code. Model output never becomes HTML.
@Composable
internal fun AssistantReply(text: String) {
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        text.split("```").forEachIndexed { index, block ->
            if (index % 2 == 1) {
                val code = block.substringAfter('\n',block).trimEnd()
                Surface(color = Ink, shape = Control) {
                    SelectionContainer {
                        Text(code, Modifier.horizontalScroll(rememberScrollState()).padding(Gap),
                            color = Mist, fontFamily = FontFamily.Monospace)
                    }
                }
            } else if (block.isNotBlank()) {
                block.trim().split("\n\n").forEach { part ->
                    if (part.startsWith("## ")) Text(part.removePrefix("## "), style = MaterialTheme.typography.titleMedium)
                    else ExerciseMath(part)
                }
            }
        }
    }
}
