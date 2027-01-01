package cn.mastery.study

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*

@Composable
internal fun Glyph(id:Int, color:Color=Ink, size:Int=21, label:String?=null) =
    Icon(painterResource(id), label, Modifier.size(size.dp), tint=color)

internal fun Modifier.rings() = drawBehind {
    for (radius in listOf(92,58)) drawCircle(Color.White.copy(.095f),radius.dp.toPx(),
        Offset(size.width-34.dp.toPx(),26.dp.toPx()),style=Stroke(1.dp.toPx()))
}

@Composable
internal fun Badge(text:String, dark:Boolean=false, icon:Int?=null) {
    val color=if(dark) Leaf else Pine
    Row(Modifier.background(if(dark) Orange.copy(.21f) else Tint,CircleShape).padding(horizontal=10.dp,vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
        if(icon!=null) Glyph(icon,color,16)
        Text(text,color=color,fontWeight=FontWeight.SemiBold,fontSize=12.sp,lineHeight=16.sp)
    }
}

@Composable
internal fun AuthField(title:String, hint:String, value:String, enabled:Boolean, password:Boolean=false, limit:Int=if(password) PASSWORD_LIMIT else Int.MAX_VALUE, overflow:(Boolean)->Unit={}, change:(String)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(title,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
        var visible by remember { mutableStateOf(false) }
        var exceeded by remember { mutableStateOf(false) }
        OutlinedTextField(value,{ next ->
            exceeded = next.characters() > limit
            overflow(exceeded)
            if(!exceeded) change(next)
        },Modifier.fillMaxWidth(),enabled=enabled,singleLine=true,shape=Tile,
            placeholder={Text(hint,color=Muted)},
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=if(password) KeyboardType.Password else KeyboardType.Text),
            trailingIcon=if(!password) null else {{
                val action=if(visible)"隐藏" else "显示"
                TextButton({visible=!visible},enabled=enabled,modifier=Modifier.semantics{contentDescription=action+title}){Text(action)}
            }},
            visualTransformation=if(password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
            colors=OutlinedTextFieldDefaults.colors(unfocusedContainerColor=Stone,unfocusedBorderColor=Color(0xFFE9EBEF)))
        if(exceeded) Text("超出 $limit 个字符，请重新输入",color=MaterialTheme.colorScheme.error)
        else if(value.characters()==limit) Text("已达上限 $limit 个字符",color=Muted)
    }
}

@Composable
internal fun Tabs(screen: Screen, open: (Screen) -> Unit) {
    HorizontalDivider(color = Line)
    Surface(color = Mist) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 6.dp)) {
            for ((s, id, title) in listOf(
                Triple(Screen.Goals, R.drawable.ui_home, "今日"),
                Triple(Screen.Tasks, R.drawable.ui_book, "学习"),
                Triple(Screen.Review, R.drawable.ui_repeat, "复习"),
                Triple(Screen.Profile, R.drawable.ui_user, "我的")
            )) {
                val selected = screen == s
                val color by androidx.compose.animation.animateColorAsState(if (selected) Pine else Muted, label = title)
                Column(Modifier.weight(1f).selectable(selected, role = androidx.compose.ui.semantics.Role.Tab) { open(s) }
                    .heightIn(min = 56.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Box(Modifier.size(52.dp, 30.dp).background(if (selected) Tint else Color.Transparent, CircleShape),
                        contentAlignment = Alignment.Center) { Glyph(id, color, 21) }
                    Text(title, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
