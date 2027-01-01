package cn.mastery.study

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Ink = Color(0xFF17181C)
internal val Muted = Color(0xFF616977)
internal val Pine = Color(0xFFBB420C)
internal val Leaf = Color(0xFFFFB578)
internal val Orange = Color(0xFFE85D16)
internal val Stone = Color(0xFFF3F4F6)
internal val Line = Color(0xFFE6E8EC)
internal val CanvasColor = Color(0xFFF7F8FA)
internal val Tint = Color(0xFFFFEFE3)
internal val Mist = Color.White
internal val Silver = Color(0xFFBEC3CA)
internal val Success = Color(0xFF097358)
internal val Round = RoundedCornerShape(24.dp)
internal val Tile = RoundedCornerShape(16.dp)
internal val Control = RoundedCornerShape(14.dp)
internal val Gutter = 20.dp
internal val Gap = 12.dp

@Composable
internal fun StudyTheme(content: @Composable () -> Unit) {
    val bold = FontWeight.Bold
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Pine, onPrimary = Mist, primaryContainer = Tint, onPrimaryContainer = Pine,
            secondary = Ink, secondaryContainer = Stone, onSecondaryContainer = Ink,
            background = CanvasColor, onBackground = Ink, surface = Mist, onSurface = Ink,
            surfaceContainer = Stone, surfaceContainerHigh = Stone, surfaceVariant = Stone,
            onSurfaceVariant = Muted, outlineVariant = Line, outline = Muted, error = Color(0xFFB93232)
        ),
        typography = Typography(
            headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = bold),
            headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = bold),
            titleLarge = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = bold),
            titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
            labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
            labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
        ),
        shapes = Shapes(extraSmall = Control, small = Control, medium = Tile, large = Tile, extraLarge = Round),
        content = content
    )
}

@Composable
internal fun PrimaryAction(label: String, enabled: Boolean = true, modifier: Modifier = Modifier, click: () -> Unit) {
    Button(click, enabled = enabled, shape = Control, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(label)
    }
}

@Composable
internal fun SectionTitle(title: String, link: String = "", onClick: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (link.isNotEmpty()) TextButton(onClick) { Text(link) }
    }
}

@Composable
internal fun StudyRow(title: String, detail: String, icon: Int, progress: Float? = null,
                      trailing: String = "", click: () -> Unit) {
    Surface(onClick = click, shape = Tile, color = Mist, border = BorderStroke(1.dp, Line)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Gap)) {
            Box(Modifier.size(40.dp).background(Tint, Control), contentAlignment = Alignment.Center) {
                Glyph(icon, Pine)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail.isNotBlank()) Text(detail, color = Muted, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (progress != null) StudyProgress(progress)
            }
            if (trailing.isNotBlank()) Text(trailing, color = Pine, style = MaterialTheme.typography.labelSmall)
            else Glyph(R.drawable.ui_arrow_right, Muted, 16)
        }
    }
}

@Composable
internal fun StudyProgress(value: Float, dark: Boolean = false) {
    val fraction by animateFloatAsState(value.coerceIn(0f, 1f), label = "学习进度")
    LinearProgressIndicator(progress = { fraction }, color = if (dark) Leaf else Orange,
        trackColor = if (dark) Mist.copy(.18f) else Line, modifier = Modifier.fillMaxWidth().height(6.dp))
}

@Composable
internal fun EmptyPanel(title: String, detail: String) {
    Surface(Modifier.fillMaxWidth(), shape = Tile, color = Stone) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun StudyNotice(notice: String, busy: Boolean, retry: () -> Unit) {
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Orange, trackColor = Line)
    if (notice.isNotBlank()) Surface(Modifier.fillMaxWidth(), shape = Control, color = Tint) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(retry, enabled = !busy) { Text("重新同步") }
        }
    }
}

@Composable
internal fun SegmentBar(labels: List<String>, current: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Stone, Tile).padding(4.dp)) {
        labels.forEachIndexed { i, label ->
            val active = i == current
            val background by animateColorAsState(if (active) Mist else Color.Transparent, label = label)
            Surface(onClick = { onSelect(i) }, shape = Control, color = background, modifier = Modifier.weight(1f)) {
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 14.sp, color = if (active) Pine else Muted, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
