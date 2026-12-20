package cn.mastery.study

import java.util.UUID

data class Option(val id: String, val text: String)

data class Question(
    val sessionId: String, val version: Int, val attemptToken: String,
    val itemVersionId: String, val skill: String, val prompt: String,
    val options: List<Option>, val hints: List<String>
)

data class Submission(val attemptToken: String, val expectedVersion: Int, val optionId: String)

data class Feedback(
    val attemptId: String, val itemVersionId: String, val submittedText: String,
    val correctOptionId: String, val correct: Boolean, val explanation: String,
    val credit: String, val hintLevel: Int, val dueAt: Long?
)

data class Lesson(
    val index: Int = 0,
    val version: Int = 1,
    val token: String = UUID.randomUUID().toString(),
    val hints: Int = 0,
    val selected: String? = null,
    val results: List<Feedback> = emptyList(),
    val feedback: Boolean = false,
    val reviewing: String? = null,
    val offset: Long = 0
) {
    val initial get() = results.take(2)
    val completed get() = initial.size == 2
    val proven get() = results.any { it.itemVersionId.startsWith("new") && it.correct && it.credit == "independent" }
    val mistakes get() = initial.filterNot { it.correct }
    fun due(now: Long) = mistakes.filter { original ->
        val latest = results.last { it.itemVersionId.removePrefix("new") == original.itemVersionId }
        latest.dueAt?.let { it <= now } == true
    }
}

interface LearningRepository {
    fun question(state: Lesson): Question
    fun hint(state: Lesson): Lesson
    fun submit(state: Lesson, answer: Submission, now: Long): Lesson
}

private data class Exercise(
    val id: String, val skill: String, val prompt: String, val choices: List<String>,
    val key: String, val clues: List<String>, val explanation: String
)

class SampleRepository : LearningRepository {
    private val meaning = listOf("它描述一件事对另一件事的作用。", "想想天气会怎样改变出行计划。")
    private val grammar = listOf("先看 may 后面需要哪类词。", "此处需要表示“影响”的动词原形。")
    private val words = listOf("affect", "effect", "affected", "affecting")
    private val items = listOf(
        Exercise("q1-v1", "recognition", "affect 作动词时常见的含义是什么？",
            listOf("影响", "抵达", "借用", "等待"), "1", meaning, "这里考查 affect 作动词时的常见义。"),
        Exercise("q2-v1", "context_choice", "The delay may ___ attendance.",
            words, "1", grammar, "此处表示影响，may 后接动词原形 affect。"),
        Exercise("newq1-v1", "recognition", "Noise can affect sleep.\n这里的 affect 是什么意思？",
            listOf("推迟", "等待", "影响", "借用"), "3", meaning, "噪音会影响睡眠。这里的 affect 表示影响。"),
        Exercise("newq2-v1", "context_choice", "Heavy rain may ___ our travel plans.",
            listOf("affected", "effect", "affecting", "affect"), "4", grammar, "may 后用动词原形 affect，表示大雨可能影响出行计划。")
    )

    private fun exercise(state: Lesson) = state.reviewing?.let { id ->
        items.first { it.id == id }
    } ?: items[state.index]

    override fun question(state: Lesson): Question {
        val item = exercise(state)
        return Question(if (state.reviewing == null) "sA" else "review-${state.token}",
            state.version, state.token, item.id, item.skill, item.prompt,
            item.choices.mapIndexed { i, text -> Option((i + 1).toString(), text) },
            item.clues.take(state.hints))
    }

    override fun hint(state: Lesson): Lesson {
        if (state.feedback || state.hints >= 2) return state
        return state.copy(hints = state.hints + 1, version = state.version + 1)
    }

    override fun submit(state: Lesson, answer: Submission, now: Long): Lesson {
        if (state.feedback || state.token != answer.attemptToken || state.version != answer.expectedVersion) return state
        val item = exercise(state)
        val chosen = question(state).options.single { it.id == answer.optionId }
        val correct = chosen.id == item.key
        val credit = when {
            state.results.any { it.itemVersionId == item.id } -> "practice_only"
            state.hints > 0 -> "assisted"
            else -> "independent"
        }
        val due = when {
            !correct -> now + 600_000
            state.reviewing != null && credit != "independent" -> now + 86_400_000
            else -> null
        }
        val result = Feedback(state.token, item.id, chosen.text, item.key, correct,
            item.explanation, credit, state.hints, due)
        return state.copy(results = state.results + result, feedback = true, version = state.version + 1)
    }
}

fun Lesson.next(reviewId: String? = null) = copy(
    index = initial.size.coerceAtMost(1), reviewing = reviewId,
    token = UUID.randomUUID().toString(), version = if (reviewId == null) version else 1,
    selected = null, hints = 0, feedback = false
)
