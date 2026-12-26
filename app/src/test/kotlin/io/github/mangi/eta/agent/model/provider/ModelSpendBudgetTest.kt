package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ModelSpendBudgetTest {
    @Test
    fun parallelChildrenShareSixRequestsAndOnlyTwelveTotalCanPass() {
        val budget = ModelSpendBudget()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val start = CountDownLatch(1)
            val calls = (1..24).map {
                pool.submit<String> {
                    check(start.await(5, TimeUnit.SECONDS))
                    try {
                        budget.acquire(child = true)
                        "allowed"
                    } catch (failure: AgentModelFailure) {
                        failure.code
                    }
                }
            }
            start.countDown()
            val results = calls.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(6, results.count { it == "allowed" })
            assertEquals(18, results.count { it == ModelSpendBudget.CHILD_LIMIT })
            assertFalse(budget.canDelegate())
            repeat(6) { budget.acquire(child = false) }
            assertEquals(ModelSpendBudget.RUN_LIMIT,
                assertThrows(AgentModelFailure::class.java) { budget.acquire(child = false) }.code)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun childCannotSpendTheLastTwoRequestsEvenWithUnusedChildQuota() {
        val budget = ModelSpendBudget()
        repeat(9) { budget.acquire(child = false) }
        budget.acquire(child = true)
        assertFalse(budget.canDelegate())
        assertEquals(ModelSpendBudget.CHILD_LIMIT,
            assertThrows(AgentModelFailure::class.java) { budget.acquire(child = true) }.code)
        repeat(2) { budget.acquire(child = false) }
        assertEquals(ModelSpendBudget.RUN_LIMIT,
            assertThrows(AgentModelFailure::class.java) { budget.acquire(child = false) }.code)
    }

    @Test
    fun choosesOnlySupportedLowCostEfforts() {
        val lowAndHigh = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.HIGH, ReasoningEffort.LOW))
        assertEquals(ReasoningEffort.OFF, ModelSpendBudget.economyEffort(lowAndHigh.copy(canDisable = true)))
        assertEquals(ReasoningEffort.LOW, ModelSpendBudget.economyEffort(lowAndHigh.copy(mandatory = true, canDisable = true)))
        assertNull(ModelSpendBudget.economyEffort(lowAndHigh.copy(supportedEfforts = listOf(ReasoningEffort.HIGH))))
        assertNull(ModelSpendBudget.economyEffort(null))
    }
}
