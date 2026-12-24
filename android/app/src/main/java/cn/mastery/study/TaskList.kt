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
                      starter:String,enabled:Boolean,open:(String?)->Unit,manage:(JSONObject)->Unit) {
    Heading("全部任务")
    Button({open(null)},enabled=enabled,modifier=Modifier.fillMaxWidth()){Text("新建任务")}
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
    OutlinedButton({open(starter)},modifier=Modifier.fillMaxWidth()){Text("英语学习 · 基础练习")}
    active.forEach { row ->
        val match=similarCourse("",row,active)
        entry(row,if(match!=null)"与「"+match.title()+"」相似，可在管理中合并" else row.phase())
        shelved.filter{parent(it)==row}.forEach { entry(it,"已合并 · 恢复可单独继续",false) }
    }
    if(drafts.isNotEmpty()) Heading("规划草稿 · 未计入学习")
    drafts.forEach { entry(it,it.phase()) }
    val hidden=shelved.filter { parent(it)==null }
    if(hidden.isNotEmpty()) Heading("归档和回收站")
    hidden.forEach{entry(it,if(it.optString("folder")=="trash")"已删除" else "已归档",false)}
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
