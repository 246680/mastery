package cn.mastery.study

import org.junit.Assert.*
import org.junit.Test

class FeedbackTest {
    @Test fun credentials() {
        for(invalid in listOf("        ","1234567 ","1234567","a".repeat(257))) assertNotEquals("",passwordError(invalid))
        assertEquals("",passwordError("12345678"))
        assertEquals("",passwordError("😀".repeat(8)))
        assertEquals("",passwordError("z".repeat(256)))
        assertNotEquals("",nicknameError("名".repeat(25)))
        assertEquals("",nicknameError(""))
        assertEquals("",nicknameError("新昵称"))
    }
    @Test fun tasks() {
        assertTrue(similarGoal("备考并通过大学英语四级考试","通过大学英语四级考试"))
        assertTrue(similarGoal("Excel 数据透视表","excel数据透视表"))
        assertFalse(similarGoal("英语四级","宿舍评比"))
    }
    @Test fun refresh() {
        assertTrue(quizFeedback(true,3).contains("3 道题"))
        assertEquals("题库已是最新",quizFeedback(false,1))
        assertTrue(quizFeedback(false,0,"连接超时").contains("超时"))
        assertTrue(quizFeedback(false,0,"网络异常").contains("失败"))
    }
}
