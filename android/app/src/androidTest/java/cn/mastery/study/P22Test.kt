package cn.mastery.study

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask

class P22Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var submitted = ""
    private val input = hasSetTextAction()
    private fun tap(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()

    // Replace the system camera and picker. No access to the phone's media library.
    private val fake = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                        input: I, options: ActivityOptionsCompat?) {
                val activity = ui.activity
                val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                val jpeg = android.util.Base64.decode(encodePage(bitmap), android.util.Base64.DEFAULT)
                if (contract is ActivityResultContracts.TakePicture) {
                    val intent = contract.createIntent(activity, input as Uri)
                    val uri = requireNotNull(intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
                    requireNotNull(activity.contentResolver.openOutputStream(uri)).use { it.write(jpeg) }
                    dispatchResult(requestCode, Activity.RESULT_OK, null)
                } else {
                    val file = java.io.File(activity.cacheDir, "synthetic.jpg")
                    file.writeBytes(jpeg)
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
                }
            }
        }
    }

    private fun open(kind: String, port: Int = 1, vision: Boolean = true) {
        Assume.assumeTrue(BuildConfig.APPLICATION_ID.endsWith(".integration"))
        val lesson = JSONObject().put("question", "求和").put("minutes", 5).put("kind", kind)
            .put("concept", "加法").put("example", if (kind == "work") "$1+1=2$" else "例题")
            .put("options", JSONArray(listOf("选项甲", "选项乙"))).put("unit", "m")
        val course = JSONObject().put("id", "synthetic").put("version", 4)
            .put("lesson", lesson).put("vision_ready", vision)
        val user = Account("127.0.0.1:" + port, "test", "test", "test")
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides fake) {
                    DailyLesson(user, course, true, "", { action, value, _ ->
                        submitted = action + "/" + value
                    }, close = {})
                }
            }
        }
    }

    @Test fun number() {
        open("numeric")
        ui.onNodeWithText("提交专项").assertIsNotEnabled()
        ui.onNode(input).performScrollTo().performTextInput("4.5")
        ui.onNode(input).assertTextContains("4.5")
        ui.onNodeWithText("提交专项").assertIsEnabled()
        ui.onNodeWithText("提交专项").performClick()
        ui.runOnIdle { Assert.assertEquals("check/4.5", submitted) }
    }

    @Test fun choice() {
        open("choice")
        ui.onNodeWithText("提交专项").assertIsNotEnabled()
        tap("选项乙")
        ui.onNodeWithText("提交专项").performClick()
        ui.runOnIdle { Assert.assertEquals("check/B", submitted) }
    }

    @Test fun photosWithoutVisionAllowManualAnswer() {
        open("text", vision = false)
        ui.onNodeWithText("拍照").assertIsEnabled()
        tap("拍照")
        waitPage(1)
        tap("相册")
        waitPage(2)
        ui.onNodeWithText("识别 2 页").assertDoesNotExist()
        ui.onNodeWithText("提交专项").assertIsNotEnabled()
        tap("第 1 页 · 裁剪旋转")
        ui.onNodeWithText("保留选区").performClick()
        ui.onNode(input).assertIsEnabled().performScrollTo().performTextReplacement("1+1=2")
        ui.onNodeWithText("提交专项").assertIsEnabled().performClick()
        ui.runOnIdle { Assert.assertEquals("check/1+1=2", submitted) }
    }

    private fun waitPage(page: Int) = ui.waitUntil(10000) {
        ui.onAllNodesWithContentDescription("第 $page 页预览").fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun uploadToPrivateCourse() {
        Assume.assumeTrue(BuildConfig.APPLICATION_ID.endsWith(".integration"))
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("photoServer") == "yes")
        val host = "127.0.0.1:8024"
        val name = "Photo" + System.currentTimeMillis()
        val credentials = JSONObject().put("username", name).put("password", "local-test-1234").toString()
        request(host, "auth/register", body = credentials)
        val login = request(host, "auth/login", body = credentials)
        val user = Account(host, name, login.getString("user_id"), login.getString("access_token"))
        val id = java.util.UUID.randomUUID().toString()
        val draft = JSONObject().put("id", id).put("version", 0).put("action", "draft")
        request(host, "courses/turns", user.token, draft.toString(), id)
        fun read() = request(host, "study", user.token).getJSONArray("drafts").getJSONObject(0)
        fun show(course: JSONObject) {
            ui.runOnUiThread {
                ui.activity.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides fake) {
                        GoalChat(user, id, emptyList(), {}, mutableMapOf(), course, false, false,
                            false, true, "", {}, {}, { _, _, _ -> error("Unexpected AI turn") }, {})
                    }
                }
            }
            val count = course.getJSONArray("photos").length()
            val label = if (count == 0) "照片" else "照片 $count"
            waitText(label)
            ui.onNodeWithText(label).performClick()
        }
        show(read())
        tap("拍照")
        waitPage(1)
        tap("上传照片（1）")
        waitText("已上传到课程")
        ui.onNodeWithContentDescription("返回聊天").performClick()
        val synced = read()
        Assert.assertEquals(1, synced.getJSONArray("photos").length())
        Assert.assertEquals(1, synced.getInt("version"))
        show(synced)
        tap("聊天照片 1")
        waitText("删除照片")
        ui.onNodeWithText("删除照片").performClick()
        ui.onNodeWithText("确认删除").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("聊天照片 1").fetchSemanticsNodes().isEmpty() }
        Assert.assertEquals(0, read().getJSONArray("photos").length())
    }

    @Test fun confirmHandwriting() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 40000
            val responder = FutureTask {
                server.accept().use { socket ->
                    socket.soTimeout = 8000
                    val reader = socket.getInputStream().bufferedReader()
                    check(reader.readLine().startsWith("POST /api/v1/courses/transcribe "))
                    var count = 0
                    while (true) {
                        val header = reader.readLine()
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", true)) count = header.substringAfter(':').trim().toInt()
                    }
                    val payload = CharArray(count)
                    reader.readFullyForTest(payload)
                    val pages = JSONObject(String(payload)).getJSONArray("images")
                    val body = """{"text":"1+1=[?]","uncertain":true}"""
                    val headers = "HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write((headers + body).toByteArray())
                    pages.length()
                }
            }
            Thread(responder).start()
            open("work", server.localPort)
            tap("查看例题")
            ui.waitUntil(10000) {
                ui.onAllNodesWithContentDescription("数学公式 · $1+1=2$").fetchSemanticsNodes().isNotEmpty()
            }
            tap("拍照")
            waitText("识别 1 页")
            ui.onNodeWithText("写下你的解法").assertIsNotEnabled()
            ui.onNodeWithContentDescription("第 1 页预览").performScrollTo().performClick()
            ui.onNodeWithText("关闭预览").performClick()
            tap("第 1 页 · 裁剪旋转")
            tap("顺时针旋转 90°")
            ui.onNodeWithText("保留选区").performClick()
            tap("相册")
            waitText("识别 2 页")
            tap("识别 2 页")
            waitText("已核对，按以上文字批改")
            Assert.assertEquals(2, responder.get())
            ui.onNodeWithText("提交专项").assertIsNotEnabled()
            ui.onNode(input).performScrollTo().performTextReplacement("1+1=2")
            ui.onNodeWithText("提交专项").assertIsNotEnabled()
            ui.onNode(isToggleable()).performScrollTo().performClick()
            ui.onNodeWithText("提交专项").performClick()
            ui.runOnIdle { Assert.assertEquals("check/1+1=2", submitted) }
        }
    }

    private fun waitText(label: String) = ui.waitUntil(10000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun java.io.Reader.readFullyForTest(buffer: CharArray) {
        var offset = 0
        while (offset < buffer.size) {
            val n = read(buffer, offset, buffer.size - offset)
            check(n > 0)
            offset += n
        }
    }
}
