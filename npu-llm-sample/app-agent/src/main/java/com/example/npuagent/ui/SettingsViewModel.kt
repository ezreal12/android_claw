package com.example.npuagent.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.example.npuagent.engine.AgentModelRegistry
import com.example.npuagent.engine.GenerateConfig
import com.example.npuagent.engine.ModelConfig
import com.example.npuagent.engine.ModelDownloader
import com.example.npuagent.engine.ModelInfo
import kotlin.random.Random

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs: SharedPreferences =
        application.getSharedPreferences("agent_settings", Context.MODE_PRIVATE)

    // ── Model selection ──
    var selectedModelId by mutableStateOf(
        prefs.getString("selected_model_id", AgentModelRegistry.defaultModel.id)
            ?: AgentModelRegistry.defaultModel.id
    )
        private set

    val selectedModel: ModelInfo
        get() = AgentModelRegistry.findById(selectedModelId) ?: AgentModelRegistry.defaultModel

    // ── ModelConfig states ──
    var nCtx by mutableIntStateOf(
        prefs.getInt("n_ctx", selectedModel.defaultModelConfig.nCtx).coerceAtLeast(2048)
    )
        private set
    var nThreads by mutableIntStateOf(prefs.getInt("n_threads", 4))
        private set
    var nBatch by mutableIntStateOf(prefs.getInt("n_batch", selectedModel.defaultModelConfig.nBatch))
        private set
    var flashAttn by mutableStateOf(prefs.getBoolean("flash_attn", true))
        private set
    var kvCacheType by mutableStateOf(prefs.getString("kv_cache_type", "q8_0") ?: "q8_0")
        private set

    // ── GenerateConfig states ──
    var maxTokens by mutableIntStateOf(prefs.getInt("max_tokens", 1024))
        private set
    var temperature by mutableFloatStateOf(prefs.getFloat("temperature", 0.8f))
        private set
    var topK by mutableIntStateOf(prefs.getInt("top_k", 40))
        private set
    var topP by mutableFloatStateOf(prefs.getFloat("top_p", 0.9f))
        private set
    var seed by mutableIntStateOf(prefs.getInt("seed", 42))
        private set

    // ── Download helpers ──
    fun isModelDownloaded(model: ModelInfo): Boolean {
        return ModelDownloader.isDownloaded(getApplication(), model)
    }

    // ── Setters ──
    fun selectModel(modelId: String) {
        selectedModelId = modelId
        val model = AgentModelRegistry.findById(modelId) ?: return
        // Apply model defaults
        nCtx = model.defaultModelConfig.nCtx
        nBatch = model.defaultModelConfig.nBatch
        flashAttn = model.defaultModelConfig.flashAttn
        kvCacheType = model.defaultModelConfig.kvCacheType
        nThreads = model.defaultModelConfig.nThreads
    }

    fun updateNCtx(value: Int) { nCtx = value }
    fun updateNThreads(value: Int) { nThreads = value }
    fun updateNBatch(value: Int) { nBatch = value }
    fun updateFlashAttn(value: Boolean) { flashAttn = value }
    fun updateKvCacheType(value: String) { kvCacheType = value }

    fun updateMaxTokens(value: Int) { maxTokens = value }
    fun updateTemperature(value: Float) { temperature = value }
    fun updateTopK(value: Int) { topK = value }
    fun updateTopP(value: Float) { topP = value }
    fun updateSeed(value: Int) { seed = value }
    fun randomizeSeed() { seed = Random.nextInt() }

    // ── Build configs ──
    fun buildModelConfig(): ModelConfig = ModelConfig(
        nCtx = nCtx,
        nThreads = nThreads,
        nBatch = nBatch,
        flashAttn = flashAttn,
        kvCacheType = kvCacheType
    )

    fun buildGenerateConfig(): GenerateConfig = GenerateConfig(
        maxTokens = maxTokens,
        temperature = temperature,
        topK = topK,
        topP = topP,
        seed = seed
    )

    // ── Persist ──
    fun saveSettings() {
        prefs.edit()
            .putString("selected_model_id", selectedModelId)
            .putInt("n_ctx", nCtx)
            .putInt("n_threads", nThreads)
            .putInt("n_batch", nBatch)
            .putBoolean("flash_attn", flashAttn)
            .putString("kv_cache_type", kvCacheType)
            .putInt("max_tokens", maxTokens)
            .putFloat("temperature", temperature)
            .putInt("top_k", topK)
            .putFloat("top_p", topP)
            .putInt("seed", seed)
            .apply()
    }
}
