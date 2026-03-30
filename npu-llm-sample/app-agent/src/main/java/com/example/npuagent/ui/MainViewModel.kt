package com.example.npuagent.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.npuagent.agent.AgentController
import com.example.npuagent.engine.AgentModelRegistry
import com.example.npuagent.engine.ModelDownloader
import com.example.npuagent.sandbox.PtySession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val agentController = AgentController(application)

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized

    private val _initError = MutableStateFlow<String?>(null)
    val initError: StateFlow<String?> = _initError

    private val _downloadProgress = MutableStateFlow<Float?>(null)
    val downloadProgress: StateFlow<Float?> = _downloadProgress

    val ptySession: PtySession?
        get() = agentController.sandbox.getCurrentSession()

    fun initializeAgent(settingsViewModel: SettingsViewModel) {
        viewModelScope.launch {
            try {
                _initError.value = null
                val model = settingsViewModel.selectedModel

                // Check if model is downloaded
                val modelFile = ModelDownloader.getModelFile(getApplication(), model)
                if (!modelFile.exists() || modelFile.length() == 0L) {
                    _downloadProgress.value = 0f
                    val result = ModelDownloader.download(
                        context = getApplication(),
                        model = model,
                        onProgress = { progress -> _downloadProgress.value = progress }
                    )
                    _downloadProgress.value = null
                    if (result.isFailure) {
                        _initError.value = "모델 다운로드 실패: ${result.exceptionOrNull()?.message}"
                        return@launch
                    }
                }

                val modelPath = ModelDownloader.getModelFile(getApplication(), model).absolutePath
                val modelConfig = settingsViewModel.buildModelConfig()
                val generateConfig = settingsViewModel.buildGenerateConfig()

                agentController.generateConfig = generateConfig
                agentController.initialize(modelPath, modelConfig)
                _isInitialized.value = true
            } catch (e: Exception) {
                _initError.value = "초기화 실패: ${e.message}"
            }
        }
    }

    fun stopAgent() {
        agentController.stop()
        _isInitialized.value = false
    }

    override fun onCleared() {
        super.onCleared()
        agentController.release()
    }
}
