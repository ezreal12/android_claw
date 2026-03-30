# llama.cpp 6B 모델 12GB RAM 모바일 메모리 최적화 가이드

## 조사일: 2026-03-30
## 대상: Yi-1.5 6B (Q4_K_M, ~3.48GB) on Galaxy S25 Ultra (12GB RAM, Snapdragon 8 Elite)

---

## 1. Yi-1.5 6B 모델 아키텍처 (KV 캐시 계산용)
- Hidden Size (n_embd): 4096
- Q-heads (n_head): 32
- KV-heads (n_head_kv): 4 (GQA 사용, 그룹 8개)
- Layers (n_layer): 32
- Pretrain Seq Len: 4096
- n_embd_head_k = n_embd_head_v = 4096 / 32 = 128
- n_embd_k_gqa = n_head_kv * n_embd_head_k = 4 * 128 = 512
- n_embd_v_gqa = n_head_kv * n_embd_head_v = 4 * 128 = 512

## 2. KV 캐시 메모리 계산 공식
```
KV_cache_size = n_layer * n_ctx * (n_embd_k_gqa + n_embd_v_gqa) * bytes_per_element

Yi-1.5 6B (GQA, KV-heads=4):
  n_elements = n_layer * n_ctx * (n_embd_k_gqa + n_embd_v_gqa)
             = 32 * n_ctx * (512 + 512)
             = 32 * n_ctx * 1024
             = 32768 * n_ctx

FP16 기본 (2 bytes):
  KV_cache = 32768 * n_ctx * 2 bytes

예시:
  n_ctx=512:   32768 * 512 * 2   = 32 MB
  n_ctx=1024:  32768 * 1024 * 2  = 64 MB
  n_ctx=2048:  32768 * 2048 * 2  = 128 MB
  n_ctx=4096:  32768 * 4096 * 2  = 256 MB
```

## 3. n_ctx 별 KV 캐시 메모리 (Yi-1.5 6B)
| n_ctx | KV (FP16) | KV (Q8_0) | KV (Q4_0) |
|-------|-----------|-----------|-----------|
| 256   | 16 MB     | ~8 MB     | ~4 MB     |
| 512   | 32 MB     | ~16 MB    | ~8 MB     |
| 1024  | 64 MB     | ~32 MB    | ~16 MB    |
| 2048  | 128 MB    | ~64 MB    | ~32 MB    |
| 4096  | 256 MB    | ~128 MB   | ~64 MB    |

*GQA 덕분에 KV heads가 4개라 full attention 대비 1/8 크기*

## 4. Q4_K_M vs Q4_0 비교 (7B 기준, Llama-3-8B 벤치마크)
| 양자화 | 크기(7B) | ppl 증가 | 속도 | 비고 |
|--------|---------|---------|------|------|
| Q4_0   | 3.50G   | +0.2499 | 약간 빠름 | Legacy, 전역 양자화 |
| Q4_K_M | 3.80G   | +0.0535 | 약간 느림 | 그룹별 양자화, 권장 |

- Q4_K_M이 Q4_0 대비 ~8% 더 크지만 perplexity 손실이 1/5
- 모바일: Q4_K_M 권장 (품질 대비 메모리 최적 밸런스)
- 속도 차이는 미미 (3B 모델 Pixel 8 Pro: Q4_K_M 11.2 tok/s, Q4_0 12.8 tok/s)

## 5. Flash Attention 메모리 절약
- Flash Attention은 softmax를 타일 단위로 계산하여 중간 attention 행렬을 메모리에 저장하지 않음
- llama.cpp에서 --flash-attn 또는 -fa on으로 활성화
- KV 캐시 자체 크기를 줄이지는 않지만, compute buffer 크기를 크게 줄임
- 특히 긴 컨텍스트에서 효과 큼
- 주의: KV 캐시 양자화(--kvq)와 flash attention이 충돌할 수 있음 (구현에 따라)

## 6. KV 캐시 양자화 (--cache-type-k, --cache-type-v)
- 기본 FP16 → Q8_0: ~50% KV 캐시 절감
- 기본 FP16 → Q4_0: ~75% KV 캐시 절감
- KVSplit 기법: K8V4 (8-bit K, 4-bit V) = 59% 절감, ppl 손실 0.86%
- llama.cpp 지원: --cache-type-k q8_0 --cache-type-v q4_0

## 7. 12GB RAM 모바일 최적화 전략

### 메모리 예산 계산
- 총 RAM: 12GB
- OS + 시스템: ~4-5GB (Android)
- 앱 가용 메모리: ~7-8GB
- 모델 크기 (Q4_K_M): ~3.48GB
- KV 캐시 (n_ctx=2048, FP16): ~128MB
- Compute buffer + 기타: ~200-500MB
- 총 필요: ~4.0-4.3GB (n_ctx=2048 기준)
- 여유: ~3-4GB

### 권장 설정
```
모델: Yi-1.5 6B Q4_K_M (~3.48GB)
n_ctx: 2048 (안정적), 최대 4096 (주의 필요)
n_batch: 256-512 (메모리와 속도 밸런스)
n_threads: 4 (big core 수)
flash_attn: on (compute buffer 절약)
mmap: on (기본값, 필요한 부분만 메모리에 로드)
mlock: off (모바일에서는 off 권장 - 전체를 RAM에 고정하면 OOM 위험)
KV cache type: FP16 기본 또는 Q8_0 (메모리 부족 시)
```

### mmap vs mlock
- mmap (on, 기본): OS가 필요한 페이지만 메모리에 로드, 메모리 압박 시 자동 해제
  → 모바일에서 권장 (메모리 효율적)
- mlock: 모델 전체를 RAM에 고정, 스왑 방지
  → 데스크톱에서 권장, 모바일에서는 OOM 위험
- no-mmap: 모델을 직접 읽어 메모리에 복사 (2배 메모리 필요할 수 있음)
  → 모바일에서 비권장

### Batch Size 영향
- n_batch가 클수록 prompt processing 빠름
- n_batch가 클수록 compute buffer 메모리 증가
- 모바일 권장: 256-512 (128은 느리고, 1024 이상은 메모리 부담)

## 8. OOM 방지 실전 팁
1. n_ctx를 최소 필요치로 설정 (512-2048)
2. 백그라운드 앱 정리 후 실행
3. mmap 사용 (mlock 사용 금지)
4. flash attention 활성화
5. KV 캐시 양자화 고려 (Q8_0)
6. n_batch를 256-512로 제한
7. 메모리 모니터링으로 실시간 확인

## 9. 출처
- llama.cpp GitHub Discussions #10068 (KV cache memory calculation)
- Finbarr Timbers: "How is LLaMa.cpp possible?"
- Reddit r/LocalLLaMA: KV cache quantization memory tests
- llama.cpp Performance Tuning docs (mintlify)
- Yi paper (arXiv 2403.04652): Yi-6B architecture
- dev.to: Running LLMs On-Device in Android
- KVSplit: Asymmetric KV cache quantization
