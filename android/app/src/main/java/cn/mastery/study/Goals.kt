package cn.mastery.study

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import kotlinx.coroutines.launch

private fun JSONObject.goal() = getJSONObject("profile").getString("goal")
private fun JSONObject.steps() = getJSONArray("modules").rows()
private val stages = mapOf("interview" to "一起规划","clarify" to "明确目标","repair" to "基础补测","level" to "了解基础","time" to "安排时间","limits" to "确认限制","baseline" to "起点诊断",
    "map" to "确认地图","coach" to "情境思考","retell" to "独立复述","exam" to "逐题测验",
    "case" to "模拟实战","defend" to "应对变化","final" to "修订方案","done" to "完成学习")
internal fun JSONObject?.phase() = stages[this?.optString("stage")] ?: "制定计划"

@Composable
internal fun GoalList(query:String,change:(String)->Unit,courses:List<JSONObject>,englishId:String,
                      cards:List<JSONObject>,decks:JSONObject?,notes:List<JSONObject>,draftCount:Int,tasks:()->Unit,supported:Boolean,enabled:Boolean,open:(String?)->Unit) {
    val focus=LocalFocusManager.current
    var submitted by remember(query){mutableStateOf(false)}
    fun search(){focus.clearFocus();submitted=true}
    val details=mutableMapOf<String,List<String>>()
    val matches=(listOf(englishId)+courses.map{it.getString("id")}).distinct().filter { id ->
        val c=courses.find{it.getString("id")==id}
        if(query.isNotBlank()){
            val hits=buildList {
                val deck=decks?.optJSONObject(id)
                val words=deck?.optJSONArray("vocabulary")?.rows() ?: listOfNotNull(deck?.optJSONObject("card"))
                words.forEach { add("单词 · "+it.optString("word")+"  "+it.optString("meaning")) }
                cards.filter{it.textOrNull("goal_id")==id || id==englishId && it.textOrNull("goal_id")==null}.forEach{
                    add("记忆卡 · "+it.optString("front")+"\n"+it.optString("back"))
                }
                notes.filter{it.optString("goal_id")==id}.forEach{add("第 "+it.optInt("version")+" 轮笔记 · "+it.optString("input"))}
            }.filter{it.contains(query.trim(),true)}
            if(hits.isNotEmpty()) details[id]=hits
        }
        val texts=listOf(if(id==englishId)"英语学习 English" else "",c?.goal().orEmpty(),
            c?.optJSONObject("profile")?.optString("request").orEmpty(),
            c?.steps()?.joinToString { it.optString("title")+it.optString("task") }.orEmpty())
        id in details || texts.any{it.contains(query.trim(),true)}
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        OutlinedTextField(query,change,Modifier.weight(1f),singleLine=true,shape=Tile,placeholder={Text("搜索任务、卡片或笔记",color=Muted,fontSize=14.sp)},
            leadingIcon={Glyph(R.drawable.ui_search,Muted,18)},
            trailingIcon=if(query.isEmpty()) null else {{IconButton({change("")}){Glyph(R.drawable.ui_x,Muted,18,"清空")}}},
            colors=OutlinedTextFieldDefaults.colors(unfocusedContainerColor=Stone,unfocusedBorderColor=Color.Transparent),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={search()}))
        TextButton(::search){Text("搜索",fontWeight=FontWeight.Bold)}
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        Text(if(submitted)"搜索结果" else "知识库",Modifier.weight(1f),fontSize=20.sp,fontWeight=FontWeight.Bold)
        Text("${matches.size} 个空间",color=Muted,fontSize=13.sp)
    }
    if(matches.isEmpty()) Text("没有匹配的任务、卡片或笔记",color=Muted)
    if(query.isBlank() && draftCount>0) TextButton(tasks){Text("继续规划 · $draftCount 份草稿")}
    details.forEach { (id,hits) ->
        Panel {
            TextButton({open(id)}){Text(if(id==englishId)"英语学习" else courses.first{it.getString("id")==id}.goal())}
            hits.forEach{ hit ->
                var expanded by remember(query,id,hit){mutableStateOf(false)}
                Text(hit,Modifier.clickable {expanded=!expanded},maxLines=if(expanded)Int.MAX_VALUE else 2,overflow=TextOverflow.Ellipsis)
            }
        }
    }
    val grid=matches.map<String,String?>{it}.toMutableList().apply{if(query.isBlank())add(minOf(size,1),null)}
    grid.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(12.dp)){
            pair.forEach { id ->
                val c=courses.find{it.getString("id")==id}
                val english=id==englishId
                val new=id==null
                val total=c?.steps()?.size?:0
                val done=c?.optInt("index")?:0
                val progress=if(total==0)0 else done*100/total
                val title=when{english->"英语学习";new->"新建任务";else->c?.goal().orEmpty()}
                val subtitle=when{new->"先回答几个问题，再排学习路线";english->c?.goal()?:"和 AI 制定英语学习计划";else->c?.steps()?.getOrNull(done)?.optString("title")?:c.phase()}
                val accent=if(english)Leaf else if(new)Pine else Muted
                Surface(onClick={open(id)},enabled=!new || enabled&&supported,shape=Round,
                    color=if(english) Ink else if(new) Tint else Stone,
                    modifier=Modifier.weight(1f).fillMaxHeight().heightIn(min=190.dp)){
                    Column((if(english) Modifier.rings() else Modifier).padding(16.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.size(36.dp).background(if(english)Color.White.copy(.1f) else if(new)Pine else Color(0xFFE3EFF8),RoundedCornerShape(11.dp)),contentAlignment=Alignment.Center){
                                if(new) Glyph(R.drawable.ui_plus,Color.White)
                                else Text(if(english)"Aa" else title.take(1),color=if(english) Color.White else Color(0xFF0369A1),fontWeight=FontWeight.Bold)
                            }
                            Spacer(Modifier.weight(1f))
                            Text(when{new->"AI 课程顾问";c==null->"未开始";total==0->"规划中";done==total->"已完成";else->"● 进行中"},fontSize=12.sp,color=accent)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(title,color=if(english)Color.White else Ink,fontWeight=FontWeight.Bold,fontSize=19.sp,lineHeight=24.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(subtitle,color=if(english)Silver else Muted,fontSize=14.sp,lineHeight=20.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Spacer(Modifier.weight(1f))
                        Row(Modifier.padding(top=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            if(new || !english && total==0) {
                                Text(if(new)"开始规划" else "继续规划",color=accent,fontWeight=FontWeight.Bold,fontSize=13.sp)
                                Glyph(R.drawable.ui_arrow_right,accent,16)
                            } else {
                                LinearProgressIndicator(progress={progress/100f},modifier=Modifier.weight(1f).height(5.dp),color=Orange,trackColor=if(english)Color.White.copy(.18f) else Color.LightGray)
                                Text("$progress%",color=if(english)Color.White else Ink,fontWeight=FontWeight.Bold,fontSize=14.sp)
                            }
                        }
                    }
                }
            }
            if(pair.size==1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun GoalOverview(accountId:String,c:JSONObject?,english:Boolean,due:Int,total:Int,supported:Boolean,enabled:Boolean,
                          chat:()->Unit,plan:()->Unit,deck:JSONObject?,tool:(Screen)->Unit) {
    val modules=c?.steps().orEmpty()
    val i=c?.optInt("index")?:0
    val current=modules.getOrNull(i)
    val blueprint=c?.optJSONObject("blueprint")
    val pct=if(modules.isEmpty())0 else 100*i/modules.size
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Text("任务目标",color=Muted,fontSize=13.sp)
        Text(c?.goal()?:if(english)"英语学习" else "新建任务",fontSize=27.sp,lineHeight=34.sp,fontWeight=FontWeight.Bold)
        Text(blueprint?.optString("schedule")?:c.phase(),color=Muted,fontSize=14.sp)
    }
    Surface(shape=Round,color=Stone){
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(pct.toString(),fontSize=44.sp,fontWeight=FontWeight.Bold)
                Text(" %",color=Muted,fontSize=20.sp)
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment=Alignment.End){
                    Row { Glyph(R.drawable.ui_clipboard_check,Muted,17); Text(" 任务进度",color=Muted,fontSize=13.sp) }
                    Text(if(modules.isEmpty())"尚未生成地图" else "完成 $i / ${modules.size} 个模块",fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                }
            }
            LinearProgressIndicator(progress={pct/100f},color=Orange,trackColor=Color(0xFFE3E5EA),modifier=Modifier.fillMaxWidth().height(6.dp))
            if(modules.isNotEmpty()) Text("查看完整学习地图",Modifier.clickable{plan()}.padding(vertical=5.dp),color=Pine,fontWeight=FontWeight.Bold,fontSize=14.sp)
        }
    }
    if(supported){
        var expanded by androidx.compose.runtime.saveable.rememberSaveable(c?.optString("id"),i) { mutableStateOf(false) }
        Surface(shape=Round,color=Stone,onClick={expanded=!expanded}){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Row { Text("今日任务",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                    if(current!=null)Text("约 ${current.getInt("minutes")} 分钟",color=Muted,fontSize=13.sp)
                    Text(if(expanded)"   收起 ↑" else "   详情 ↓",color=Pine,fontSize=13.sp) }
                if(current!=null && c?.optString("stage")!="map"){
                    val local=androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("daily",0)
                    val key="check-${BuildConfig.CLOUD_HOST}$accountId-${c?.optString("id")}-$i"
                    val day=java.time.LocalDate.now().toString()
                    listOf(current.getString("title") to current.getString("task"),
                        "独立检查" to current.getString("evidence")).forEachIndexed { n,(label,description)->
                        var checked by remember(day,key,n){mutableStateOf(local.getString("$key-$n","")==day)}
                        if(n>0)HorizontalDivider(color=Color(0xFFE3E5EA))
                        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            Checkbox(checked,{checked=it;local.edit().putString("$key-$n",if(it)day else "").apply()},modifier=Modifier.size(25.dp))
                            Column{
                                Text(label,fontWeight=FontWeight.SemiBold,color=if(checked)Muted else Ink,
                                    textDecoration=if(checked)androidx.compose.ui.text.style.TextDecoration.LineThrough else null)
                                Text(description,color=Muted,fontSize=13.sp,lineHeight=20.sp,maxLines=if(expanded) Int.MAX_VALUE else 3,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Text("勾选记录今天的练习，模块进度按实际作答更新。",color=Muted,fontSize=12.sp,lineHeight=18.sp)
                } else Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Glyph(if(pct==100) R.drawable.ui_check else R.drawable.ui_list_check,Pine)
                    Column{
                        Text(current?.getString("title")?:if(pct==100)"回顾与复习" else "明确目标，制定计划",fontWeight=FontWeight.SemiBold)
                        Text(current?.getString("task")?:c?.optString("prompt")?:"告诉顾问你希望独立完成的事",color=Muted,fontSize=14.sp,lineHeight=21.sp)
                    }
                }
                if(expanded){
                    HorizontalDivider(color=Color(0xFFE3E5EA))
                    val details=buildList {
                        if(current!=null){
                            if(c?.optString("stage")=="map") add("独立检查" to current.optString("evidence"))
                            add("学习目的" to current.optString("purpose"))
                            add("练习安排" to blueprint?.optString("daily"))
                            add("学习方法" to blueprint?.optString("methods"))
                            add("注意事项" to current.optString("pitfall"))
                            add("所需材料" to blueprint?.optString("resources"))
                        } else if(pct==100) add("复习安排" to "打开复习任务查看到期卡片，或回到学习地图复盘已完成的模块。")
                        else add("下一步" to "任务还在规划中。打开下方学习助手补充目标、基础和时间，确认学习地图后即可逐项完成。")
                    }
                    details.forEach { (label,value) ->
                        if(!value.isNullOrBlank()) {
                            Text(label,fontWeight=FontWeight.Bold,color=Pine,fontSize=14.sp)
                            Text(value,lineHeight=23.sp,fontSize=15.sp)
                        }
                    }
                }
            }
        }
        if(deck!=null || english) WordEntry(deck){tool(Screen.Words)}
        Surface(onClick=chat,shape=Round,color=Ink){
            Column(Modifier.fillMaxWidth().rings().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Glyph(R.drawable.ui_brain,Leaf,22)
                    Text("  学习助手",Modifier.weight(1f),color=Silver,fontSize=13.sp)
                    Badge(if(c==null)"开始规划" else "接着上次",true)
                }
                Text(if(c==null)"和 AI 制定计划" else "继续 · "+c.phase(),color=Color.White,fontSize=20.sp,fontWeight=FontWeight.Bold)
                Text(c?.optString("prompt")?:"先问清楚，再排路线。",color=Silver,maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=14.sp)
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("打开学习助手",Modifier.weight(1f),fontWeight=FontWeight.Bold,color=Color.White)
                    Box(Modifier.size(36.dp).background(Orange,CircleShape),contentAlignment=Alignment.Center){Glyph(R.drawable.ui_arrow_right,Color.White)}
                }
            }
        }
    }
    Surface(onClick={tool(Screen.Memory)},shape=Round,border=BorderStroke(1.dp,Color(0xFFE3E5EA)),color=Color.White){
        Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Box(Modifier.size(42.dp).background(Tint,Tile),contentAlignment=Alignment.Center){Glyph(R.drawable.ui_repeat,Pine)}
            Column(Modifier.weight(1f)){Text("复习任务",fontWeight=FontWeight.Bold);Text("待复习 $due 张 · 共 $total 张闪卡",color=Muted,fontSize=14.sp)}
            Glyph(R.drawable.ui_arrow_right)
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        listOf(Screen.Library to "资料库",Screen.Maps to "思维导图",Screen.Quiz to "材料测验").forEach { (screen,title)->
            TextButton({tool(screen)},enabled=enabled || screen==Screen.Maps){Text(title)}
        }
    }

}
@Composable
private fun Outline(user:Account, course: JSONObject, changed:Boolean, enabled: Boolean, turn: (String, String, Int) -> Unit) {
    val draft = course.getString("stage") == "map"
    val modules = course.steps()
    val done = course.getInt("index")
    val scroll = rememberScrollState()
    val offset = with(androidx.compose.ui.platform.LocalDensity.current) { 180.dp.roundToPx() }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableIntStateOf(done.coerceAtMost(modules.lastIndex)) }
    var recall by remember { mutableStateOf(course.optString("track") == "recall") }
    val tasks = remember { mutableStateMapOf<Int, String>() }
    val pending = tasks.keys.filter { tasks[it] != modules[it].getString("task") }
    val m = modules[selected]
    val task = tasks[selected] ?: m.getString("task")

    Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Heading("学习地图")
            Spacer(Modifier.weight(1f))
            Text(if (draft) "草稿 · ${modules.size} 个模块" else "已完成 $done / ${modules.size}", color = Pine)
        }
        BlueprintView(user,course)
        MapView(courseTree(course.goal(), modules, done)) { i ->
            if (i in modules.indices) {
                selected = i
                scope.launch { scroll.animateScrollTo(offset) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            modules.indices.forEach { i ->
                Surface(onClick = { selected = i }, shape = CircleShape,
                    color = if (i == selected) Pine else Color.White, modifier = Modifier.size(38.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("${i + 1}", color = if (i == selected) Color.White else Pine)
                    }
                }
            }
        }
        Panel {
            Heading("${selected + 1}. " + m.getString("title"))
            val pre = listOf(m.getInt("prerequisite")) + (m.optJSONArray("extra_prerequisites")?.let { a ->
                List(a.length()) { a.getInt(it) }
            } ?: emptyList())
            val relation = if (pre.all { it == 0 }) "起点模块" else "先修模块 " + pre.filter { it > 0 }.joinToString()
            Text("${m.getInt("minutes")} 分钟 · $relation", color = Pine)
            Text("意义 · " + m.getString("purpose"))
            Text("易错点 · " + m.getString("pitfall"))
            Text("达标标准 · " + m.getString("evidence"))
            if (draft) {
                OutlinedTextField(task, { tasks[selected] = it.take(500) }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth(), label = { Text("独立任务") })
                if (selected in pending) {
                    Row {
                        TextButton({ tasks[selected] = task.trim(); turn("edit", task.trim(), selected) }, enabled = enabled && task.isNotBlank()) { Text("保存任务") }
                        TextButton({ tasks.remove(selected) }, enabled = enabled) { Text("取消修改") }
                    }
                }
            } else Text("任务 · $task")
        }
        if (draft) {
            if(changed) Text("参考资料已改变，请返回对话点「重新规划」，再确认地图。",color=Pine)
            if (pending.isNotEmpty()) Text("请先保存或取消模块 ${pending.joinToString { (it+1).toString() }} 的修改。")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(recall, { recall = it })
                Text("只练理解与记忆，跳过模拟实战")
            }
            Button({ turn("confirm", if (recall) "recall" else "practice", 0) },
                enabled = enabled && !changed && pending.isEmpty(), modifier = Modifier.fillMaxWidth()) { Text("确认地图，开始学习") }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
internal fun GoalChat(user:Account,goalId:String,selected:List<JSONObject>,change:(List<JSONObject>)->Unit,drafts:MutableMap<String,String>,course:JSONObject?,english:Boolean,startOnMap:Boolean?,busy:Boolean,enabled:Boolean,notice:String,
                      reload:()->Unit,up:()->Unit,turn:(String,String,Int)->Unit,tool:(Screen)->Unit) {
    val messages=course?.getJSONArray("messages")?.rows().orEmpty()
    val stage=course?.optString("stage")?:"goal"
    val version=course?.optInt("version")?:0
    val list=rememberLazyListState()

    LaunchedEffect(version) {
        messages.lastOrNull()?.let { row ->
            val action=row.optString("action")
            if(action=="draft") drafts.remove("start")?.let{drafts["answer"]=it}
            else if(row.optString("input")==drafts[action]?.trim()) drafts.remove(action)
            else if(action=="ask" && row.optString("input")==drafts["answer"]?.trim()) drafts.remove("answer")

        }
    }
    var mode by remember(version){mutableStateOf(if(course==null) "start" else if(stage in listOf("map","done")) "ask" else "answer")}
    val draft = drafts[mode].orEmpty()
    var more by remember {mutableStateOf(false)}
    val entryVersion=remember { version }
    var outline by remember(stage){mutableStateOf(if(version==entryVersion) startOnMap ?: (stage=="map") else stage=="map")}
    LaunchedEffect(version){if(version!=entryVersion && messages.lastOrNull()?.optString("action")=="plan") outline=true}
    val focus=LocalFocusManager.current
    fun submit(){
        val value=draft.trim()
        if(enabled && value.isNotEmpty()){
            focus.clearFocus()
            turn(mode,value,0)
        }
    }
    val resume=messages.lastOrNull()?.optString("action") in listOf("ask","notes","hint","summary","revisit")
    LaunchedEffect(version,outline){
        if(!outline && messages.isNotEmpty()) list.scrollToItem(messages.size*2-1 + if(course?.steps()?.isEmpty()==true || stage=="map")1 else 0)
    }
    BackHandler(more || outline && stage!="map"){more=false;outline=false}
    val planning = course==null || course.steps().isEmpty() || stage=="map"
    var picker by remember { mutableStateOf(false) }
    fun upload(){
        if(course==null && !english) turn("draft","",0) else tool(Screen.Library)
    }
    if(picker) SourcePicker(user,goalId,selected,{change(it);picker=false},{picker=false;upload()},{picker=false})
    if(more) ToolSheet({more=false}) { label->
        more=false
        when(label){
            "导入"->upload()
            "导图"->tool(Screen.Maps)
            "闪卡"->tool(Screen.Memory)
            "测验"->tool(Screen.Quiz)
            "学习总结"->if(course!=null) turn("summary","",0)
            else->mode="notes"
        }
    }
    Column(Modifier.fillMaxSize().systemBarsPadding().displayCutoutPadding().imePadding().padding(horizontal=16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.heightIn(min=62.dp)){
            IconButton(up){Glyph(R.drawable.ui_arrow_left,label="返回")}
            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                Text(if(planning)"AI 课程顾问" else "学习助手",fontWeight=FontWeight.Bold,fontSize=17.sp)
                Text(course?.goal()?:if(english)"英语学习" else "新建任务 · 先问后答",fontSize=13.sp,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(!course?.steps().isNullOrEmpty()) TextButton({outline=!outline}){Text(if(outline)"对话" else "地图")}
            else Box(Modifier.size(36.dp).background(Ink,RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center){Glyph(R.drawable.ui_brain,Leaf)}
        }
        if(notice.isNotBlank()) {
            Text(notice,color=MaterialTheme.colorScheme.error)
            if(!enabled) TextButton(reload,enabled=!busy){Text("重新同步")}
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(outline && course!=null){
            val changed=selected.map{it.getString("id") to it.getInt("version")}.toSet()!=course.optJSONArray("sources")?.rows().orEmpty().map{it.getString("id") to it.getInt("version")}.toSet()
            Box(Modifier.weight(1f)){ Outline(user,course,changed,enabled,turn) }
        }else{
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=list,verticalArrangement=Arrangement.spacedBy(14.dp)){
                if(planning) item {
                    Surface(shape=Round,color=Ink){
                        Column(Modifier.fillMaxWidth().rings().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Badge("目标访谈",true)
                                Spacer(Modifier.weight(1f))
                                Text(course.phase(),color=Silver,fontSize=13.sp)
                            }
                            Text("先问清楚，再排路线。",color=Color.White,fontWeight=FontWeight.Bold,fontSize=20.sp)
                            Text(course?.optJSONObject("profile")?.optString("brief")?.takeIf{it.isNotBlank()}
                                ?: "说说你想做成的事，也可以选一份讲义，让我结合内容一起规划。",
                                color=Silver,fontSize=14.sp,lineHeight=21.sp,maxLines=4,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
                if(messages.isEmpty()) item {
                    Row(horizontalArrangement=Arrangement.spacedBy(9.dp)){
                        AiMark()
                        Surface(color=Stone,shape=Tile){
                            Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
                                Text("学完之后，你希望自己能独立完成什么？",lineHeight=24.sp)
                                Text(if(english)"例如，用英语向客户汇报项目进度。" else "例如，独立算出牛顿第二定律实验题里的加速度。",color=Muted,fontSize=14.sp)
                                TextButton({picker=true},enabled=enabled){Text("选择资料库文件  →")}
                        Text("对话与所选资料将发送给模型，请隐去敏感信息。",fontSize=12.sp,color=Muted,lineHeight=17.sp)
                            }
                        }
                    }
                }
                messages.forEach { row->
                    item {
                        Box(Modifier.fillMaxWidth().padding(start=36.dp),contentAlignment=Alignment.CenterEnd){
                            Surface(shape=RoundedCornerShape(18.dp,6.dp,18.dp,18.dp),color=Ink){Text(row.getString("input"),color=Color.White,modifier=Modifier.padding(15.dp))}
                        }
                    }
                    item {
                        Row(horizontalArrangement=Arrangement.spacedBy(9.dp)){
                            AiMark()
                            Surface(shape=RoundedCornerShape(6.dp,18.dp,18.dp,18.dp),color=Stone,modifier=Modifier.padding(end=12.dp)){
                                Text(row.getString("reply"),modifier=Modifier.padding(15.dp),lineHeight=24.sp)
                            }
                        }
                    }
                }
                if(resume && course!=null && stage!="done") item {Text("继续当前问题 · "+course.getString("prompt"),color=Pine)}
                item { Spacer(Modifier.height(4.dp)) }
            }
            HorizontalDivider(color=Stone)
            if(planning){
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton({picker=true},enabled=enabled) {
                        Glyph(R.drawable.ui_paperclip,Pine,17)
                        Text(if(selected.isEmpty())"选资料" else "已选 ${selected.size} 份")
                    }
                    if(course!=null && stage!="goal"){
                        if(stage!="map")TextButton({mode=if(mode=="answer")"ask" else "answer"},enabled=!busy){
                            Text(if(mode=="answer")"向 AI 提问" else "返回作答")
                        }
                        if(draft.isBlank()) TextButton({turn("plan","",0)},enabled=enabled){
                            Text(if(stage=="map")"重新规划" else "直接生成地图")
                        }
                    }
                }
                if(selected.isNotEmpty())Text(selected.joinToString(" · "){it.getString("name")},maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=12.sp,color=Muted)
            }else if(course!=null && stage!="done"){
                Row {
                    TextButton({mode=if(mode=="answer")"ask" else "answer"},enabled=!busy){
                        Text(if(mode=="answer")"向 AI 提问" else "返回作答")
                    }
                    if(course.optInt("hints")<2) TextButton({turn("hint","",0)},enabled=enabled){Text("我卡住了")}
                }
            }
            if(mode=="notes" && stage in listOf("map","done")) TextButton({mode="ask"}){Text("返回提问")}
            Row(Modifier.fillMaxWidth().padding(bottom=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                IconButton({focus.clearFocus(); if(course==null) picker=true else more=true},enabled=enabled,modifier=Modifier.size(44.dp).background(Stone,CircleShape)){Glyph(R.drawable.ui_plus,label="打开工具菜单")}
                OutlinedTextField(draft,{drafts[mode]=it.take(2500)},modifier=Modifier.weight(1f),
                    enabled=!busy,shape=RoundedCornerShape(24.dp),maxLines=4,
                    colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=Color.Transparent,unfocusedContainerColor=Stone),
                    placeholder={Text(when(mode){"ask"->"问一个相关问题";"notes"->"粘贴错题笔记";"start"->"输入学习目标";else->"写下你的回答"},color=Muted)})
                IconButton(::submit,enabled=enabled && draft.isNotBlank(),modifier=Modifier.size(44.dp).background(Pine,CircleShape)){
                    Glyph(R.drawable.ui_arrow_up,Color.White,22,"发送")
                }
            }
        }
    }
}

@Composable
private fun AiMark(){
    Box(Modifier.size(30.dp).background(Ink,RoundedCornerShape(9.dp)),contentAlignment=Alignment.Center){ Glyph(R.drawable.ui_brain,Leaf,19) }
}
