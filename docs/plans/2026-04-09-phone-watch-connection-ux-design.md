# Phone-Watch 연결 UX 개선 설계

> 작성일: 2026-04-09
> 상태: 확정

## 문제

1. Phone(qwen-sandbox-agent): 워치 연결 상태 UI 전무
2. Watch(watch_aibo): 폰 미연결 시 연결 유도 없이 로봇눈만 표시

## 설계 결정

| 항목 | 결정 |
|------|------|
| 워치 미연결 표현 | 찡그린 눈(ANGRY) + 이마 위치 Wi-Fi 펄싱 애니메이션 |
| Wi-Fi 아이콘 위치 | 로봇눈 사이 (이마) |
| 연결 전환 연출 | 즉시 전환 (Wi-Fi 제거 + HAPPY) |
| Phone 워치 표시 | TopBar 상태 텍스트 옆 아이콘만 (초록/회색) |
| Phone 미연결 동작 | 회색 아이콘, 에이전트 정상 작동 |

## Watch 변경사항

### 신규: PhoneConnectionManager.kt (~60줄)
- Wearable NodeClient.connectedNodes 5초 폴링
- isPhoneConnected: StateFlow<Boolean> 노출
- 싱글톤 패턴 (EmotionEngineHolder와 동일)

### 수정: RobotEyeScreen.kt
- PhoneConnectionManager.isPhoneConnected 수집
- 미연결: ANGRY 감정 강제 + Wi-Fi Canvas 오버레이
- Wi-Fi 아이콘: 신호 바 순차 펄싱 애니메이션
- 연결: 즉시 Wi-Fi 제거 + HAPPY 전환

### 수정: MainActivity.kt
- PhoneConnectionManager 초기화 (~5줄)

## Phone 변경사항

### 수정: MainViewModel.kt
- watchConnected StateFlow UI 노출 (~5줄)

### 수정: ChatScreen.kt
- TopStatusBar에 워치 아이콘 추가 (~20줄)
- 연결됨: 초록, 미연결: 회색

## 병렬 구현

```
Agent A (Watch): PhoneConnectionManager + RobotEyeScreen + MainActivity
Agent B (Phone): MainViewModel + ChatScreen TopBar
→ 완전 독립, 동시 실행 가능
```
