package com.example.npuagent.ui

import android.app.Application
import com.example.npullmengine.AppLogger as Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.npuagent.agent.AgentController
import com.example.npuagent.engine.AgentModelRegistry
import com.example.npuagent.engine.ModelDownloader
import com.example.npuagent.sandbox.PtySession
import com.example.npuagent.sandbox.RootfsInstaller
import com.example.npullmengine.NpuInitializer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "MainViewModel"
    }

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
                Log.i(TAG, "Initializing: model=${model.displayName}")

                // Check if model is downloaded
                val modelFile = ModelDownloader.getModelFile(getApplication(), model)
                if (!modelFile.exists() || modelFile.length() == 0L) {
                    Log.i(TAG, "Download starting: ${model.displayName}")
                    _downloadProgress.value = 0f
                    val result = ModelDownloader.download(
                        context = getApplication(),
                        model = model,
                        onProgress = { progress -> _downloadProgress.value = progress }
                    )
                    _downloadProgress.value = null
                    if (result.isFailure) {
                        _initError.value = "모델 다운로드 실패: ${result.exceptionOrNull()?.message}"
                        Log.e(TAG, "Download failed", result.exceptionOrNull())
                        return@launch
                    }
                    Log.i(TAG, "Download completed: ${model.displayName}")
                }

                // Check and install rootfs if needed
                if (!RootfsInstaller.isInstalled(getApplication())) {
                    Log.i(TAG, "Rootfs not installed, starting installation...")
                    _downloadProgress.value = 0f
                    val rootfsResult = RootfsInstaller.install(
                        context = getApplication(),
                        onProgress = { progress -> _downloadProgress.value = progress }
                    )
                    _downloadProgress.value = null
                    if (rootfsResult.isFailure) {
                        Log.w(TAG, "Rootfs installation failed, continuing with Android shell fallback",
                              rootfsResult.exceptionOrNull())
                        // Don't return — fallback to /system/bin/sh is acceptable
                    } else {
                        Log.i(TAG, "Rootfs installed successfully")
                    }
                }

                Log.i(TAG, "Loading model...")
                val modelPath = ModelDownloader.getModelFile(getApplication(), model).absolutePath
                val modelConfig = settingsViewModel.buildModelConfig()
                val generateConfig = settingsViewModel.buildGenerateConfig()

                // Set HTP session count before first model load (read once by ggml-hexagon)
                NpuInitializer.setSessionCount(model.ndev)

                agentController.generateConfig = generateConfig
                agentController.modelTimeoutMs = model.timeoutMs
                agentController.initialize(modelPath, modelConfig)
                _isInitialized.value = true
                Log.i(TAG, "Agent initialized successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Init failed", e)
                _initError.value = "초기화 실패: ${e.message}"
            }
        }
    }

    fun stopAgent() {
        Log.i(TAG, "Agent stopped")
        agentController.stop()
        _isInitialized.value = false
    }

    override fun onCleared() {
        super.onCleared()
        agentController.release()
    }
}
