package cn.mastery.study

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.*
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class P23Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    // Hold the second snapshot until the test has examined the screen mid-refresh.
    private val polling = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private lateinit var server: ServerSocket

    @Before fun open() {
        Assume.assumeTrue(BuildConfig.APPLICATION_ID.endsWith(".integration"))
        server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            var round = 0
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: java.net.SocketException) { break }
                client.use {
                    it.soTimeout = 5000
                    val reader = it.getInputStream().bufferedReader()
                    val path = reader.readLine().substringAfter("/api/v1/").substringBefore(' ')
                    var length = 0
                    while (true) {
                        val header = reader.readLine()
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                    }
                    repeat(length) { reader.read() }
                    val response = when (path) {
                        "auth/login" -> """{"user_id":"test-${server.localPort}","access_token":"test"}"""
                        "study" -> {
                            if (++round == 2) {
                                polling.countDown()
                                release.await(4, TimeUnit.SECONDS)
                            }
                            """{"session_id":"s","streak":$round,"drafts":[]}"""
                        }
                        "sessions/s" -> """{"goal_id":"english","state":"done"}"""
                        "reviews/due" -> """{"items":[]}"""
                        else -> error(path)
                    }
                    val headers = "HTTP/1.1 200 OK\r\nContent-Length: ${response.length}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().write((headers + response).toByteArray())
                }
            }
        }
        val store = StudyStore.shared(ui.activity)
        store.login("127.0.0.1:${server.localPort}", "test", "local-test", false)
        ui.runOnUiThread {
            ui.activity.setContent { StudyTheme { OnlineApp(store) {} } }
        }
        waitForStreak(1)
    }

    private fun waitForStreak(days: Int) {
        ui.waitUntil(10000) { ui.onAllNodesWithText("连续 $days 天").fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
    }

    @After fun close() {
        if (!::server.isInitialized) return
        release.countDown()
        server.close()
        StudyStore.shared(ui.activity).logout()
        ui.mainClock.autoAdvance = true
    }

    @Test fun fixedTabsDuringTransitions() {
        val tabs = listOf("今日", "学习", "复习", "我的")
        fun tab(name: String) = ui.onNode(hasText(name) and hasClickAction())
        val before = tabs.map { tab(it).fetchSemanticsNode().boundsInRoot }
        ui.mainClock.autoAdvance = false
        for (next in listOf("学习", "复习", "我的", "今日")) {
            tab(next).performClick()
            repeat(15) {
                ui.mainClock.advanceTimeByFrame()
                Assert.assertEquals(before, tabs.map { tab(it).fetchSemanticsNode().boundsInRoot })
            }
            tab(next).assertIsSelected()
        }
    }

    @Test fun pollingKeepsContentInPlaceAndInteractive() {
        val body = ui.onNodeWithText("新建任务")
        val before = body.fetchSemanticsNode().boundsInRoot
        ui.mainClock.autoAdvance = false
        ui.mainClock.advanceTimeBy(30100)
        Assert.assertTrue("No second snapshot requested", polling.await(2, TimeUnit.SECONDS))
        ui.mainClock.advanceTimeBy(64)
        Assert.assertEquals(before, body.fetchSemanticsNode().boundsInRoot)
        ui.onNodeWithText("新建课程").assertIsEnabled()
        release.countDown()
        ui.mainClock.autoAdvance = true
        waitForStreak(2)
        Assert.assertEquals(before, body.fetchSemanticsNode().boundsInRoot)
    }
}
