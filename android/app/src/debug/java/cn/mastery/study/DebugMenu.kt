package cn.mastery.study

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
fun DebugMenu(advance: () -> Unit, fail: () -> Unit, reset: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("演示工具") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("推进一天") }, onClick = { open = false; advance() })
            DropdownMenuItem(text = { Text("模拟提交失败") }, onClick = { open = false; fail() })
            DropdownMenuItem(text = { Text("重置本地样例") }, onClick = { open = false; reset() })
        }
    }
}
