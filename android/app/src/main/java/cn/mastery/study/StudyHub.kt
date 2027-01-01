package cn.mastery.study

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

internal data class StudyLink(
    val title: String, val detail: String, val goal: String, val screen: Screen,
    val urgency: Int, val icon: Int = R.drawable.ui_book
)

internal fun JSONObject.pointQueue(): List<JSONObject> {
    val points = optJSONArray("points")?.rows().orEmpty().associateBy { it.getString("id") }
    val ids = optJSONArray("agenda")
    val pending = optJSONObject("lesson")?.optString("point")
    return (listOfNotNull(pending) + List(ids?.length() ?: 0) { ids!!.getString(it) })
        .distinct().mapNotNull(points::get)
}

internal fun studyLinks(data: JSONObject, courses: List<JSONObject>, english: String, review: Boolean): List<StudyLink> {
    val memories = data.optJSONArray("memory")?.rows().orEmpty().filter { it.optBoolean("due") }
        .groupingBy { it.textOrNull("goal_id") ?: english }.eachCount()
    val decks = data.optJSONObject("word_decks")
    return buildList {
        for (course in courses) {
            val id = course.getString("id")
            val title = course.title()
            val lesson = course.optJSONObject("lesson")
            val point = course.pointQueue().firstOrNull()
            if (point != null && (lesson != null || course.optInt("remaining_minutes") > 0)) {
                val seen = point.optInt("attempts") > 0
                val action = when {
                    lesson != null -> "继续专项"
                    point.optString("status") == "需补强" -> "薄弱补练"
                    seen -> "到期复测"
                    else -> "今日专项"
                }
                if (!review || seen) add(StudyLink(point.getString("title"), title + " · " + action,
                    id, Screen.Practice, if (lesson != null) 0 else if (seen) 1 else 3, R.drawable.ui_clipboard_check))
            } else if (!review && course.optString("stage") != "done") {
                add(StudyLink(title, "继续主线 · " + course.phase(), id, Screen.Chat, 4))
            }
        }
        for (id in courses.map { it.getString("id") } + english) {
            val title = courses.find { it.getString("id") == id }?.title() ?: "英语学习"
            val n = memories[id] ?: 0
            if (n > 0) add(StudyLink("记忆卡 · " + n + " 张到期", title, id, Screen.Due, 2, R.drawable.ui_repeat))
            val deck = decks?.optJSONObject(id) ?: continue
            val due = deck.optInt("due")
            val fresh = deck.optInt("fresh")
            if (due > 0 || (!review && fresh > 0)) {
                add(StudyLink("单词闪卡", title + if (due > 0) " · 到期 " + due + " 词" else " · 新词 " + fresh + " 个",
                    id, Screen.Words, if (due > 0) 2 else 5, R.drawable.ui_layers_intersect))
            }
        }
        if (data.optJSONObject("week")?.optJSONObject("next") != null)
            add(StudyLink("七日复测", "英语学习", english, Screen.Week, 1, R.drawable.ui_clock))
        if (data.optBoolean("reviewing") || data.optJSONArray("due")?.length()?.let { it > 0 } == true)
            add(StudyLink("英语基础复测", "查看复测安排", english, Screen.Home, 2, R.drawable.ui_repeat))
    }.sortedBy { it.urgency }
}

@Composable
private fun FocusCard(badge: String, title: String, detail: String, action: String,
                      enabled: Boolean, open: () -> Unit) {
    Surface(shape = Round, color = Ink) {
        Column(Modifier.fillMaxWidth().rings().padding(Gutter), verticalArrangement = Arrangement.spacedBy(Gap)) {
            Badge(badge, true, R.drawable.ui_clock)
            Text(title, color = Mist, style = MaterialTheme.typography.headlineSmall,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(detail, color = Silver, style = MaterialTheme.typography.bodyMedium)
            PrimaryAction(action, enabled, click = open)
        }
    }
}

@Composable
internal fun TodayHub(data: JSONObject, courses: List<JSONObject>, english: String,
                      enabled: Boolean, open: (Screen, String) -> Unit, create: () -> Unit,
                      upload: () -> Unit, assistant: () -> Unit) {
    val queue = studyLinks(data, courses, english, false)
    val first = queue.firstOrNull()
    val week = data.optJSONObject("activity")?.optJSONArray("week")?.rows().orEmpty()
    val events = week.lastOrNull()?.optInt("count") ?: 0
    if (first != null) {
        FocusCard(if (first.urgency < 3) "优先学习" else "接下来", first.title, first.detail,
            if (first.urgency == 0 || first.screen == Screen.Chat) "继续学习" else "开始学习",
            enabled) { open(first.screen, first.goal) }
    } else if (courses.isEmpty()) {
        FocusCard("从目标开始", "今天想学什么？", "输入目标或选一份讲义，生成你的第一张学习地图。", "新建课程", enabled, create)
    } else {
        FocusCard("今日进度", "当前没有到期练习", "可以查看课程地图，或回顾已完成的内容。", "查看课程", true) { open(Screen.Tasks, "") }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        @Composable fun RowScope.quick(id: Int, label: String, click: () -> Unit) {
            Column(Modifier.weight(1f).clickable(onClick = click).padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Box(Modifier.size(44.dp).background(Tint, Control), contentAlignment = Alignment.Center) { Glyph(id, Pine) }
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        quick(R.drawable.ui_plus, "新建任务", create)
        quick(R.drawable.ui_upload, "上传资料", upload)
        quick(R.drawable.ui_repeat, "去复习") { open(Screen.Review, "") }
        quick(R.drawable.ui_message, "问 AI", assistant)
    }
    if (queue.size > 1) {
        SectionTitle("今日待办", "全部课程") { open(Screen.Tasks, "") }
        queue.drop(1).forEach { item ->
            StudyRow(item.title, item.detail, item.icon) { open(item.screen, item.goal) }
        }
    }
    if (courses.isEmpty() || queue.isEmpty()) {
        StudyRow("英语学习", "基础练习 · 单词闪卡", R.drawable.ui_book) { open(Screen.Course, english) }
    }
    if (week.isNotEmpty()) {
        SectionTitle("近七天", "学习记录") { open(Screen.Profile, "") }
        Panel {
            Text("今天已有 " + events + " 条学习记录", style = MaterialTheme.typography.titleMedium)
            WeekChart(week)
        }
    }
}

@Composable
internal fun ReviewHub(data: JSONObject, courses: List<JSONObject>, english: String, enabled: Boolean,
                       open: (Screen, String) -> Unit) {
    val queue = studyLinks(data, courses, english, true)
    val first = queue.firstOrNull()
    val groups = data.optJSONArray("memory")?.rows().orEmpty().groupBy { it.textOrNull("goal_id") ?: english }
    if (first == null) EmptyPanel("暂无到期复习", "答错的知识点、记忆卡和单词会按各自的复习时间出现在这里。")
    else {
        FocusCard("优先复习", first.title, first.detail, "开始复习", enabled) { open(first.screen, first.goal) }
        if (queue.size > 1) SectionTitle("接下来")
        queue.drop(1).forEach { row ->
            StudyRow(row.title, row.detail, row.icon) { open(row.screen, row.goal) }
        }
    }
    SectionTitle("复习资料")
    var tab by rememberSaveable { mutableIntStateOf(0) }
    SegmentBar(listOf("错题本", "单词", "知识点"), tab) { tab = it }
    val ids = courses.associate { it.getString("id") to it.title() } + (english to "英语学习")
    when (tab) {
        0 -> {
            ids.forEach { (id, title) ->
                val cards = groups[id].orEmpty()
                if (cards.isNotEmpty()) StudyRow(title, "记忆卡 · " + cards.size + " 张", R.drawable.ui_note) {
                    open(Screen.Memory, id)
                }
            }
            StudyRow("基础练习错因卡", "英语学习 · 查看历史错因", R.drawable.ui_clipboard_check) { open(Screen.Cards, english) }
        }
        1 -> ids.forEach { (id, title) ->
            val deck = data.optJSONObject("word_decks")?.optJSONObject(id)
            if (deck != null || id == english) StudyRow(title, "单词闪卡", R.drawable.ui_book) { open(Screen.Words, id) }
        }
        else -> {
            val studied = courses.filter { it.optJSONArray("points")?.length()?.let { n -> n > 0 } == true }
            if (studied.isEmpty()) EmptyPanel("还没有知识点", "确认课程地图后，知识点会显示在这里。")
            studied.forEach { course ->
                val points = course.getJSONArray("points").rows()
                val weak = points.filter { it.optString("status") == "需补强" }
                val detail = if (weak.isEmpty()) "已掌握 " + points.count { it.optString("status") == "已掌握" } + " / " + points.size
                    else "需补强 · " + weak.joinToString("、") { it.optString("title") }
                StudyRow(course.title(), detail, R.drawable.ui_map) { open(Screen.Course, course.getString("id")) }
            }
        }
    }
}
