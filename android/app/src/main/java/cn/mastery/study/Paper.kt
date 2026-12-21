package cn.mastery.study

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*

internal val Stone = Color(0xFFF4F5F7)
internal val Tint = Color(0xFFFFF1E8)
internal val Orange = Color(0xFFEA580C)
internal val Silver = Color(0xFFA7ACB6)
internal val Tile = RoundedCornerShape(16.dp)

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
internal fun AuthField(title:String, hint:String, value:String, enabled:Boolean, password:Boolean=false, change:(String)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(title,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
        OutlinedTextField(value,change,Modifier.fillMaxWidth(),enabled=enabled,singleLine=true,shape=Tile,
            placeholder={Text(hint,color=Muted)},
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=if(password) KeyboardType.Password else KeyboardType.Text),
            visualTransformation=if(password) PasswordVisualTransformation() else VisualTransformation.None,
            colors=OutlinedTextFieldDefaults.colors(unfocusedContainerColor=Stone,unfocusedBorderColor=Color(0xFFE9EBEF)))
    }
}

@Composable
internal fun Tabs(screen:Screen,enabled:Boolean,open:(Screen)->Unit){
    HorizontalDivider(color=Color(0xFFE3E5EA))
    Row(Modifier.fillMaxWidth().height(60.dp)) {
        for ((s,id,title) in listOf(Triple(Screen.Goals,R.drawable.ui_home,"首页"),Triple(Screen.Course,R.drawable.ui_list_check,"任务"),Triple(Screen.Chat,R.drawable.ui_message,"对话"))){
            val color=if(screen==s) Pine else Muted
            Column(Modifier.weight(1f).fillMaxHeight().clickable(enabled=enabled){open(s)},
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                Glyph(id,color,22)
                Text(title,color=color,fontSize=12.sp,fontWeight=FontWeight.SemiBold)
            }
        }
    }
}