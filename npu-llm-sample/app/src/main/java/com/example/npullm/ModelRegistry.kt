package com.example.npullm

data class ModelInfo(
    val id: String,
    val displayName: String,
    val parameterSize: String,
    val quantization: String,
    val fileSizeMb: Int,
    val downloadUrl: String,
    val fileName: String,
    val license: String,
    val description: String
)

object ModelRegistry {
    val models = listOf(
        ModelInfo("qwen2.5-0.5b", "Qwen2.5 0.5B", "0.5B", "Q4_0", 350,
            "https://huggingface.co/bartowski/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/Qwen2.5-0.5B-Instruct-Q4_0.gguf",
            "Qwen2.5-0.5B-Instruct-Q4_0.gguf", "Apache 2.0", "NPU 테스트용 초경량"),
        ModelInfo("qwen2.5-1.5b", "Qwen2.5 1.5B", "1.5B", "Q4_0", 1000,
            "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_0.gguf",
            "Qwen2.5-1.5B-Instruct-Q4_0.gguf", "Apache 2.0", "경량 다국어 (한국어 포함)"),
        ModelInfo("qwen2.5-3b", "Qwen2.5 3B (권장)", "3B", "Q4_0", 1820,
            "https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/resolve/main/Qwen2.5-3B-Instruct-Q4_0.gguf",
            "Qwen2.5-3B-Instruct-Q4_0.gguf", "Apache 2.0", "NPU 최적 크기, 한국어 우수"),
        ModelInfo("llama-3.2-1b", "Llama 3.2 1B", "1B", "Q4_0", 770,
            "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_0.gguf",
            "Llama-3.2-1B-Instruct-Q4_0.gguf", "Llama Community", "Meta 모바일 최적화, 128K 문맥"),
        ModelInfo("llama-3.2-3b", "Llama 3.2 3B", "3B", "Q4_0", 1920,
            "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_0.gguf",
            "Llama-3.2-3B-Instruct-Q4_0.gguf", "Llama Community", "Hexagon 기본 타겟 모델"),
        ModelInfo("phi-4-mini", "Phi-4 Mini 3.8B", "3.8B", "Q4_K_M", 2330,
            "https://huggingface.co/unsloth/Phi-4-mini-instruct-GGUF/resolve/main/Phi-4-mini-instruct-Q4_K_M.gguf",
            "Phi-4-mini-instruct-Q4_K_M.gguf", "MIT", "추론/수학 강점, MIT 라이선스"),
        ModelInfo("gemma-3-1b", "Gemma 3 1B", "1B", "Q4_0", 600,
            "https://huggingface.co/bartowski/google_gemma-3-1b-it-GGUF/resolve/main/google_gemma-3-1b-it-Q4_0.gguf",
            "google_gemma-3-1b-it-Q4_0.gguf", "Gemma ToU", "Google QAT 최적화"),
        ModelInfo("smollm2-1.7b", "SmolLM2 1.7B", "1.7B", "Q4_0", 1000,
            "https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_0.gguf",
            "SmolLM2-1.7B-Instruct-Q4_0.gguf", "Apache 2.0", "HuggingFace 초경량 모델"),
        ModelInfo("yi-1.5-6b", "Yi-1.5 6B (최대)", "6B", "Q4_K_M", 3480,
            "https://huggingface.co/bartowski/Yi-1.5-6B-Chat-GGUF/resolve/main/Yi-1.5-6B-Chat-Q4_K_M.gguf",
            "Yi-1.5-6B-Chat-Q4_K_M.gguf", "Apache 2.0", "NPU 완전 오프로드 가능 최대 모델")
    )

    fun findById(id: String): ModelInfo? = models.find { it.id == id }
}
