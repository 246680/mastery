package cn.mastery.study

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun JSONObject.nextReview(): String? =
    DateTimeFormatter.ofPattern("M 月 d 日 HH:mm").withZone(ZoneId.systemDefault())
        .reviewTime(textOrNull("next_at"))

@Composable
internal fun WordEntry(deck: JSONObject?, open: () -> Unit) {
    Surface(onClick=open,shape=Round,color=Tint) {
        Row(Modifier.fillMaxWidth().padding(16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).background(Color.White,Tile),contentAlignment=Alignment.Center) {
                Text("Aa",color=Pine,fontSize=18.sp,fontWeight=FontWeight.Bold)
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text("单词闪卡",fontWeight=FontWeight.Bold)
                val summary=when {
                    deck==null -> "等待同步学习任务"
                    deck.optInt("due")+deck.optInt("fresh")>0 ->
                        "待复习 ${deck.optInt("due")} · 今日新词 ${deck.optInt("fresh")}"
                    else -> deck.nextReview()?.let { "下次复习 $it" } ?: "本模块暂无新词"
                }
                Text(summary,color=Pine,fontSize=14.sp)
            }
            Glyph(R.drawable.ui_arrow_right,Pine)
        }
    }
}

@Composable
internal fun WordPage(deck:JSONObject?, english:Boolean, enabled:Boolean, training:()->Unit,
                      submit:(JSONObject,String)->Unit) {
    Heading("单词闪卡")
    if(deck==null) {
        Text("还没有同步到单词，请检查本地服务版本并返回首页刷新。",color=Muted)
    } else {
        val card=deck.optJSONObject("card")
        val due=deck.getInt("due")
        val fresh=deck.getInt("fresh")
        Text("待复习 $due    今日新词 $fresh    已学 ${deck.getInt("learned")}",color=Muted,fontSize=14.sp)
        if(card!=null) {
            val word=card.getString("word")
            var flipped by remember(word,card.getInt("version")) { mutableStateOf(false) }
            Surface(onClick={flipped=!flipped},shape=Round,color=Ink) {
                Column(Modifier.fillMaxWidth().rings().padding(22.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Badge(if(card.getInt("version")==0)"新词" else "到期复习",true)
                    Spacer(Modifier.height(14.dp))
                    Text(card.getString("topic"),fontSize=14.sp,color=Silver,textAlign=TextAlign.Center)
                    Spacer(Modifier.height(22.dp))
                    Text(word,fontSize=34.sp,lineHeight=42.sp,color=Color.White,fontWeight=FontWeight.Bold,textAlign=TextAlign.Center)
                    Spacer(Modifier.height(18.dp))
                    if(flipped) {
                        Text(card.getString("meaning"),color=Color.White,fontSize=20.sp,lineHeight=28.sp,textAlign=TextAlign.Center)
                        Spacer(Modifier.height(14.dp))
                        Text(card.getString("origin")+" · 点击收起",color=Silver,fontSize=13.sp)
                    } else Text("先回忆词义，再点击翻面",color=Leaf,fontSize=15.sp)
                    Spacer(Modifier.height(12.dp))
                }
            }
            if(flipped) {
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    OutlinedButton({submit(card,"again")},enabled=enabled,modifier=Modifier.weight(1f)) { Text("忘了") }
                    Button({submit(card,"good")},enabled=enabled,modifier=Modifier.weight(1f)) { Text("记住了") }
                }
            } else Button({flipped=true},modifier=Modifier.fillMaxWidth()) { Text("查看释义") }
        } else {
            Surface(shape=Round,color=Stone) {
                Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("本轮已完成",fontWeight=FontWeight.Bold)
                    Text("到期的单词会自动加入复习队列。",color=Muted)
                }
            }
        }
        deck.nextReview()?.let { Text("下一批复习 · $it",fontWeight=FontWeight.SemiBold,color=Pine) }
        Text("每个任务每天最多 5 个新词，到期词优先。忘了的词 10 分钟后再练，记住后依次间隔 1、3、7、14、30、60 天。",color=Muted,fontSize=13.sp,lineHeight=20.sp)
    }
    if(english) {
        HorizontalDivider(color=Stone)
        TextButton(training,modifier=Modifier.fillMaxWidth()) { Text("更多英语练习") }
    }
}
