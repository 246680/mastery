package cn.mastery.study

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class StudyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun tap(text: String) {
        ui.onNodeWithText(text).performScrollTo().performClick()
    }
    private fun tool(name: String) {
        tap("演示工具")
        ui.onNodeWithText(name).performClick()
    }
    private fun first() {
        tap("本地演示")
        tool("重置本地样例")
        tap("开始学习")
        tap("影响")
        tap("提交答案")
        tap("下一题")
    }

    @Test fun wrongThenNewQuestion() {
        first()
        tap("effect")
        tap("暂停学习")
        ui.activityRule.scenario.recreate()
        tap("本地演示")
        tool("模拟提交失败")
        tap("继续学习")
        tap("提交答案")
        tap("重试提交")
        tap("查看错因卡")
        ui.onNodeWithText("首次选择  effect").assertExists()
        tap("回到今日任务")
        ui.onNodeWithText("暂无到期复习").assertExists()
        tool("推进一天")
        tap("开始复测")
        tap("affect")
        tap("提交答案")
        tap("完成练习")
        ui.onNodeWithText("已在新题中独立答对").assertExists()
    }

    @Test fun assisted() {
        first()
        tap("给我一点提示")
        tap("affect")
        tap("提交答案")
        ui.onNodeWithText("使用过提示，记为辅助练习").assertExists()
        tap("完成练习")
        ui.onNodeWithText("新题独立答对记录待积累").assertExists()
    }
}
