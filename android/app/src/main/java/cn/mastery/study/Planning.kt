package cn.mastery.study

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun SourcePicker(user: Account, goal:String?, selected: List<JSONObject>, pick:(List<JSONObject>)->Unit, upload:()->Unit, close:()->Unit) {
    var files by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(selected.map { it.getString("id") to it.getInt("version") }.toSet()) }
    LaunchedEffect(user.id){
        try {
            files=withContext(Dispatchers.IO){
                request(user.host,"sources",user.token).getJSONArray("items").rows()
                    .sortedByDescending{it.getString("goal_id")==goal}
            }
        } catch(e:java.io.IOException){error=true}
    }
    val valid=files.orEmpty().filter{it.getString("state")=="ready" && (it.getString("id") to it.getInt("version")) in checked}
    AlertDialog(onDismissRequest=close,containerColor=Color.White,title={Heading("选择规划资料")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("勾选文件的摘录和对话将发送给模型，短资料可能包含全文。最多 5 份，请隐去敏感信息。",color=Muted)
                if(error) Text("资料库暂时无法连接，请稍后重试。")
                else if(files==null) LinearProgressIndicator()
                else if(files!!.isEmpty()) Text("还没有资料，先导入一份讲义。")
                files.orEmpty().forEach { row ->
                    val ref=row.getString("id") to row.getInt("version")
                    val active=ref in checked
                    val ready=row.getString("state")=="ready"
                    val can=ready && (active || valid.size<5)
                    Row(Modifier.fillMaxWidth().clickable(enabled=can){checked=if(active)checked-ref else checked+ref},verticalAlignment=Alignment.CenterVertically){
                        Checkbox(active && ready,null,enabled=can)
                        Column(Modifier.padding(10.dp)){
                            Text(row.getString("name"),fontWeight=FontWeight.SemiBold)
                            Text((if(row.getString("goal_id")==goal)"当前任务" else "我的其他空间")+" · v"+ref.second+
                                if(ready)"" else if(row.getString("state")=="failed")" · 解析失败" else " · 索引中",color=Muted,fontSize=12.sp)
                        }
                    }
                }
                if(files!=null && valid.size<checked.size)Text("部分资料已失效，请重新勾选或清空。",color=Pine)
                TextButton(upload){Glyph(R.drawable.ui_upload,Pine); Text(" 导入新资料")}
            }
        },
        confirmButton={Button({pick(valid)},enabled=files!=null){Text("使用 ${valid.size} 份")}},
        dismissButton={TextButton(close){Text("取消")}})
}

@Composable
internal fun BlueprintView(user:Account, course: JSONObject) {
    val plan=course.optJSONObject("blueprint") ?: return
    val scope=rememberCoroutineScope()
    var quote by remember { mutableStateOf<String?>(null) }
    var lookup by remember { mutableStateOf<Job?>(null) }
    if(quote!=null) AlertDialog(onDismissRequest={quote=null},containerColor=Color.White,title={Heading("规划依据")},
        text={Text(quote.orEmpty(),Modifier.verticalScroll(rememberScrollState()))},confirmButton={TextButton({quote=null}){Text("关闭")}})
    var expanded by remember(course.optInt("version")) { mutableStateOf(false) }
    Surface(shape=Tile,color=Stone,onClick={expanded=!expanded}){
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("任务规划",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                Text(if(expanded)"收起" else "查看六项要素  ↓",color=Pine,fontSize=14.sp)
            }
            if(expanded) Text("目标与达标标准",color=Pine,fontWeight=FontWeight.Bold)
            Text(plan.getString("outcome"),lineHeight=22.sp,fontSize=15.sp,maxLines=if(expanded)Int.MAX_VALUE else 3,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if(expanded){
                listOf("scope" to "内容范围","schedule" to "时间安排","milestones" to "阶段节点","daily" to "每日任务",
                    "methods" to "动作与方法","resources" to "资源与工具","prerequisites" to "前置条件").forEach{(key,label)->
                    Text(label,color=Pine,fontWeight=FontWeight.Bold)
                    Text(plan.getString(key),lineHeight=22.sp,fontSize=15.sp)
                }
                course.optJSONArray("suggestions")?.let { items ->
                    if(items.length()>0) Text("AI 建议 · 未纳入验收条件",color=Pine,fontWeight=FontWeight.Bold)
                    repeat(items.length()) { Text(items.getString(it)) }
                }
                val refs=course.optJSONArray("references")?.rows().orEmpty()
                if(refs.isNotEmpty())Text("规划依据",fontWeight=FontWeight.Bold)
                refs.distinctBy { r ->
                    Triple(r.optString("source_id"),r.getInt("version"),
                        if(r.isNull("page")) "p"+r.getInt("paragraph") else "s"+r.getInt("page"))
                }.forEach { r ->
                    val loc=if(r.isNull("page"))"第 ${r.getInt("paragraph")} 段" else "第 ${r.getInt("page")} 页"
                    val id=r.optString("source_id")
                    Text("${r.getString("name")} · v${r.getInt("version")} · $loc · ${r.getString("chapter")}",
                        modifier=Modifier.clickable(enabled=id.isNotBlank()){
                            lookup?.cancel()
                            lookup=scope.launch {
                                quote="正在定位原文…"
                                val found=try {
                                    withContext(Dispatchers.IO) {
                                        val path="sources/$id/${r.getInt("version")}/${r.getInt("position")}"
                                        request(user.host,path,user.token).getJSONArray("lines").rows()
                                            .takeIf { lines -> lines.any { it.getInt("position")==r.getInt("position") } }
                                            ?.joinToString("\n") { it.getString("body") }
                                    }
                                } catch(e:java.io.IOException) {null}
                                if(isActive && quote!=null)quote=found?:"原文无法读取，请检查连接或资料版本。"
                            }
                        }.padding(vertical=6.dp),fontSize=13.sp,color=if(id.isBlank()) Muted else Pine)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolSheet(close:()->Unit, choose:(String)->Unit) {
    ModalBottomSheet(onDismissRequest=close,containerColor=Color.White,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.padding(horizontal=20.dp).verticalScroll(rememberScrollState())){
            Heading("选一个工具")
            Spacer(Modifier.height(12.dp))
            listOf(Triple("照片",R.drawable.ui_paperclip,"拍照、选图或查看课程照片"),
                Triple("导图",R.drawable.ui_map,"用资料梳理知识脉络"),
                Triple("闪卡",R.drawable.ui_layers_intersect,"回忆错题，安排复习"),
                Triple("测验",R.drawable.ui_clipboard_check,"练习已发布的材料题"),
                Triple("学习总结",R.drawable.ui_note,"回顾进展和薄弱点"),
                Triple("导入",R.drawable.ui_upload,"打开私人资料库"),
                Triple("分析错题笔记",R.drawable.ui_files,"粘贴笔记，归纳错因")).forEachIndexed { i,(label,icon,sub)->
                HorizontalDivider(color=Stone)
                Row(Modifier.fillMaxWidth().clickable{choose(label)}.padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
                    Box(Modifier.size(42.dp).background(listOf(Tint,Color(0xFFE6F4F1),Color(0xFFE3EFF8),Stone)[i%4],RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center){
                        Glyph(icon,listOf(Pine,Color(0xFF0F766E),Color(0xFF0369A1),Ink)[i%4])
                    }
                    Column(Modifier.weight(1f)){Text(label,fontWeight=FontWeight.Bold);Text(sub,color=Muted,fontSize=13.sp)}
                    Glyph(R.drawable.ui_arrow_right,Muted,16)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
