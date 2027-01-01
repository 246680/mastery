package cn.mastery.study

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

private fun Bitmap.rotate(degrees: Int) = Bitmap.createBitmap(
    this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true
)

private fun readPage(resolver: ContentResolver, uri: Uri): Bitmap {
    fun stream() = requireNotNull(resolver.openInputStream(uri))
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    stream().use { BitmapFactory.decodeStream(it, null, opts) }
    require(minOf(opts.outWidth, opts.outHeight) >= 32)
    var size = maxOf(opts.outWidth, opts.outHeight)
    while (size > 3072) {
        opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        size /= 2
    }
    opts.inJustDecodeBounds = false
    val bitmap = stream().use { requireNotNull(BitmapFactory.decodeStream(it, null, opts)) }
    val scaled = if (size <= 1800) bitmap else Bitmap.createScaledBitmap(
        bitmap, bitmap.width * 1800 / size, bitmap.height * 1800 / size, true
    )
    val angle = runCatching {
        stream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
    }.getOrDefault(1)
    return when (angle) {
        6 -> scaled.rotate(90)
        3 -> scaled.rotate(180)
        8 -> scaled.rotate(270)
        else -> scaled
    }
}

internal fun encodePage(page: Bitmap): String {
    require(minOf(page.width, page.height) >= 32)
    val out = ByteArrayOutputStream()
    for (quality in listOf(88, 76, 60, 45)) {
        out.reset()
        check(page.compress(Bitmap.CompressFormat.JPEG, quality, out))
        if (out.size() <= 1050000) return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
    throw IllegalArgumentException("JPEG too large")
}

@Composable
private fun CropPage(source: Bitmap, cancel: () -> Unit, save: (Bitmap) -> Unit) {
    var page by remember(source) { mutableStateOf(source) }
    var x by remember(page) { mutableStateOf(0f..1f) }
    var y by remember(page) { mutableStateOf(0f..1f) }
    fun crop() = Bitmap.createBitmap(page, (x.start * page.width).toInt(), (y.start * page.height).toInt(),
        ((x.endInclusive - x.start) * page.width).toInt().coerceAtLeast(1),
        ((y.endInclusive - y.start) * page.height).toInt().coerceAtLeast(1))
    AlertDialog(onDismissRequest = cancel, title = { Text("调整答卷") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            // Clip via the viewport while dragging, allocate a cropped bitmap only on save.
            BoxWithConstraints(Modifier.fillMaxWidth().height(200.dp)) {
                val aspect = page.width.toFloat() / page.height
                val w = minOf(maxWidth, maxHeight * aspect)
                val h = w / aspect
                Box(Modifier.size(w, h).align(androidx.compose.ui.Alignment.Center)) {
                    Image(page.asImageBitmap(), "原始答卷", Modifier.fillMaxSize())
                    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                        val rect = androidx.compose.ui.geometry.Rect(
                            x.start * size.width, y.start * size.height,
                            x.endInclusive * size.width, y.endInclusive * size.height
                        )
                        drawContext.canvas.save()
                        drawContext.canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom,
                            androidx.compose.ui.graphics.ClipOp.Difference)
                        drawRect(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f))
                        drawContext.canvas.restore()
                        drawRect(Pine, rect.topLeft, rect.size, style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
                    }
                }
            }
            TextButton({ page = page.rotate(90) }) { Text("顺时针旋转 90°") }
            Text("左右范围")
            RangeSlider(x, { if (it.endInclusive - it.start >= 0.08f) x = it })
            Text("上下范围")
            RangeSlider(y, { if (it.endInclusive - it.start >= 0.08f) y = it })
        }
    }, confirmButton = {
        Button({ save(crop()) }, enabled = (x.endInclusive-x.start)*page.width >= 32 &&
            (y.endInclusive-y.start)*page.height >= 32) { Text("保留选区") }
    }, dismissButton = { TextButton(cancel) { Text("取消") } })
}

@Composable
internal fun AnswerPhotos(user: Account, course: JSONObject, enabled: Boolean,
                          onPending: (Boolean) -> Unit, reload: () -> Unit,
                          onText: ((String, Boolean) -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pages = remember { mutableStateListOf<Bitmap>() }
    var recognized by remember { mutableStateOf(false) }
    var editing by remember { mutableIntStateOf(-1) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var previewId by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var uploaded by remember { mutableStateOf(false) }
    val remote = course.optJSONArray("photos")
    var saved by remember(remote?.toString()) { mutableStateOf(remote?.rows().orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var capture by rememberSaveable { mutableStateOf<String?>(null) }
    val directory = File(context.cacheDir, "answers")
    fun load(uris: List<Uri>, temporary: File? = null) {
        if (uris.isEmpty()) return
        busy = true
        uploaded = false
        onPending(true)
        error = ""
        scope.launch {
            try {
                val added = withContext(Dispatchers.IO) {
                    uris.take(3 - pages.size).map { readPage(context.contentResolver, it) }
                }
                if (added.size < uris.size) error = "每题最多 3 页，请检查已选图片。"
                pages.addAll(added)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = "无法读取图片，请重新选择清晰的照片。"
                onPending(pages.isNotEmpty())
            } finally {
                temporary?.delete()
                busy = false
            }
        }
    }
    val gallery = rememberLauncherForActivityResult(PickMultipleVisualMedia(3)) { load(it) }
    val camera = rememberLauncherForActivityResult(TakePicture()) { ok ->
        capture?.let { name ->
            val file = File(directory, name)
            if (ok) load(listOf(Uri.fromFile(file)), file) else file.delete()
        }
        capture = null
    }
    val available = enabled && !busy && !recognized
    val configured = onText != null && course.optBoolean("vision_ready")
    // Reuse the receipt on a network retry, but not after editing the selection.
    val receipt = remember(pages.toList(), course.optInt("version")) { java.util.UUID.randomUUID().toString() }
    val canAdd = available && pages.size < 3
    if (onText != null && !configured) Text("照片可单独保存到课程。提交专项时只批改输入的文字。", color = Muted)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({
            try {
                directory.mkdirs()
                directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86400000 }
                    ?.forEach { it.delete() }
                val file = File.createTempFile("page", ".jpg", directory)
                capture = file.name
                camera.launch(FileProvider.getUriForFile(context, context.packageName + ".answers", file))
            } catch (_: Exception) {
                capture?.let { File(directory, it).delete() }
                capture = null
                error = "无法打开相机，请从相册选择。"
            }
        }, enabled = canAdd) { Text("拍照") }
        OutlinedButton({
            runCatching { gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                .onFailure { error = "无法打开相册。" }
        }, enabled = canAdd) { Text("相册") }
    }
    if (pages.size == 3 && !recognized) Text("已添加 3 页，移除一页后可继续添加。", color = Muted)
    pages.forEachIndexed { i, bmp ->
        Image(bmp.asImageBitmap(), "第 " + (i + 1) + " 页预览",
            Modifier.fillMaxWidth().height(154.dp).clickable(enabled = !busy) { previewId = null; preview = bmp })
        if (!recognized) Row {
            TextButton({ editing = i }, enabled = available) { Text("第 " + (i + 1) + " 页 · 裁剪旋转") }
            TextButton({
                pages.removeAt(i)
                onPending(pages.isNotEmpty())
                error = ""
            }, enabled = available) { Text("移除") }
        }
    }
    preview?.let { image ->
        Dialog({ preview = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var zoom by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
            Surface(Modifier.fillMaxSize(), color = Ink) {
                Box {
                    Image(image.asImageBitmap(), "双指缩放答卷", Modifier.fillMaxSize()
                        .pointerInput(image) {
                            detectTransformGestures { _, pan, scale, _ ->
                                zoom = (zoom * scale).coerceIn(1f, 5f)
                                val boundX = size.width * (zoom - 1) / 2
                                val boundY = size.height * (zoom - 1) / 2
                                offset = androidx.compose.ui.geometry.Offset(
                                    (offset.x + pan.x).coerceIn(-boundX, boundX),
                                    (offset.y + pan.y).coerceIn(-boundY, boundY))
                            }
                        }.graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = offset.x, translationY = offset.y))
                    Row(Modifier.safeDrawingPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button({ preview = null }) { Text("关闭预览") }
                        if (previewId != null) Button({ deleting = true }, enabled = enabled && !busy) { Text("删除照片") }
                    }
                }
            }
        }
    }
    if (editing in pages.indices) CropPage(pages[editing], { editing = -1 }) {
        pages[editing] = it
        editing = -1
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("删除已上传的照片？") },
        text = { Text("将从这门课程中永久移除，手机相册中的原图不受影响。") },
        dismissButton = { TextButton({ deleting = false }) { Text("取消") } },
        confirmButton = {
            TextButton({
                val id = requireNotNull(previewId)
                deleting = false
                preview = null
                busy = true
                error = ""
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            request(user.host, "courses/photos/remove", user.token,
                                JSONObject().put("id", id).toString(), java.util.UUID.randomUUID().toString())
                        }
                        saved = saved.filterNot { it.getString("id") == id }
                        uploaded = false
                        reload()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        error = "未能确认删除，请刷新后重试。"
                    } finally { busy = false }
                }
            }) { Text("确认删除") }
        })
    if (pages.isNotEmpty() && !recognized) {
        Text("请裁去姓名和学号。上传后仅本人可查看，不会发送给 AI。", color = Muted)
        Button({
            val selected = pages.toList()
            busy = true
            error = ""
            scope.launch {
                try {
                    val added = withContext(Dispatchers.IO) {
                        val payload = JSONObject().put("id", course.getString("id"))
                            .put("version", course.getInt("version"))
                            .put("source", if (onText == null) "chat" else "lesson")
                            .put("images", JSONArray(selected.map(::encodePage)))
                        request(user.host, "courses/photos", user.token, payload.toString(), receipt)
                            .getJSONArray("photos").rows()
                    }
                    saved = (saved + added).distinctBy { it.getString("id") }
                    pages.clear()
                    onPending(false)
                    uploaded = true
                    reload()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    error = when ((e as? ApiError)?.code) {
                        "PHOTO_QUOTA" -> "照片空间已满，请删除旧照片后重试。"
                        "STALE_VERSION" -> "课程已更新，请同步后重试。"
                        "INVALID_INPUT" -> "照片无法处理，请重新裁剪或拍摄。"
                        else -> "未能确认上传，请检查网络后重试。"
                    }
                } finally { busy = false }
            }
        }, enabled = available) { Text("上传照片（" + pages.size + "）") }
    }
    if (uploaded) Text("已上传到课程", color = Success)
    if (saved.isNotEmpty()) {
        Text("课程照片 · 点击查看", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            saved.asReversed().forEachIndexed { i, item ->
                val id = item.getString("id")
                val label = if (item.optString("source") == "lesson") "专项" else "聊天"
                OutlinedButton({
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            val image = withContext(Dispatchers.IO) {
                                val reply = request(user.host, "courses/photos/" + id, user.token)
                                val bytes = Base64.decode(reply.getString("image"), Base64.DEFAULT)
                                requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                            }
                            previewId = id
                            preview = image
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            error = "未能读取照片，请检查连接或刷新课程。"
                        } finally { busy = false }
                    }
                }, enabled = !busy) { Text(label + "照片 " + (saved.size - i)) }
            }
        }
    }
    if (recognized) {
        TextButton({
            pages.clear()
            recognized = false
        }) { Text("收起原图，保留识别文字") }
    } else if (configured && onText != null && pages.isNotEmpty()) {
        Text("请裁去姓名和学号。识别会把选区发给配置的视觉模型，应用后端不保存照片。请按解题顺序添加，最多 3 页。", color = Muted)
        Button({
            busy = true
            error = ""
            val selected = pages.toList()
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val payload = JSONObject().put("id", course.getString("id"))
                            .put("version", course.getInt("version"))
                            .put("images", JSONArray(selected.map(::encodePage)))
                        request(user.host, "courses/transcribe", user.token, payload.toString())
                    }
                    onText(result.getString("text"), result.getBoolean("uncertain"))
                    recognized = true
                    onPending(false)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    error = when ((e as? ApiError)?.code) {
                        "VISION_UNCONFIGURED" -> "未配置视觉模型，可移除照片后手动输入。"
                        "STALE_VERSION" -> "题目已更新，请返回主线同步。"
                        "VISION_BUSY" -> "上一批照片正在识别，请稍后再试。"
                        "INVALID_INPUT" -> "图片无法处理，请重新裁剪或拍摄。"
                        else -> "识别未完成，请重试或移除照片手动输入。未计分。"
                    }
                } finally { busy = false }
            }
        }, enabled = available) { Text("识别 " + pages.size + " 页") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
}
