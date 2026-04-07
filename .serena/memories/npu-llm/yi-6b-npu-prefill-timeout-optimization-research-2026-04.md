# Yi-1.5 6B NPU Prefill 타임아웃 최적화 리서치 (2026-04)

## 배경
- Yi-1.5-6B-Chat Q4_K_M (3.5GB), Galaxy S25 Ultra Hexagon V79 NPU
- n_ctx=4096, nBatch=256, nThreads=4
- Turn 1 prefill: 3116 토큰 → 187초 (16.6 tok/s)
- Turn 2 prefill: ~3500 토큰 → ~240초
- 총 2턴: ~427초 → 300초 타임아웃 초과

## 핵심 발견

### 1. 배치 크기 영향 (llama-bench CUDA 기준)
- nBatch 128→256: prefill 34% 향상 (1436→1932 tok/s)
- nBatch 256→512: prefill 16% 향상 (1932→2254 tok/s)
- nBatch 512→1024: prefill 10% 향상 (2254→2498 tok/s)
- NPU에서는 메모리 제약이 더 엄격하므로 비율이 다를 수 있음

### 2. KV 캐시 양자화 영향
- q8_0: f16 대비 속도 거의 동일, 메모리 50% 절감
- q4_0: 짧은 컨텍스트(<32K)에서 속도 2-4% 감소, 긴 컨텍스트(64K)에서 92% 감소
- q4_0은 dequantization 오버헤드로 인해 속도가 오히려 느려질 수 있음
- 6B 이상 모델에서 q8_0 KV 캐시는 품질 저하 최소
- 권장: q8_0 유지 (현재 설정 최적)

### 3. 프롬프트 캐싱
- llama.cpp는 KV 캐시를 재사용할 수 있는 기능 있음
- 시스템 프롬프트가 매 턴마다 동일하면 캐싱으로 prefill 시간 대폭 절감
- 현재 코드에서는 매 턴마다 llama_memory_clear()로 전체 KV 캐시 초기화 중

### 4. Hexagon NPU 최적화
- llama-cpp-qnn-builder: Q4_0, Q8_0, Q4_K 지원
- VTCM 메모리 최적화, L2 캐시 인식 메모리 접근 패턴
- FastRPC 기반 공유 메모리로 CPU-NPU 통신 최적화

## 출처
- llama.cpp Performance Tuning (Mintlify docs)
- llama-bench 벤치마크 결과
- ggml-org/llama.cpp#10552 (KV cache q8_0 성능)
- DGX Spark KV cache 벤치마크
- arxiv 2509.23324 (Scaling LLM Test-Time Compute with Mobile NPU)
