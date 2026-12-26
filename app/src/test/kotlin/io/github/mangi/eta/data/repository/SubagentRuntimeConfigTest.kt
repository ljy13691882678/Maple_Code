package io.github.mangi.eta.data.repository

import io.github.mangi.eta.agent.model.provider.ProviderReasoning
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.SubagentSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubagentRuntimeConfigTest {
    @Test
    fun delegationUsesTheSelectedConnectionWithoutChangingEitherDefault() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
        Prefs.initLocal(context)
        SettingsDataStore.init(context)
        ProviderRepository.init(context)
        val previous = SettingsDataStore.subagentSettings()
        try {
            fun provider(id: String) = OpenAiCompatibleProviderSetting(
                id = id, name = id, baseUrl = "https://$id.invalid/v1", apiKey = "$id-key",
                models = listOf(Model("$id-row", "same-model", "Same Model",
                    reasoningCapabilities = ModelReasoningCapabilities(
                        supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH),
                        canDisable = true,
                    ),
                )),
            )
            val main = ProviderRepository.addProvider(provider("main"))
            ProviderRepository.addProvider(provider("default"))
            val alternate = provider("alternate")
            ProviderRepository.addProvider(alternate)
            SettingsDataStore.setSelection(main.id, main.models.single().id)
            val settings = SubagentSettings(modelId = "default-row", reasoningEffort = "high")
            RuntimeConfigRepository.setSubagentSettings(settings)
            val parent = RuntimeConfigRepository.buildRuntimeConfig(main, main.models.single())
                .copy(terminalTools = true, browserTools = false, subagentTools = true, ultraMode = true)
            assertEquals("default", RuntimeConfigRepository.subagentRuntimeConfig(parent).providerId)
            val page = AgentSubagentToolCatalog.modelPage(RuntimeConfigRepository.subagentModels(), 0)
            val rows = page.getJSONArray("models")
            val choice = requireNotNull(AgentSubagentToolCatalog.modelChoice(
                (0 until rows.length()).map(rows::getJSONObject).single { it.getString("provider_id") == alternate.id },
            ))
            val child = RuntimeConfigRepository.subagentRuntimeConfig(parent, choice)
            assertEquals(alternate.id, child.providerId)
            assertEquals(alternate.baseUrl, child.baseUrl)
            assertEquals(alternate.apiKey, child.apiKey)
            assertEquals("same-model", child.model)
            assertEquals(ReasoningEffort.HIGH, child.effectiveReasoningEffort)
            val lowJob = async {
                RuntimeConfigRepository.subagentRuntimeConfig(parent, choice.copy(reasoningEffort = ReasoningEffort.LOW))
            }
            val defaultJob = async {
                RuntimeConfigRepository.subagentRuntimeConfig(parent, choice.copy(reasoningEffort = ReasoningEffort.DEFAULT))
            }
            val low = lowJob.await()
            val default = defaultJob.await()
            assertEquals(ReasoningEffort.LOW, low.effectiveReasoningEffort)
            assertEquals(ReasoningEffort.DEFAULT, default.effectiveReasoningEffort)
            assertEquals("low", JSONObject().also { ProviderReasoning.applyResponsesRequest(it, low) }
                .getJSONObject("reasoning").getString("effort"))
            assertFalse(JSONObject().also { ProviderReasoning.applyResponsesRequest(it, default) }
                .getJSONObject("reasoning").has("effort"))
            val rejectedEffort = runCatching {
                RuntimeConfigRepository.subagentRuntimeConfig(parent, choice.copy(reasoningEffort = ReasoningEffort.MAX))
            }
            assertTrue(rejectedEffort.exceptionOrNull() is IllegalArgumentException)
            assertTrue(child.terminalTools)
            assertFalse(child.browserTools || child.subagentTools || child.ultraMode)
            assertEquals(main.id, SettingsDataStore.settings().selectedProviderId)
            assertEquals(settings, SettingsDataStore.subagentSettings())
            ProviderRepository.updateProvider(alternate.copy(isEnabled = false))
            val rejected = runCatching { RuntimeConfigRepository.subagentRuntimeConfig(parent, choice) }
            assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)
            assertEquals("default", RuntimeConfigRepository.subagentRuntimeConfig(parent).providerId)
            RuntimeConfigRepository.setSubagentSettings(SubagentSettings())
            assertEquals(main.id, RuntimeConfigRepository.subagentRuntimeConfig(parent).providerId)
        } finally {
            SettingsDataStore.setSubagentSettings(previous)
            EtaDatabase.closeForTests()
        }
    }
}
