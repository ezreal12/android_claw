# Qwen 2.5 3B 도구 호출 결과 해석 환각 개선 심층 리서치 (2026-04)

## 문제 상황
- Qwen 2.5 3B Q4_0 모델이 셸 출력 해석 시 환각 발생
- 예: `echo $HOME` → `/root` 출력인데 "home directory is not set"으로 해석
- 원인: proot 경고 메시지(groups: cannot find name...)가 출력에 섞임

## 1. 프롬프트 엔지니어링
- CoT는 ~100B+ 파라미터에서 일관된 효과 (Wei et al.), 3B에서는 제한적
- 소형 모델(<10B)에서 CoT는 오히려 성능 저하 가능 (임상 텍스트 이해 86.3% 모델 저하)
- few-shot으로 도구 결과 해석 예시 추가가 가장 효과적
- "첫 줄이 결과, 나머지 무시" 지시는 효과 있으나 토큰 소모
- GBNF 문법으로 CoT 강제 시 구조적 정확도 향상 가능 (Grammar-CoT 논문)

## 2. 셸 출력 전처리 (가장 효과적 + 쉬움)
- stdout/stderr 분리: `command 2>/dev/null` 또는 코드 레벨에서 stderr 필터링
- proot 특유 경고 패턴 정규식 필터링: `groups: cannot find name for group ID`
- 도구 결과에 `[stdout]`/`[stderr]` 라벨 추가
- 모델에 전달 전 노이즈 제거가 근본 해결책

## 3. 양자화 비교 (llama.cpp 공식 데이터, 7B 기준 ppl 증가)
- Q4_0: +0.2499 ppl (very high quality loss, legacy)
- Q4_K_M: +0.0535 ppl (balanced, recommended)
- Q5_K_M: +0.0142 ppl (very low quality loss, recommended)
- Q4_0은 글로벌 양자화(단일 scale), K는 그룹별 양자화(per-group scale)
- Q4_K_M은 Q4_0 대비 5배 낮은 ppl 손실 → 추론 정확도 개선 가능
- 3B 모델에서 Q4_0→Q4_K_M 전환 시 파일 크기 ~10% 증가 but 정확도 큰 개선

## 4. Qwen 2.5 도구 호출 형식
- 공식 형식: Hermes 스타일 `<tool_call>{JSON}</tool_call>`
- 도구 정의: `<tools>` XML 태그 안에 JSON Schema
- 도구 결과: `<tool_response>` 태그 안에 결과
- ChatML 토큰 필수: `<|im_start|>`, `<|im_end|>`
- 우리 앱은 ChatML은 적용했으나, `<tools>` 태그 미사용, 한국어 마크다운 도구 정의
- 공식 형식 준수 시 모델 학습 데이터와 일치 → 정확도 향상 기대

## 5. 대안 모델 (2026년 기준)
- **Qwen3.5 4B**: 도구 호출 97.5% pass rate (jdhodges 독립 평가), 최고 성능
- **Qwen3-4B**: Qwen2.5-7B 성능 매치, Apache 2.0, 도구 호출 대폭 개선
- **Nemotron Nano 4B**: 95% pass rate, NVIDIA 최적화
- **SmolLM3-3B**: HuggingFace, Llama-3.2-3B/Qwen2.5-3B 능가, 완전 오픈
- **Phi-4 Mini 3.8B**: MIT, 57.5% tool calling (약함), 추론은 강함
- **Llama 3.2 3B**: BFCL V2 67%, Meta License

## 핵심 결론
1. 즉시 효과: 셸 출력 전처리(stderr 필터링) — 코드 10줄로 해결
2. 중기 효과: Q4_K_M 양자화 전환 + 공식 도구 호출 형식 준수
3. 장기 효과: Qwen3.5 4B 또는 Qwen3-4B로 모델 교체 (도구 호출 성능 3-5배 향상)
