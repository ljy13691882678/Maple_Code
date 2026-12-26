package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort

/** One shared request budget for a parent run, its child workers and context compaction. */
internal class ModelSpendBudget(
    private val maxRequests: Int = DEFAULT_REQUESTS,
    private val maxChildRequests: Int = DEFAULT_CHILD_REQUESTS,
    private val parentReserve: Int = 2,
) {
    private var requests = 0
    private var childRequests = 0

    @Synchronized
    fun canDelegate(): Boolean = requests < maxRequests - parentReserve && childRequests < maxChildRequests

    @Synchronized
    fun acquire(child: Boolean) {
        if (child && !canDelegate()) throw stopped(CHILD_LIMIT)
        if (requests >= maxRequests) throw stopped(RUN_LIMIT)
        requests++
        if (child) childRequests++
    }

    fun wrap(provider: AgentProviderClient, child: Boolean): AgentProviderClient = object : AgentProviderClient by provider {
        override fun complete(request: ProviderRequest, runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit): ProviderResponse {
            runController.throwIfCancelled()
            acquire(child)
            return provider.complete(request, runController, onEvent)
        }
    }

    companion object {
        const val DEFAULT_REQUESTS = 12
        const val DEFAULT_CHILD_REQUESTS = 6
        const val RUN_LIMIT = "MODEL_SPEND_REQUEST_LIMIT"
        const val CHILD_LIMIT = "MODEL_SPEND_CHILD_LIMIT"

        fun stopped(code: String): AgentModelFailure = AgentModelFailure(code, false,
            if (code == CHILD_LIMIT) AppStrings.get(R.string.maple_economy_child_limit,
                "The shared child-request budget is exhausted. Review the existing results without delegating again.")
            else AppStrings.get(R.string.maple_economy_run_limit,
                "Stopped at this run’s model-request limit. Completed steps are preserved. Continue manually only if needed."),
        )

        /** Do not turn an ambiguous Default into a high effort: use Off or a known low-cost tier. */
        fun economyEffort(capabilities: ModelReasoningCapabilities?): ReasoningEffort? =
            capabilities?.selectableEfforts?.firstOrNull {
                it in setOf(ReasoningEffort.OFF, ReasoningEffort.MINIMAL, ReasoningEffort.LOW)
            }
    }
}
