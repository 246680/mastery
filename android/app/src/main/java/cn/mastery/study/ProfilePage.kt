package cn.mastery.study

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import org.json.JSONObject

private enum class Editor { Identity, Password, Logout }

@Composable
internal fun ProfilePage(
    user: Account, data: JSONObject, enabled: Boolean, busy: Boolean, notice: String,
    back: () -> Unit, refresh: () -> Unit, updated: (JSONObject) -> Unit,
    leave: (Boolean) -> Unit
) {
    val profile = data.optJSONObject("profile")
    val activity = data.optJSONObject("activity")
    val nickname = profile?.textOrNull("nickname")
    val avatar = profile?.textOrNull("avatar")
    val scope = rememberCoroutineScope()
    var editor by remember { mutableStateOf<Editor?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var success by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(false) }
    fun open(target: Editor) {
        success = ""
        error = ""
        editor = target
    }
    fun save(body: JSONObject) {
        val target = editor ?: return
        if (saving || busy) return
        val path = when(target) {
            Editor.Identity -> "profile"
            Editor.Password -> "auth/password"
            Editor.Logout -> "auth/logout"
        }
        saving = true
        error = ""
        scope.launch {
            try {
                val response = withContext(Dispatchers.IO) {
                    request(user.host, path, user.token, body.toString())
                }
                when(target) {
                    Editor.Identity -> {
                        updated(response)
                        success = "个人资料已更新"
                    }
                    Editor.Password -> success = "密码已修改，其他设备需重新登录"
                    Editor.Logout -> leave(false)
                }
                editor = null
            } catch (e: ApiError) {
                when {
                    target == Editor.Logout -> leave(false)
                    e.status == 401 -> leave(true)
                    e.code == "WRONG_PASSWORD" -> error = "当前密码不正确"
                    e.code == "SAME_PASSWORD" -> error = "新密码不能与当前密码相同"
                    e.code == "INVALID_AVATAR" -> error = "图片无法保存，请重新选择"
                    else -> error = "保存失败，请检查输入并重试"
                }
            } catch (e: java.io.IOException) {
                if (target == Editor.Logout) leave(false)
                else error = "连接中断，未能确认修改结果"
            } catch (e: org.json.JSONException) {
                error = "返回信息不完整，请刷新后查看"
            } finally {
                saving = false
            }
        }
    }
    BackHandler(history || saving) { if (!saving) history = false }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=60.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton({ if(history) history=false else back() },enabled=!saving) {
                Glyph(R.drawable.ui_arrow_left,label="返回")
            }
            Text(if(history) "学习记录" else "个人中心", Modifier.weight(1f),
                fontWeight=FontWeight.Bold,fontSize=21.sp)
            if(!history) TextButton({success="";refresh()},enabled=!busy && !saving) { Text("刷新") }
        }
        if(busy || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(notice.isNotEmpty()) Text(notice,color=Muted)
        if(success.isNotEmpty()) Text(success,color=Pine,fontSize=14.sp)
        if(history) {
            History(user, activity) { leave(true) }
        } else {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Surface(shape=Round,color=Ink,onClick={open(Editor.Identity)},enabled=enabled) {
                    Row(Modifier.fillMaxWidth().rings().padding(18.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.background(Color.White,CircleShape).padding(2.dp)) {
                            Avatar(avatar,54)
                        }
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                            Text(nickname ?: user.name,color=Color.White,fontSize=20.sp,fontWeight=FontWeight.Bold,
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text("账号  "+user.name,color=Silver,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        Text("编辑资料",color=Leaf,fontSize=14.sp,fontWeight=FontWeight.Bold)
                    }
                }
                Surface(onClick={open(Editor.Password)},enabled=enabled,shape=Tile,color=Stone) {
                    Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text("修改密码",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                        Glyph(R.drawable.ui_arrow_right,Muted,18)
                    }
                }
                if(activity!=null) {
                    Statistics(activity)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("学习记录",Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Bold)
                        TextButton({history=true}) { Text("查看全部 →") }
                    }
                    val recent=activity.optJSONArray("items")?.rows().orEmpty()
                    if(recent.isEmpty()) Text("完成一次练习后，记录会显示在这里。",color=Muted)
                    recent.forEach { ActivityRow(it) }
                } else Text("暂无统计，请连接新版服务后刷新。",color=Muted)
                Spacer(Modifier.height(4.dp))
            }
            OutlinedButton({open(Editor.Logout)},enabled=!busy && !saving,
                modifier=Modifier.fillMaxWidth().padding(vertical=10.dp).height(48.dp),shape=Tile) {
                Text("退出账号",fontWeight=FontWeight.Bold)
            }
        }
    }
    editor?.let { mode ->
        ProfileDialog(mode,nickname,avatar,error,saving || busy,{editor=null},::save)
    }
}

@Composable
private fun Statistics(activity:JSONObject) {
    val week=activity.getJSONArray("week").rows()
    val peak=week.maxOfOrNull { it.getInt("count") }?.coerceAtLeast(1) ?: 1
    Text("学习统计",fontSize=19.sp,fontWeight=FontWeight.Bold)
    Surface(color=Stone,shape=Round) {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Row {
                listOf("累计学习天数" to "days","连续学习天数" to "streak","学习记录数" to "events").forEach { (title,key) ->
                    Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(activity.getInt(key).toString(),fontSize=25.sp,fontWeight=FontWeight.Bold)
                        Text(title,color=Muted,fontSize=12.sp)
                    }
                }
            }
            HorizontalDivider(color=Color(0xFFE3E5EA))
            Text("近 7 天 · 共 ${week.sumOf { it.getInt("count") }} 条记录",fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Row {
                week.forEachIndexed { index, day ->
                    val n=day.getInt("count")
                    Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally,
                        verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text(n.toString(),fontSize=12.sp,color=if(n>0) Pine else Muted)
                        Box(Modifier.height(42.dp),contentAlignment=Alignment.BottomCenter) {
                            Box(Modifier.width(16.dp).height((if(n==0) 3 else 5+37*n/peak).dp)
                                .background(if(n==0) Color(0xFFD9DCE3) else Orange,Tile))
                        }
                        Text(if(index==week.lastIndex)"今天" else day.getString("day").takeLast(2)+"日",fontSize=12.sp,color=Muted)
                    }
                }
            }
            Text("按北京时间统计，课程互动、练习和复习均计入。",fontSize=12.sp,color=Muted,lineHeight=18.sp)
        }
    }
}

@Composable
private fun ActivityRow(item:JSONObject) {
    val time = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Badge(item.getString("label"))
            Spacer(Modifier.weight(1f))
            Text(time.reviewTime(item.optString("at")).orEmpty(),color=Muted,fontSize=12.sp)
        }
        Text(item.getString("title"),lineHeight=22.sp,fontSize=15.sp)
        HorizontalDivider(color=Stone)
    }
}

@Composable
private fun History(user:Account,activity:JSONObject?,expired:()->Unit) {
    val rows=remember { mutableStateListOf<JSONObject>() }
    var loading by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(loading) {
        if(!loading) return@LaunchedEffect
        failed=false
        try {
            val page=withContext(Dispatchers.IO) { request(user.host,"profile/history?offset=${rows.size}",user.token) }
            rows.addAll(page.getJSONArray("items").rows())
            more=page.getBoolean("more")
        } catch(e:java.io.IOException) {
            if(e is ApiError && e.status==401) expired() else failed=true
        } finally { loading=false }
    }
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        items(if(failed && rows.isEmpty()) activity?.optJSONArray("items")?.rows().orEmpty() else rows) { ActivityRow(it) }
        item {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed -> TextButton({loading=true}) { Text("记录加载失败，点击重试") }
                more -> OutlinedButton({loading=true},modifier=Modifier.fillMaxWidth()) { Text("加载更多") }
                rows.isEmpty() -> Text("还没有学习记录",color=Muted)
                else -> Text("已显示全部记录",color=Muted,fontSize=13.sp)
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun ProfileDialog(mode:Editor, nickname:String?, avatar:String?, serverError:String,
                          busy:Boolean, close:()->Unit, save:(JSONObject)->Unit) {
    val scope=rememberCoroutineScope()
    val resolver=LocalContext.current.contentResolver
    var name by remember { mutableStateOf(nickname.orEmpty()) }
    var image by remember { mutableStateOf(avatar) }
    var reading by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri!=null) {
            reading=true
            scope.launch {
                try {
                    image=withContext(Dispatchers.IO) { avatarThumbnail(resolver,uri) }
                    error=""
                } catch(e:CancellationException) { throw e }
                catch(e:Exception) { error="无法读取图片，请换一张照片" }
                finally { reading=false }
            }
        }
    }
    var overflow by remember { mutableStateOf(emptySet<String>()) }
    fun limit(field:String): (Boolean)->Unit = { overflow=if(it) overflow+field else overflow-field }
    val enabled=!reading && !busy
    val title=when(mode) {
        Editor.Identity -> "编辑资料"
        Editor.Password -> "修改密码"
        Editor.Logout -> "退出当前账号？"
    }
    AlertDialog(onDismissRequest={if(!busy)close()},containerColor=Color.White,
        title={Heading(title)},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                when(mode) {
                    Editor.Identity -> {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Avatar(image,60)
                            TextButton({picker.launch("image/*")},enabled=enabled) { Text("选择头像") }
                            if(image!=null) TextButton({image=null},enabled=enabled) { Text("恢复默认") }
                        }
                        if(reading) LinearProgressIndicator()
                        AuthField("昵称","未填写时显示用户名",name,enabled){name=it;error=nicknameError(it)}
                        Text("昵称最多 24 个字符。修改后仍用原用户名登录。",color=Muted,fontSize=13.sp)
                    }
                    Editor.Password -> {
                        AuthField("当前密码","输入当前密码",current,enabled,true,overflow=limit("current")){current=it;error=""}
                        AuthField("新密码","请设置 8 至 256 位密码",password,enabled,true,overflow=limit("new")){password=it;error=""}
                        Text(PASSWORD_RULE,color=Muted,fontSize=13.sp)
                        AuthField("确认新密码","再次输入新密码",confirmation,enabled,true,overflow=limit("verify")){confirmation=it;error=""}
                        Text("修改后本机保持登录，其他设备需重新登录。",fontSize=13.sp,color=Muted)
                    }
                    Editor.Logout -> Text("学习记录会保留，重新登录即可继续。")
                }
                if(error.isNotBlank() || serverError.isNotBlank()) Text(error.ifBlank{serverError},color=MaterialTheme.colorScheme.error)
            }
        },
        dismissButton={TextButton(close,enabled=!busy){Text("取消")}},
        confirmButton={Button({
            error=""
            when(mode) {
                Editor.Logout -> save(JSONObject())
                Editor.Identity -> {
                    if(nicknameError(name).isNotBlank()) error="昵称最多 24 个字符"
                    else {
                        val body=JSONObject().put("nickname",name.trim().ifEmpty { JSONObject.NULL })
                        if(image!=avatar) body.put("avatar",image ?: JSONObject.NULL)
                        save(body)
                    }
                }
                Editor.Password -> when {
                    current.isEmpty() -> error="请填写当前密码"
                    passwordError(password).isNotEmpty() -> error=PASSWORD_RULE
                    current==password -> error="新密码不能与当前密码相同"
                    password!=confirmation -> error="两次输入的新密码不一致"
                    else -> save(JSONObject().put("current",current).put("new",password))
                }
            }
        },enabled=enabled && overflow.isEmpty() && (mode!=Editor.Identity || nicknameError(name).isEmpty())) {Text(if(mode==Editor.Logout)"确认退出" else "保存")}})
}
