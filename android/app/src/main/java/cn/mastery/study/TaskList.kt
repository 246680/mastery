package cn.mastery.study

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal fun JSONObject.title()=getJSONObject("profile").getString("goal")

internal fun similarCourse(text:String, current:JSONObject?, courses:List<JSONObject>):JSONObject? {
    fun topics(c:JSONObject?)=c?.optJSONArray("modules")?.rows().orEmpty().map { it.optString("title") }.toSet()
    val subjects=topics(current)
    val inputs=listOf(text,current?.title().orEmpty(),current?.optJSONObject("profile")?.optString("request").orEmpty())
    return courses.firstOrNull { other ->
        other.optString("id")!=current?.optString("id") && other.optString("stage")!="done" &&
            (inputs.any { similarGoal(it,other.title()) || similarGoal(it,other.getJSONObject("profile").optString("request")) } ||
             subjects.size>=3 && subjects.intersect(topics(other)).size>=subjects.size*0.8)
    }
}

@Composable
internal fun TaskList(active:List<JSONObject>, drafts:List<JSONObject>, shelved:List<JSONObject>,
                      starter:String,enabled:Boolean,tab:Int,change:(Int)->Unit,open:(String?)->Unit,manage:(JSONObject)->Unit) {
    SegmentBar(listOf("课程", "草稿 " + drafts.size, "已收纳"), tab, change)
    fun parent(row:JSONObject)=active.find{it.optString("id")==row.optString("merged_into")}
    @Composable fun entry(row:JSONObject,subtitle:String,canOpen:Boolean=true) {
        Panel {
            Text(row.title())
            Text(subtitle,color=Muted)
            if(row.optString("folder")=="merged") {
                var expanded by remember(row.optString("id")) { mutableStateOf(false) }
                TextButton({expanded=!expanded}){Text(if(expanded)"收起内容" else "查看合并内容")}
                if(expanded) {
                    Text(row.getJSONObject("profile").optString("request",row.title()))
                    row.optJSONArray("modules")?.rows()?.forEachIndexed { i,step ->
                        Text((if(i<row.optInt("index"))"已完成 · " else "")+step.optString("title"))
                    }
                    row.optJSONArray("sources")?.rows()?.forEach { Text("资料 · "+it.optString("name")) }
                    row.optJSONArray("messages")?.rows()?.filter{it.optString("action")=="notes"}?.forEach { Text(it.optString("input")) }
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                if(canOpen) TextButton({open(row.getString("id"))}){Text("打开")}
                TextButton({manage(row)},enabled=enabled){Text(if(canOpen)"管理" else "恢复")}
            }
        }
    }
    when (tab) {
        0 -> {
            active.forEach { row ->
                val total = row.optJSONArray("modules")?.length() ?: 0
                val done = row.optInt("index")
                StudyRow(row.title(), row.phase() + " · " + done + " / " + total + " 个模块", R.drawable.ui_book,
                    done.toFloat() / total.coerceAtLeast(1)) { open(row.getString("id")) }
                similarCourse("",row,active)?.let { match ->
                    TextButton({manage(row)},enabled=enabled) { Text("与「"+match.title()+"」相似，可合并") }
                }
            }
            StudyRow("英语学习 · 基础练习", "单词闪卡、实战与七日复测", R.drawable.ui_layers_intersect) { open(starter) }
            if (active.isEmpty()) EmptyPanel("创建自己的课程", "点右上角「新建课程」，输入目标或选用已有资料。")
        }
        1 -> {
            if (drafts.isEmpty()) EmptyPanel("暂无草稿", "未确认学习地图的课程会保留在这里。")
            drafts.forEach { entry(it,it.phase()) }
        }
        else -> {
            if (shelved.isEmpty()) EmptyPanel("暂无收纳内容", "已合并、已归档和移到回收站的课程可在这里恢复。")
            shelved.forEach { row ->
                val status = parent(row)?.let { "已合并到「" + it.title() + "」" }
                    ?: if (row.optString("folder") == "trash") "回收站" else "已归档"
                entry(row,status,false)
            }
        }
    }
}

@Composable
internal fun ManageTask(row:JSONObject,active:List<JSONObject>,hasChildren:Boolean,
                        close:()->Unit,submit:(String,String)->Unit) {
    val draft=!row.optBoolean("confirmed")
    val match=similarCourse("",row,active)
    val restore=row.optString("folder","open")!="open"
    var action by remember { mutableStateOf(if(restore)"restore" else "") }
    val remove=if(draft)"放弃草稿" else "删除任务"
    AlertDialog(onDismissRequest=close,title={Text(row.title())},text={
        Column {
            when {
                hasChildren -> Text("请先在任务列表恢复已合并的子任务，再整理主任务。")
                action=="restore" -> Text("恢复到原列表并保留学习进度？")
                action=="merge" -> Text("合并到「"+match?.title()+"」？保留原对话、进度和资料，可在任务列表恢复后单独继续。")
                action.isNotEmpty() -> Text("确认"+(if(action=="archive")"归档" else remove)+"？可在任务列表底部恢复。")
                else -> {
                    if(match!=null) TextButton({action="merge"}){Text("合并到「"+match.title()+"」")}
                    if(!draft) TextButton({action="archive"}){Text("归档任务")}
                    TextButton({action="delete"}){Text(remove,color=MaterialTheme.colorScheme.error)}
                }
            }
        }
    },confirmButton={if(action.isNotEmpty()) TextButton({submit(action,if(action=="merge")match!!.getString("id") else "")}){Text("确认")}},
        dismissButton={TextButton(close){Text("取消")}})
}
