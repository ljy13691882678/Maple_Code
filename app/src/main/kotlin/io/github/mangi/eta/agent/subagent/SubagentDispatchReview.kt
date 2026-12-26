package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.question.UserQuestion
import io.github.mangi.eta.agent.question.UserQuestionOption
import io.github.mangi.eta.agent.question.UserQuestionReply
import io.github.mangi.eta.agent.question.UserQuestionnaire
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.SubagentModelChoice
import org.json.JSONObject

/** One review for a consecutive batch. The original tool calls never carry an approval credential. */
internal class SubagentDispatchReview(
    private val candidates: List<Route>,
    proposed: List<AgentModelClient.ToolCall>,
    preview: (AgentModelClient.ToolCall) -> AgentModelClient.ModelConfig,
) {
    internal data class Route(
        val providerId: String,
        val modelId: String,
        val label: String,
        val efforts: List<ReasoningEffort>,
    )

    private data class Task(
        val call: AgentModelClient.ToolCall,
        val args: JSONObject,
        val question: UserQuestion,
        val alternatives: Map<String, SubagentModelChoice>,
        val originalConfig: AgentModelClient.ModelConfig,
    )

    init {
        require(proposed.size in 1..UserQuestionnaire.MAX_QUESTIONS)
        require(proposed.all { it.id.isNotBlank() && it.name == AgentSubagentToolCatalog.TOOL_NAME })
        require(proposed.map { it.id }.distinct().size == proposed.size)
    }

    private val tasks = proposed.mapIndexed { index, call ->
        val args = JSONObject(call.argumentsJson)
        val current = AgentSubagentToolCatalog.modelChoice(args)
        val config = preview(call)
        val resume = args.optString("resume").isNotBlank()
        val title = args.optString("description").trim().take(120)
        val prompt = args.optString("prompt").trim()
        require(title.isNotEmpty() && prompt.isNotEmpty())
        val target = current?.let { choice ->
            requireNotNull(candidates.singleOrNull { it.providerId == choice.providerId && it.modelId == choice.modelId })
                .also { route -> require(choice.reasoningEffort == null || choice.reasoningEffort in route.efforts) }
        }
        val configured = "${config.providerName} / ${config.modelDisplayName.ifBlank { config.model }} · ${config.effectiveReasoningEffort.displayName}"
        val label = if (resume) text(R.string.maple_dispatch_resume, "Resume %1\$s", configured).take(125)
            else configured.take(125)
        val brief = buildString {
            append(text(R.string.maple_dispatch_question, "Review task %1\$s: %2\$s", (index + 1).toString(), title))
            append("\n").append(prompt.take(560))
            if (prompt.length > 560) append("…")
            if (!resume) append("\n").append(text(R.string.maple_dispatch_custom,
                "To enter any configured route: provider_id | model_id | effort."))
        }.take(1_000)
        val alternatives = if (resume) emptyList() else (listOfNotNull(target) + candidates)
            .distinctBy { it.providerId to it.modelId }
            .take(3)
            .flatMap { route ->
                val efforts = if (route == target) route.efforts.filter { it != current?.reasoningEffort } else route.efforts
                listOfNotNull(efforts.firstOrNull { it == ReasoningEffort.DEFAULT } ?: efforts.firstOrNull(),
                    efforts.firstOrNull { it == ReasoningEffort.HIGH } ?: efforts.firstOrNull { it != ReasoningEffort.DEFAULT })
                    .distinct().map { SubagentModelChoice(route.providerId, route.modelId, it) to "${route.label} · ${it.displayName}" }
            }.take(6)
        val use = text(R.string.maple_dispatch_use, "Use: %1\$s", label)
        val cancel = text(R.string.maple_dispatch_cancel, "Cancel this batch")
        Task(call, args, UserQuestion(
            id = "task_${index + 1}", question = brief, allowCustomAnswer = !resume,
            options = listOf(UserQuestionOption("use", use, use, recommended = true), UserQuestionOption("cancel", cancel, cancel)) +
                alternatives.mapIndexed { i, (_, name) -> UserQuestionOption("r_$i", name.take(160), name.take(160)) },
        ), alternatives.mapIndexed { i, (choice, _) -> "r_$i" to choice }.toMap(), config)
    }

    val questionnaire = UserQuestionnaire(tasks.map { it.question }).also { it.validate() }

    /** All selections must be valid before any call is returned. A bad route never falls back. */
    fun approvedCalls(replies: List<UserQuestionReply>): List<AgentModelClient.ToolCall>? {
        val answers = questionnaire.answer(replies).answers.associateBy { it.questionId }
        if (answers.values.any { it.selectedOptionIds.singleOrNull() == "cancel" }) return null
        return tasks.map { task ->
            val answer = answers.getValue(task.question.id)
            val id = answer.selectedOptionIds.singleOrNull()
            if (answer.customText.isBlank() && id == "use") return@map task.call.copy(subagentExpectedConfig = task.originalConfig)
            val choice = if (answer.customText.isNotBlank()) {
                require(id == null) { "Choose a suggested assignment or enter a custom one, not both." }
                parseCustom(answer.customText)
            } else requireNotNull(task.alternatives[id])
            val json = JSONObject(task.args.toString()).put("provider_id", choice.providerId).put("model_id", choice.modelId)
                .put(AgentSubagentToolCatalog.REASONING_EFFORT, requireNotNull(choice.reasoningEffort).wireValue)
            task.call.copy(argumentsJson = json.toString())
        }
    }

    private fun parseCustom(input: String): SubagentModelChoice {
        val parts = input.split('|').map(String::trim)
        require(parts.size == 3) { "Expected provider_id | model_id | effort." }
        val route = requireNotNull(candidates.singleOrNull { it.providerId == parts[0] && it.modelId == parts[1] }) {
            "The selected provider/model is unavailable."
        }
        val effort = requireNotNull(route.efforts.singleOrNull { it.wireValue == parts[2] }) {
            "The selected model does not support that effort."
        }
        return SubagentModelChoice(route.providerId, route.modelId, effort)
    }

    private fun text(id: Int, fallback: String, vararg values: Any): String = AppStrings.get(id, fallback, *values)
}
