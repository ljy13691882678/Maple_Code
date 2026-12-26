package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.question.UserQuestionReply
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.SubagentModelChoice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentDispatchReviewTest {
    private val initial = AgentModelClient.ModelConfig(
        providerId = "a", providerName = "Relay A", baseUrl = "https://example.invalid/v1",
        apiKey = "not-for-preview", model = "same-sol", systemPrompt = "not-for-preview",
        reasoningEffort = ReasoningEffort.HIGH,
    )
    private val candidates = listOf(
        SubagentDispatchReview.Route("a", "a-sol", "Relay A / Sol", listOf(ReasoningEffort.DEFAULT, ReasoningEffort.HIGH)),
        SubagentDispatchReview.Route("b", "b-sol", "Relay B / Sol", listOf(ReasoningEffort.DEFAULT, ReasoningEffort.LOW)),
    )
    private fun call(id: String, args: JSONObject = JSONObject()): AgentModelClient.ToolCall =
        AgentModelClient.ToolCall(id, AgentSubagentToolCatalog.TOOL_NAME,
            args.put("prompt", "Work on the selected file").put("description", "Patch $id").toString())

    @Test fun confirmationAppliesEditsToMatchingCallsAndRetainsTheReviewedDefault() {
        val first = call("first")
        val second = call("second", JSONObject().put("run_in_background", true))
        val review = SubagentDispatchReview(candidates, listOf(first, second)) { initial }
        val question = review.questionnaire.questions.first()
        assertTrue(question.options.first().label.contains("Relay A"))
        assertTrue(question.options.first().label.contains("High"))
        assertTrue(review.questionnaire.questions.all { "not-for-preview" !in it.toString() })
        val approved = requireNotNull(review.approvedCalls(listOf(
            UserQuestionReply("task_1", listOf("use"), ""),
            UserQuestionReply("task_2", emptyList(), "b | b-sol | low"),
        )))
        assertEquals(listOf("first", "second"), approved.map { it.id })
        assertEquals(initial, approved.first().subagentExpectedConfig)
        val args = JSONObject(approved.last().argumentsJson)
        assertEquals(SubagentModelChoice("b", "b-sol", ReasoningEffort.LOW), AgentSubagentToolCatalog.modelChoice(args))
        assertTrue(args.getBoolean("run_in_background"))
        assertTrue(approved.none { it.subagentApproved })
    }

    @Test fun cancellationAndUnsupportedExplicitEffortNeverReleaseTheBatch() {
        val review = SubagentDispatchReview(candidates, listOf(call("first"), call("second"))) { initial }
        val keep = UserQuestionReply("task_1", listOf("use"), "")
        assertNull(review.approvedCalls(listOf(keep, UserQuestionReply("task_2", listOf("cancel"), ""))))
        assertThrows(IllegalArgumentException::class.java) {
            review.approvedCalls(listOf(keep, UserQuestionReply("task_2", emptyList(), "b | b-sol | high")))
        }
        assertThrows(IllegalArgumentException::class.java) { review.approvedCalls(listOf(keep)) }
    }

    @Test fun resumeCannotChangeTheApprovedRoute() {
        val review = SubagentDispatchReview(candidates, listOf(call("first", JSONObject().put("resume", "sub_1")))) { initial }
        assertEquals(listOf("use", "cancel"), review.questionnaire.questions.single().options.map { it.id })
        assertThrows(IllegalArgumentException::class.java) {
            review.approvedCalls(listOf(UserQuestionReply("task_1", emptyList(), "a | a-sol | high")))
        }
    }
}
