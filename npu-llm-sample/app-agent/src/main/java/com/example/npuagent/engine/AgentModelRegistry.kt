package com.example.npuagent.engine

data class ModelInfo(
    val id: String,
    val displayName: String,
    val parameterSize: String,
    val quantization: String,
    val fileSizeMb: Int,
    val downloadUrl: String,
    val fileName: String,
    val license: String,
    val description: String,
    val defaultModelConfig: ModelConfig,
    val timeoutMs: Long = 300_000L,
    /** HTP sessions needed (1 per ~2GB of model weight). Set once before first load. */
    val ndev: Int = 1
)

object AgentModelRegistry {
    val models = listOf(
        ModelInfo(
            id = "qwen2.5-3b",
            displayName = "Qwen2.5 3B",
            parameterSize = "3B",
            quantization = "Q4_0",
            fileSizeMb = 1820,
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/resolve/main/Qwen2.5-3B-Instruct-Q4_0.gguf",
            fileName = "Qwen2.5-3B-Instruct-Q4_0.gguf",
            license = "Apache 2.0",
            description = "한국어 최우수, 속도/품질 균형 (기본값)",
            defaultModelConfig = ModelConfig(nCtx = 4096, nBatch = 512),
            timeoutMs = 900_000L,  // 3B: prefill ~120s × 2turns + margin = 15분
            ndev = 1  // 1.8GB → fits in 1 session (~2GB)
        ),
        ModelInfo(
            id = "phi-4-mini",
            displayName = "Phi-4 Mini 3.8B",
            parameterSize = "3.8B",
            quantization = "Q4_K_M",
            fileSizeMb = 2330,
            downloadUrl = "https://huggingface.co/unsloth/Phi-4-mini-instruct-GGUF/resolve/main/Phi-4-mini-instruct-Q4_K_M.gguf",
            fileName = "Phi-4-mini-instruct-Q4_K_M.gguf",
            license = "MIT",
            description = "추론/수학 최강, 영어 중심",
            defaultModelConfig = ModelConfig(nCtx = 4096, nBatch = 512),
            timeoutMs = 900_000L,  // 3.8B: prefill ~150s × 2turns + margin = 15분
            ndev = 2  // 2.3GB → needs 2 sessions
        ),
        ModelInfo(
            id = "yi-1.5-6b",
            displayName = "Yi-1.5 6B",
            parameterSize = "6B",
            quantization = "Q4_K_M",
            fileSizeMb = 3480,
            downloadUrl = "https://huggingface.co/bartowski/Yi-1.5-6B-Chat-GGUF/resolve/main/Yi-1.5-6B-Chat-Q4_K_M.gguf",
            fileName = "Yi-1.5-6B-Chat-Q4_K_M.gguf",
            license = "Apache 2.0",
            description = "최고 품질, 메모리 최적화 적용",
            defaultModelConfig = ModelConfig(nCtx = 2048, nBatch = 256),
            timeoutMs = 1_800_000L,  // 6B: prefill ~272s × 2turns + margin = 30분
            ndev = 2  // 3.5GB → needs 2 sessions
        )
    )

    val defaultModel = models[0]  // Qwen2.5 3B

    fun findById(id: String): ModelInfo? = models.find { it.id == id }
}
