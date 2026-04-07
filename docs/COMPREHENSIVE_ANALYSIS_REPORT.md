# watch_aibo x NPU Agent 종합 분석 보고서

> 작성일: 2026-04-06  
> 프로젝트: 스마트워치 로봇눈(watch_aibo) + NPU LLM 에이전트(NPU Agent) 통합 시스템  
> 대상 디바이스: Galaxy S25 Ultra + TicWatch Pro 5 Enduro

---

## 개요

이 보고서는 4개의 심층 분석 보고서를 종합한 최상위 문서입니다.

| # | 보고서 | 파일 | 줄 수 |
|---|--------|------|-------|
| 1 | watch_aibo 심층 분석 | [`analysis_watch_aibo_deep.md`](analysis_watch_aibo_deep.md) | 1,068줄 |
| 2 | NPU Agent 심층 분석 | [`analysis_npu_agent_deep.md`](analysis_npu_agent_deep.md) | 1,349줄 |
| 3 | LLM 인프라 분석 | [`analysis_llm_infra_deep.md`](analysis_llm_infra_deep.md) | 1,162줄 |
| 4 | 통합 전략 분석 | [`analysis_integration_strategy.md`](analysis_integration_strategy.md) | 1,106줄 |
| | **합계** | | **4,685줄** |

---

## 1. 시스템 전체 아키텍처

```
┌─────────────────────────────────────┐    Bluetooth     ┌──────────────────────────────────┐
│         Galaxy S25 Ultra            │   (Wearable      │     TicWatch Pro 5 Enduro        │
│                                     │  Data Layer)     │                                  │
│  ┌───────────────────────────────┐  │  ◄──────────►   │  ┌────────────────────────────┐  │
│  │   NPU Agent (app-agent)       │  │   MessageClient  │  │   watch_aibo               │  │
│  │  ┌─────────┐ ┌─────────────┐ │  │                  │  │  ┌──────────────────────┐  │  │
│  │  │Agentic  │ │ Tool System │ │  │                  │  │  │  EmotionEngine       │  │  │
│  │  │Loop     │ │ (11+2 tools)│ │  │  감정/시선/행동   │  │  │  ├ setEmotion()      │  │  │
│  │  │         │ │ ┌─────────┐ │ │  │  ──────────►    │  │  │  ├ 12종 감정          │  │  │
│  │  │ GBNF    │ │ │Emotion  │ │ │  │                  │  │  │  └ smoothStep 보간   │  │  │
│  │  │ 문법    │ │ │Tool NEW │ │ │  │  센서/이벤트     │  │  ├──────────────────────┤  │  │
│  │  │ 제약    │ │ │Gaze     │ │ │  │  ◄──────────    │  │  │  GazeCompositor      │  │  │
│  │  │         │ │ │Tool NEW │ │ │  │                  │  │  │  ├ 5레이어 합성       │  │  │
│  │  └─────────┘ │ └─────────┘ │ │  │                  │  │  │  └ idle/tilt/tap/    │  │  │
│  │              └─────────────┘ │  │                  │  │  │    drag/music         │  │  │
│  ├───────────────────────────────┤  │                  │  │  ├──────────────────────┤  │  │
│  │   Memory System               │  │                  │  │  │  BlinkController     │  │  │
│  │   Core / Episodic / Procedural│  │                  │  │  │  BehaviorController  │  │  │
│  ├───────────────────────────────┤  │                  │  │  │  EyeRenderer         │  │  │
│  │   LLM Engine                  │  │                  │  │  └────────────────────────┘  │
│  │   NpuLlmEngine → JNI → llama │  │                  │  │                                │
│  ├───────────────────────────────┤  │                  │  │  ┌────────────────────────┐  │
│  │   Hexagon NPU Backend         │  │                  │  │  │  SensorHandler         │  │
│  │   ggml-hexagon → HTP/HVX     │  │                  │  │  │  TouchHandler          │  │
│  └───────────────────────────────┘  │                  │  │  │  MusicModeController   │  │
│                                     │                  │  │  └────────────────────────┘  │
└─────────────────────────────────────┘                  └──────────────────────────────────┘
```

---

## 2. watch_aibo 핵심 요약

### 정체성
Wear OS 스마트워치에서 동작하는 **"로봇 눈" 캐릭터 앱**. Anki Cozmo/Vector 스타일의 눈을 렌더링하며, 센서/터치 입력에 반응하여 살아있는 듯한 감정 표현을 수행.

### 핵심 수치
| 항목 | 값 |
|------|-----|
| 소스 파일 | 31개 Kotlin 파일 |
| 감정 종류 | 12종 (NEUTRAL, HAPPY, SAD, ANGRY, SURPRISED, SLEEPY, EXCITED, CONFUSED, LOVE, SHY, BORED, CURIOUS) |
| 시선 레이어 | 5개 (idle, tilt, tap, drag, music) |
| 전원 프로필 | 5단계 (PERFORMANCE → BALANCED → ECO → LOW_POWER → CRITICAL) |
| 깜빡임 | 비대칭 속도 상태 머신 (OPEN → CLOSING → CLOSED → OPENING) |
| 동작 모드 | 2가지 (Activity + WatchFace 서비스) |

### 외부 연동 핵심 API
```kotlin
// 이미 존재하는 깔끔한 외부 제어 API
EmotionEngine.setEmotion(Emotion.HAPPY)        // 감정 설정
GazeCompositor.setGazeTarget(x, y)             // 시선 제어
BehaviorController.setPersonality(Personality)  // 성격 모드
BlinkController.triggerBlink()                  // 강제 깜빡임
```

### 현재 한계
- **외부 통신 인터페이스 없음** — 블루투스/네트워크 연결 코드가 전혀 없음
- 통신 레이어만 추가하면 풍부한 감정/행동 제어가 즉시 가능

---

## 3. NPU Agent 핵심 요약

### 정체성
Galaxy S25의 NPU에서 3B~6B LLM을 구동하는 **자율 AI 에이전트 앱**. proot 기반 Ubuntu 샌드박스에서 셸 명령까지 실행 가능.

### 핵심 수치
| 항목 | 값 |
|------|-----|
| 소스 파일 | 38개 Kotlin 파일 |
| 도구 수 | 11종 (shell 4, file 2, memory 2, task 2, notify 1) |
| 지원 모델 | Qwen2.5-3B, Phi-4-Mini, Yi-1.5-6B |
| 메모리 계층 | 3층 (Core/Episodic/Procedural) |
| 추론 방식 | GBNF 문법 제약 2단계 (ACTION → REPORT) |
| 자율 동작 | 3분 간격 하트비트 |

### 에이전트 루프 구조
```
사용자 메시지 → AgentController
  → AgenticLoop (코루틴)
    → LLM 추론 (GBNF: ACTION 문법)
      → ToolCallParser → ToolRouter → Tool.execute()
    → LLM 추론 (GBNF: REPORT 문법)
      → 사용자 응답
  → EventBus로 UI 업데이트
```

### 워치 연동을 위한 확장 포인트
1. **EmotionTool 추가**: `Tool` 인터페이스 구현 → `ToolRouter`에 등록 → LLM이 자율적으로 워치 감정 제어
2. **EventBus 확장**: 워치 센서 이벤트를 기존 이벤트 버스에 추가
3. **하트비트 활용**: 3분 간격 자율 행동에서 감정 상태 업데이트

---

## 4. LLM 인프라 핵심 요약

### 4계층 스택
```
Kotlin API (NpuLlmEngine)
  → JNI (llm_jni.cpp)
    → C++ llm_engine.cpp → llama.h → ggml
      → Hexagon NPU (ggml-hexagon → HTP/HVX DSP)
```

### 성능 벤치마크 (Galaxy S25 Ultra 실측)
| 모델 | 크기 | Prefill (tok/s) | Decode (tok/s) | 비고 |
|------|------|----------------|----------------|------|
| Qwen2.5-3B Q4 | ~1.8GB | 120+ | 9.3 | **최적 균형 (속도+품질+한국어)** |
| Phi-4-Mini Q4 | ~2.2GB | 100+ | 7-8 | 영어 강점, 한국어 약함 |
| Yi-1.5-6B Q4 | ~3.5GB | 50-60 | 4-5 | 최고 품질, 느림 |

### 워치 연동 관점 핵심 과제
1. **JNI 토큰 스트리밍 미노출** — 현재 매 턴 전체 생성 완료 후 반환
2. **KV 캐시 클리어** — 매 추론마다 Prefill 반복 (지연 증가)
3. **단일 추론** — 동시 요청 불가

이를 개선하면 첫 토큰 ~50ms, 생성 30-50 tok/s로 BLE 연동에 충분한 성능 달성 가능.

---

## 5. 통합 연동 전략 요약

### 권장 통신 방식: Wearable Data Layer API (MessageClient)
| 비교 항목 | BLE GATT | Wearable Data Layer |
|----------|----------|-------------------|
| 지연시간 | 20~50ms | 50~200ms |
| 구현 복잡도 | 높음 (GATT 서버/클라이언트) | **낮음 (MessageClient)** |
| 자동 재연결 | 직접 구현 | **자동** |
| 페이로드 제한 | 512 byte | 100KB |
| Wear OS 통합 | 별도 | **네이티브** |
| **결론** | | **권장** |

감정 전환 시간(150~800ms)이 MessageClient 지연(50~200ms)보다 길어 체감 지연 없음.

### 메시지 프로토콜 설계
```json
// 스마트폰 → 워치: 감정 명령
{
  "type": "emotion",
  "emotion": "HAPPY",
  "intensity": 0.8,
  "gaze": {"x": 0.3, "y": -0.1},
  "duration_ms": 2000
}

// 워치 → 스마트폰: 센서 이벤트
{
  "type": "sensor",
  "event": "wrist_raise",
  "data": {"heart_rate": 72, "steps": 3421}
}
```

### 새로운 도구 설계
```kotlin
// NPU Agent에 추가할 도구
class WatchEmotionTool : Tool {
    override val name = "watch_emotion"
    override val description = "스마트워치 로봇눈의 감정을 변경합니다"
    override val parameters = """
        emotion: HAPPY|SAD|ANGRY|SURPRISED|SLEEPY|EXCITED|...
        intensity: 0.0~1.0
        gaze_x: -1.0~1.0 (선택)
        gaze_y: -1.0~1.0 (선택)
    """
    override suspend fun execute(args: Map<String, String>): String {
        val emotion = args["emotion"] ?: "NEUTRAL"
        val intensity = args["intensity"]?.toFloatOrNull() ?: 1.0f
        // MessageClient로 워치에 전송
        wearableManager.sendEmotionCommand(emotion, intensity)
        return "워치 감정이 $emotion (강도: $intensity)으로 변경되었습니다"
    }
}
```

---

## 6. 연동 시나리오 4가지

### 시나리오 1: LLM 대화 중 감정 표현
```
사용자: "오늘 정말 좋은 일이 있었어!"
  → LLM 추론 → [watch_emotion: HAPPY, 0.9] 도구 호출
  → MessageClient → 워치 EmotionEngine.setEmotion(HAPPY)
  → 로봇눈이 행복한 표정으로 변환
  → LLM 응답: "정말 좋은 소식이네요! 어떤 일이었나요?"
```

### 시나리오 2: 워치 센서 → LLM 컨텍스트 인식
```
워치 센서: 심박수 급등(72→110) + 빠른 걸음
  → MessageClient → NPU Agent EventBus
  → LLM 컨텍스트에 주입: "사용자가 운동 중입니다"
  → 자율 행동: [watch_emotion: EXCITED, 0.7]
  → 로봇눈이 신나는 표정으로 응원
```

### 시나리오 3: 음성 → LLM → 감정 + 텍스트 + TTS
```
음성 입력 → STT → LLM 추론
  → 동시 전송: 텍스트 응답 + 감정 명령 + TTS 오디오
  → 워치: 입 벌리는 애니메이션 + 감정 표현 동기화
```

### 시나리오 4: 자율 감정 생활 패턴
```
하트비트 (3분 간격):
  → LLM이 시간/센서/이전 대화를 고려
  → 아침: SLEEPY → NEUTRAL → CURIOUS
  → 운동 감지: EXCITED
  → 오랜 미사용: BORED → SLEEPY
```

---

## 7. 개발 로드맵

### Phase 1: 기본 연결 (2주)
- [ ] Wearable Data Layer 통신 모듈 (스마트폰 측)
- [ ] watch_aibo에 MessageClient 수신 리스너 추가
- [ ] JSON 프로토콜 정의 및 파싱
- [ ] `WatchEmotionTool` 구현 → ToolRouter 등록
- [ ] 기본 감정 명령 전달 테스트 (12종)
- [ ] 연결 상태 모니터링 UI

### Phase 2: 양방향 연동 (3주)
- [ ] 워치 센서 데이터 스마트폰 전달
- [ ] LLM 감정 분석 로직 (키워드 + 도구 호출 하이브리드)
- [ ] `WatchGazeTool` 구현 (시선 제어)
- [ ] 시스템 프롬프트에 감정 표현 가이드 추가
- [ ] 하트비트 자율 감정 표현
- [ ] 배터리 최적화 (이벤트 배치, 전력 프로필 연동)

### Phase 3: 고급 기능 (4주)
- [ ] 음성 입력 → STT → LLM → 감정 동기화
- [ ] TTS 출력과 입 애니메이션 동기화
- [ ] 성격 시스템 연동 (LLM 페르소나 ↔ BehaviorController)
- [ ] 학습형 감정 패턴 (EpisodicMemory 활용)
- [ ] 알림 연동 (전화/메시지 → 감정 반응)

---

## 8. 기술적 리스크 및 대응

| 리스크 | 영향 | 대응 |
|--------|------|------|
| LLM 추론 지연 (~3.5초 for 3B) | 감정 표현 늦어짐 | 스트리밍 + 키워드 하이브리드 감정 감지 |
| 워치 배터리 소모 | 활성 시 +15% | 이벤트 배치(5초 버퍼), 유휴 시 풀링 중단 |
| Wearable Data Layer 연결 끊김 | 명령 유실 | 큐잉 + 재전송, 워치 자율 감정 폴백 |
| 모델 한국어 품질 | 감정 분석 오류 | Qwen2.5-3B (한국어 최적), 감정 키워드 사전 보조 |
| cDSP 32비트 주소 제한 (4GB) | 대형 모델 불가 | 3B 모델 집중, Q4 양자화 |

---

## 9. 제품 컨셉 후보

### A. AI 반려 로봇눈 (Emotional AI Companion)
- 스마트워치가 "작은 로봇 친구"
- LLM이 사용자의 말과 행동을 이해하고 감정으로 반응
- 시간대/활동/대화 맥락에 따라 자율적 감정 생활

### B. 스마트 표정 인터페이스 (Expressive AI Interface)
- LLM 에이전트의 상태를 시각적으로 표현
- 추론 중 → CURIOUS, 성공 → HAPPY, 오류 → CONFUSED
- 에이전트 작업 진행률을 눈 애니메이션으로 표현

### C. 소셜 로봇 워치 (Social Robot Watch)
- 알림/메시지에 감정적으로 반응
- 사용자의 건강 데이터에 공감 표현
- 일기장/대화 기반 감정 기록 및 시각화

---

## 부록: 상세 보고서 링크

각 보고서에서 더 깊은 분석을 확인할 수 있습니다:

1. **[watch_aibo 심층 분석](analysis_watch_aibo_deep.md)** — 31개 파일의 전체 아키텍처, 10단계 업데이트 파이프라인, 렌더링 시스템, 전원 관리 상세
2. **[NPU Agent 심층 분석](analysis_npu_agent_deep.md)** — 38개 파일의 에이전트 루프, 도구 시스템, 메모리 계층, 샌드박스 시스템 상세
3. **[LLM 인프라 분석](analysis_llm_infra_deep.md)** — 4계층 NPU 스택, JNI 브릿지, Hexagon HTP 백엔드, cui-llama.rn 비교 분석
4. **[통합 전략 분석](analysis_integration_strategy.md)** — 기존 14건 보고서 종합, 통신 프로토콜 설계, 4가지 시나리오 상세, 3-Phase 로드맵
