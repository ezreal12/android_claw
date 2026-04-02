# 에이전틱 루프 5대 결함 수정 설계

> 작성일: 2026-04-01
> 상태: 승인됨

## 문제 요약

로그 분석 결과 LLM이 도구를 호출하지 않고 텍스트/할루시네이션만 생성하는 문제 발견.
근본 원인 5가지를 식별하고 통합 수정 설계를 완료함.

## 수정 1: 단일 AGENT Config

- `GenerateConfig.AGENT` 프리셋 추가 (temp=0.1, topK=10, topP=0.9, maxTokens=1024)
- AgenticLoop의 이중 config (chatConfig/toolConfig) 제거 → 단일 agentConfig
- Settings UI 값은 AgenticLoop에 전달하지 않음

## 수정 2: "도구 필수" 원칙

- 시스템 프롬프트에 "모든 응답은 반드시 도구를 통해 수행. 사용자에게 말할 때는 notify_user 사용" 추가
- 텍스트 전용 응답 = 파싱 에러로 처리 (기존 consecutiveParseErrors 재시도 경로 재활용)
- Turn 1에서 텍스트만 나오면 "[시스템] 반드시 도구를 사용하세요" 피드백 후 재시도
- 2번 연속 실패 시 텍스트 수락 (무한 루프 방지)

## 수정 3: 초기화 전 메시지 차단 + UI 피드백

- `initialized` StateFlow 추가, sendMessage에서 가드
- 초기화 전 메시지 시 UI에 "에이전트가 아직 준비되지 않았습니다" 표시

## 수정 4: 하트비트 → 유휴 타임아웃

- HeartbeatScheduler 클래스 삭제
- 이벤트 루프를 `withTimeoutOrNull(3분)` 패턴으로 재구성
- 3분간 이벤트 없음 = 하트비트 실행
- 단일 while 루프 → 동시 실행 불가능 → mutex 불필요

## 수정 5: 모든 상태 실시간 UI 피드백

- AgenticLoop에 `onStatus: ((String) -> Unit)?` 콜백 추가
- 모델 로딩, LLM 추론, 도구 실행, 재시도, 에러 등 모든 상황을 UI에 표시
- "status" 역할 메시지로 채팅 UI에 표시

## 수정 파일 목록

| 파일 | 작업 |
|------|------|
| `GenerateConfig.kt` | AGENT 프리셋 추가 |
| `AgenticLoop.kt` | 전면 수정 (config 통합, 도구 필수, onStatus, 시스템 프롬프트) |
| `AgentController.kt` | 전면 수정 (이벤트 루프, initialized 가드, UI 피드백) |
| `HeartbeatScheduler.kt` | 삭제 |
| `EventBus.kt` | Heartbeat 이벤트 제거 (선택) |
| Chat UI (Composable) | status 메시지 스타일 적용 |

## 병렬화 전략

### Phase 1 (병렬 — 독립적 파일 변경)
- Agent A: `GenerateConfig.kt` AGENT 프리셋 추가
- Agent B: `HeartbeatScheduler.kt` 삭제 + `EventBus.kt` 정리

### Phase 2 (순차 — 핵심 로직, Phase 1 결과 필요)
- `AgenticLoop.kt` 전면 수정
- `AgentController.kt` 전면 수정

### Phase 3 (병렬 — Phase 2 결과 필요)
- Agent C: Chat UI에 status 메시지 스타일 적용
- Agent D: 빌드 검증 + 디바이스 테스트
