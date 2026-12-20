package cn.mastery.study

import org.junit.Assert.*
import org.junit.Test

class LessonTest {
    private val repo = SampleRepository()
    private fun Lesson.choose(id: String, now: Long = 0) =
        repo.submit(this, Submission(token, version, id), now)

    @Test fun hintAndVersion() {
        val second = Lesson().choose("1").next()
        assertEquals(2, second.version)
        val hinted = repo.hint(second)
        assertEquals(3, hinted.version)
        assertEquals(hinted, repo.submit(hinted, Submission(second.token, 2, "1"), 0))
        val result = hinted.choose("1")
        assertEquals("assisted", result.results.last().credit)
        assertEquals(4, result.version)
        assertTrue(result.mistakes.isEmpty())
        assertFalse(result.proven)
    }

    @Test fun wrongAnswerAndDelayedTransfer() {
        val done = Lesson().choose("1").next().choose("2")
        assertEquals(done, done.choose("2"))
        assertTrue(done.completed)
        assertFalse(done.proven)
        assertEquals("effect", done.mistakes.single().submittedText)
        assertTrue(done.due(599999).isEmpty())
        assertEquals("q2-v1", done.due(600000).single().itemVersionId)
        val repeat = done.next("q2-v1").choose("1",600000)
        assertEquals("practice_only", repeat.results.last().credit)
        assertFalse(repeat.proven)
        val transfer = done.next("newq2-v1").choose("4",86400000)
        assertTrue(transfer.proven)
        assertTrue(transfer.due(86400000).isEmpty())
    }

    @Test fun twoMistakesAndHintCap() {
        val first = repo.hint(repo.hint(repo.hint(Lesson())))
        assertEquals(2, first.hints)
        val done = first.choose("2").next().choose("3")
        assertEquals(2, done.due(86400000).size)
        val revised = done.next("newq1-v1").choose("3",86400000)
        assertEquals("q2-v1", revised.due(86400000).single().itemVersionId)
    }
}
