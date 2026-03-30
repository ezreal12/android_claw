# Qualcomm NPU LLM 모델 및 GGUF 다운로드 조사 결과

## Qualcomm AI Hub LLM 모델 목록
- Llama-v2-7B-Chat, Llama-v3-8B-Instruct, Llama-v3.1-8B-Instruct
- Llama-v3.2-1B-Instruct, Llama-v3.2-3B-Instruct, Llama-v3.2-3B-Instruct-SSD
- Qwen2-7B-Instruct, Qwen2.5-7B-Instruct, Qwen3-4B
- Phi-3.5-Mini-Instruct, Mistral-7B-Instruct-v0.3
- Baichuan2-7B, PLaMo-1B, IBM-Granite-v3.1-8B-Instruct
- AI Hub는 QNN 바이너리 (genie_bundle) 형식, GGUF 미지원

## HuggingFace GGUF 다운로드
- huggingface-cli: pip install huggingface-hub[cli]
- 다운로드: huggingface-cli download {repo} {file} --local-dir .
- 직접 URL: https://huggingface.co/{repo}/resolve/main/{file}
- 주요 GGUF 제공자: bartowski, TheBloke, unsloth, lmstudio-community, MaziyarPanahi
- Gated 모델: huggingface-cli login으로 토큰 인증 필요

## Snapdragon 8 Elite NPU 성능
- Genie: Llama 3.2 3B ~10 tok/s, Llama 3.1 8B ~5 tok/s (NPU)
- HeteroInfer: Llama-8B prefill 247.9 tok/s, 메모리 대역폭 59.5 GB/s (GPU+NPU)
- CPU (Oryon): ~20 tok/s (Beebom 벤치마크)
- ggml-hexagon: 아직 초기 단계, 최적화 진행중

## 모델 파일 크기 (Q4_0/Q4_K_M)
- 1B: ~0.6-0.8 GB
- 3B: ~1.5-1.7 GB
- 7-8B: ~4.0-4.5 GB
