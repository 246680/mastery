package cn.mastery.study

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*

// backend/mobile_verify.py controls the service between process launches.
class OnlineTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Before fun isolated() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("p04") == "yes")
    }

    private fun see(label: String): SemanticsNodeInteraction {
        ui.waitUntil(20000) {
            ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        return ui.onNodeWithText(label, substring = true)
    }

    private fun tap(label: String) {
        val target = hasText(label, substring = true) and isEnabled() and hasClickAction()
        ui.waitUntil(20000) { ui.onAllNodes(target).fetchSemanticsNodes().size == 1 }
        ui.onNode(target).performScrollTo().performClick()
    }

    private fun login(name: String, register: Boolean) {
        see("用户名").performTextInput(name)
        see("密码").performTextInput("local-test-1234")
        if (register && BuildConfig.CLOUD_HOST.isNotEmpty()) {
            see("注册邀请码").performScrollTo().performTextInput("labOnlyP15")
        }
        if (register) tap("注册并登录") else ui.onNodeWithText("登录").performScrollTo().performClick()
    }

    private fun answer(label: String, value: String) {
        see(label).performTextInput(value)
        tap("提交回答")
    }

    @Test fun library() {
        login("libraryStudent", true)
        tap("私人资料库")
        val inst = InstrumentationRegistry.getInstrumentation()
        val resolver = inst.targetContext.contentResolver
        fun upload(name: String, mime: String, query: String, expected: String) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                    if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                    return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                }
            }
            try {
                resolver.openOutputStream(uri)!!.use { out -> inst.context.assets.open(name).use { it.copyTo(out) } }
                inst.addMonitor(monitor)
                tap("导入资料")
                see("$name · v1 · 可用").assertExists()
            } finally {
                inst.removeMonitor(monitor)
                resolver.delete(uri, null, null)
            }
            see("向资料提问").performScrollTo().performTextReplacement(query)
            tap("检索已选资料 · 1 份")
            tap("查看引用 1 · $name")
            see("引用段落").assertExists()
            see(expected).assertExists()
            if (name == "Guide.txt") {
                see("返回检索结果").performScrollTo()
                ui.waitForIdle()
                inst.targetContext.openFileOutput("citation.png", 0).use {
                    inst.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                tap("用此段生成测验")
                see("提交命题").performClick()
                see("命题已提交").assertExists()
                tap("用此段生成测验")
                ui.onNodeWithText("进阶难度").assertIsOff().performClick().assertIsOn()
                see("提交命题").performClick()
            }
            tap("返回检索结果")
        }
        upload("Guide.txt","text/plain","Where is orientation held?","Room 305")
        upload("Campus.pdf", "application/pdf", "Where is orientation held?", "Room 305")
        upload("Update.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Friday workshop", "11:00")
        upload("Note.txt", "text/plain", "签到地点", "星光礼堂")
        tap("返回今日")
        tap("退出账号")
    }

    private fun selectNode(index: Int) {
        fun find(view: android.view.View): android.webkit.WebView? {
            if (view is android.webkit.WebView) return view
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount)
                find(view.getChildAt(i))?.let { return it }
            return null
        }
        ui.runOnIdle {
            val web = checkNotNull(find(ui.activity.window.decorView))
            web.evaluateJavascript("document.querySelector('[data-index=\"$index\"]').click()", null)
        }
    }

    @Test fun generatedQuiz() {
        login("libraryStudent", false)
        tap("材料测验")
        see("生成失败，可练已发布库存题").assertExists()
        tap("Room 306")
        tap("提交材料答案")
        see("已生成错卡").assertExists()
        tap("定位讲义原段")
        see("原文定位").assertExists()
        tap("返回今日")
        tap("私人资料库")
        tap("思维导图 · Guide.txt")
        tap("独立复述")
        ui.onNodeWithText("采纳此项").assertDoesNotExist()
        see("我的空白大纲").performTextInput("effect 永远是名词")
        tap("提交大纲")
        see("当前语境").assertExists()
        see("导图就绪").assertExists()
        tap("定位原文 · 第 5 段")
        see("▶ Use effect").assertExists()
        tap("采纳此项")
        see("第 2 版").assertExists()
        see("节点内容").performTextReplacement("effect here means result")
        tap("保存改写")
        see("第 3 版").assertExists()
        tap("撤销上次修改")
        see("第 4 版").assertExists()
        tap("查看原稿")
        see("原稿 · 只读").assertExists()
        ui.onNodeWithText("effect 永远是名词").assertExists()
        tap("返回修订版")
        tap("切换导图")
        tap("生成或打开资料图")
        see("6 个节点").assertExists()
        see("导图就绪").assertExists()
        tap("折叠")
        see("分支已折叠").assertExists()
        tap("展开")
        see("分支已展开").performScrollTo()
        val inst = InstrumentationRegistry.getInstrumentation()
        Thread.sleep(600)
        inst.targetContext.openFileOutput("map.png",0).use {
            inst.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG,100,it)
        }
        selectNode(4)
        see("节点 5 ·").assertExists()
        tap("定位原文 · 第 5 段")
        see("▶ Use effect").assertExists()
        tap("返回今日")
        tap("记忆卡 ·")
        tap("Guide.txt")
        tap("翻面查看")
        see("Room 305").assertExists()
    }

    @Test fun mapOffline() {
        tap("思维导图")
        tap("Guide.txt · 复述图")
        see("显示上次保存").assertExists()
        see("导图就绪").assertExists()
        see("第 4 版").assertExists()
        ui.onNodeWithText("保存改写").assertDoesNotExist()
    }

    @Test fun mapForgot() {
        tap("记忆卡 ·")
        tap("Guide.txt")
        tap("翻面查看")
        tap("忘记了")
        see("先回忆").assertExists()
    }

    @Test fun mapRetest() {
        tap("记忆卡 ·")
        tap("Guide.txt")
        tap("翻面查看")
        tap("忘记了")
        tap("已重学")
        see("takes place in ___").assertExists()
        see("复测答案").performTextInput("Room 305")
        tap("提交复测")
        see("实测正确").assertExists()
        tap("返回今日")
        tap("退出账号")
    }

    @Test fun interview() {
        login("planner", true)
        tap("制定学习地图")
        answer("目标", "Write an email")
        see("你目前能独立完成").assertExists()
        tap("暂停学习")
    }

    @Test fun plan() {
        tap("继续顾问访谈")
        answer("基础", "Beginner")
        answer("每日分钟", "20")
        see("设备限制").assertExists()
        tap("跳过这一步")
        see("小测").assertExists()
        tap("changes")
        tap("编辑模块 1")
        see("模块名称").performTextReplacement("Email basics")
        tap("保存模块")
        see("1. Email basics").assertExists()
        tap("确认学习地图")
        see("导图就绪").assertExists()
        tap("折叠")
        see("分支已折叠").assertExists()
        tap("展开")
        see("分支已展开").assertExists()
        selectNode(2)
        see("已定位模块 3").assertExists()
        tap("记录任务完成")
        see("已完成 1 / 6").assertExists()
        see("每天分钟数").performTextReplacement("10")
        tap("重排时间")
        tap("确认学习地图")
        see("已启用第 2 版").assertExists()
        see("1. Email basics").assertExists()
        tap("返回今日")
        tap("退出账号")
    }

    @Test fun tutor() {
        login("planner", false)
        tap("英语训练")
        tap("导师引导")
        tap("effect")
        tap("申请线索")
        tap("再给一条线索")
        tap("查看解析")
        see("用自己的话复述").performTextInput("effect always noun")
        tap("提交复述")
        see("请修正").assertExists()
    }

    @Test fun exam() {
        tap("继续英语训练")
        see("用自己的话复述").performTextReplacement("may takes the base form affect meaning influence")
        tap("提交复述")
        tap("effect")
        tap("继续下一题")
        tap("starts")
        tap("继续下一题")
        tap("affect")
        see("补练句法").assertExists()
        tap("更正归因")
        tap("近形词混淆")
        tap("补练辨义")
        tap("effect")
        see("本轮任务已完成").assertExists()
        tap("结束本轮并选词库")
        val cet = InstrumentationRegistry.getArguments().getString("cet") == "yes"
        tap(if (cet) "CET4" else "示例")
        tap(if (cet) "感动" else "影响")
        tap("继续下一题")
        see("英文拼写").performTextInput("efect")
        tap("提交拼写")
        tap("继续下一题")
        tap("affect")
        tap("加练拼写")
        see("英文拼写").performTextInput("affect")
        tap("提交拼写")
        see("本轮任务已完成").assertExists()
        tap("返回今日")
        tap("退出账号")
    }

    @Test fun mailDraft() {
        login("planner", false)
        tap("改期邮件实战")
        ui.onNodeWithText("志愿者 Alex").assertDoesNotExist()
        see("独立初稿").assertExists()
        ui.onNodeWithText("英文初稿").performTextInput("Dear volunteers, our event moved from Wednesday to Friday at the same venue. Please reply.")
        tap("提交英文初稿")
        see("最迟什么时候").assertExists()
        see("回复志愿者").performTextInput("Before Thursday.")
        tap("提交回复")
        see("不能上网").assertExists()
    }

    @Test fun mailReview() {
        tap("继续改期邮件")
        tap("请求思路提示")
        see("已使用提示").assertExists()
        see("回复志愿者").performTextInput("Call me on Wednesday.")
        tap("提交回复")
        see("修订通知").assertExists()
        ui.onNodeWithText("英文修订稿").performTextReplacement("Dear volunteers, our event moved from Wednesday to Friday at the same venue. Please call me before Thursday to confirm whether you can attend.")
        tap("提交英文修订稿")
        see("初稿对照").assertExists()
        tap("查看初稿")
        see("需核对 · 志愿者须在周四前确认").assertExists()
        tap("查看第 2 版")
        tap("质疑语言依据")
        see("质疑理由").performTextInput("Please check my wording.")
        tap("记录质疑")
        see("待人工复核").assertExists()
        tap("返回今日")
        tap("退出账号")
    }

    @Test fun firstRun() {
        login("studentA", true)
        tap("开始学习")
        tap("影响")
        tap("提交答案")
        tap("下一题")
        tap("给我一点提示")
        see("先看 may").assertExists()
        tap("暂停学习")
    }

    @Test fun weekStart() {
        login("weekSample", true)
        tap("七日复测")
        tap("已知情，自愿参加")
        see("已参加。").assertExists()
        tap("返回今日")
        tap("开始学习")
        tap("影响")
        tap("提交答案")
        tap("下一题")
        tap("effect")
        tap("提交答案")
        see("你的选择  effect").assertExists()
        tap("完成练习")
        tap("七日复测")
        see("等待开放").assertExists()
        ui.onNodeWithText("提交七日答案").assertDoesNotExist()
        tap("返回今日")
        tap("退出账号")
    }

    @Test fun weekTransfer() {
        login("weekSample",false)
        tap("七日复测 · 有待答任务")
        see("同技能新题").assertExists()
        ui.onNodeWithText("affect").performScrollTo().performClick()
        tap("提交七日答案")
        see("原题重做").assertExists()
        tap("查看提示")
        see("已用提示").assertExists()
    }

    @Test fun weekOriginal() {
        tap("七日复测 · 有待答任务")
        see("已用提示").assertExists()
        ui.onNodeWithText("affect").performScrollTo().performClick()
        tap("提交七日答案")
        see("新题 · 独立答对").assertExists()
        see("原题 · 提示后答对").assertExists()
        tap("难度合适")
        see("已反馈 · 难度合适").assertExists()
    }

    @Test fun pilotAnswer() {
        tap("继续学习")
        see("先看 may").assertExists()
        tap("effect")
        tap("提交答案")
        see("你的选择  effect").assertExists()
    }

    @Test fun pilotNextDay() {
        login("studentA", false)
        tap("开始复测")
        see("到期复测").assertExists()
        ui.onNodeWithText("affect").performScrollTo().performClick()
        tap("提交答案")
        see("本次记为复练").assertExists()
        tap("完成练习")
        see("暂无到期复习").assertExists()
    }

    @Test fun pilotRestore() {
        login("studentA", false)
        tap("错因卡  ·  1 张")
        see("原答  effect").assertExists()
        see("下次复习").assertExists()
        tap("返回今日")
        tap("私人资料库")
        see("Guide.txt · v1 · 可用").assertExists()
        ui.onNode(isToggleable() and hasAnySibling(hasText("Guide.txt · v1 · 可用"))).performClick()
        see("向资料提问").performScrollTo().performTextReplacement("Where is orientation held?")
        tap("检索已选资料 · 1 份")
        tap("查看引用 1 · Guide.txt")
        see("引用段落").assertExists()
        see("Room 305").assertExists()
    }

    @Test fun loseResponse() {
        tap("继续学习")
        see("先看 may").assertExists()
        tap("effect")
        tap("提交答案")
        see("离线只读").assertExists()
    }

    @Test fun offlineRestart() {
        see("离线只读").assertExists()
        tap("查看缓存题目")
        see("The delay").assertExists()
        see("提交答案").assertIsNotEnabled()
    }

    @Test fun recovered() {
        see("今天的任务做完了").assertExists()
        see("暂无到期复习").assertExists()
        tap("错因卡  ·  1 张")
        see("原答  effect").assertExists()
        tap("返回今日")
        tap("退出账号")
        login("studentB", true)
        see("错因卡  ·  0 张").assertExists()
        ui.onNodeWithText("查看上次反馈").assertDoesNotExist()
        tap("退出账号")
        login("studentA", false)
        see("错因卡  ·  1 张").assertExists()
    }

    @Test fun memory() {
        tap("退出账号")
        login("planner", false)
        tap("记忆卡 ·")
        see("导出全部").assertExists()
        tap("· spell ·")
        tap("翻面查看")
        tap("独立答对")
        see("第 1 档").assertExists()
        tap("编辑问答")
        see("卡片正面").performTextReplacement("Spell the verb for influence.")
        tap("保存问答")
        see("先回忆").assertExists()
        tap("暂停提醒")
        tap("恢复提醒")
        see("暂停提醒").assertExists()
        tap("交给 Anki")
        see("确认交接").performClick()
        see("外部进度未知").assertExists()
        tap("切回应用")
        see("复测答案").performTextInput("affect")
        tap("提交复测")
        see("实测正确").assertExists()
        val store = StudyStore(InstrumentationRegistry.getInstrumentation().targetContext)
        val rows = store.exportCards(store.account()!!).trimEnd().lines().map { it.split('\t') }
        Assert.assertTrue(rows.all { it.size == 5 })
        Assert.assertTrue(rows.any { it[1] == "Spell the verb for influence." })
        tap("全部记忆卡")
        tap("· syntax ·")
        tap("翻面查看")
        tap("忘记了")
        see("先回忆").assertExists()
        ui.waitUntil(20000) { ui.onAllNodesWithText("翻面查看").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun relearn() {
        tap("记忆卡 ·")
        tap("· syntax ·")
        tap("翻面查看")
        tap("忘记了")
        tap("已重学")
        see("复测答案").performTextInput("leave")
        tap("提交复测")
        see("实测正确").assertExists()
    }

    @Test fun review() {
        tap("开始复测")
        see("到期复测").assertExists()
        see("The delay").assertExists()
        ui.onNodeWithText("affect").performScrollTo().performClick()
        tap("提交答案")
        see("本次记为复练").assertExists()
        tap("完成练习")
        see("暂无到期复习").assertExists()
    }
}
