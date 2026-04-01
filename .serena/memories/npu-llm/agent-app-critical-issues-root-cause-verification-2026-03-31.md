# NPU Agent APP 핵심 문제 근본 원인 검증 결과 (2026-03-31)

## 검증 방법: 웹 조사 + 소스코드 대조 + 디바이스 로그 확인

---

## 가정 1: PTY 터미널 무응답 — 검증 결과: 복합 원인

### 확인된 사실
- 디바이스 로그에 PTY 관련 로그 **전혀 없음** → PTY 세션이 한 번도 생성되지 않았을 가능성
- rootfs 미설치 상태이므로 `/system/bin/sh` 폴백 경로 사용
- PTY fd는 유효하게 반환되나, 셸이 즉시 종료 시 EOF 발생 → 사일런트 실패

### Termux와 비교한 JNI 차이점 (5가지)
1. **PID 미반환**: Termux는 pid를 Java로 전달, 우리는 fd만 반환 → waitFor 불가
2. **시그널 미해제**: Termux는 자식에서 sigprocmask로 모든 시그널 해제, 우리는 안 함 → 셸 행이 가능
3. **FD 미정리**: Termux는 자식에서 /proc/self/fd 순회하며 3 이상 fd 닫기, 우리는 안 함 → 수백 개 fd 누수
4. **환경변수**: Termux는 clearenv() 후 설정, 우리는 기존에 추가 → Android 환경변수 오염
5. **PTY 생성**: Termux는 수동 /dev/ptmx + setsid + dup2, 우리는 forkpty 편의함수

### TerminalScreen UI 버그
- `collectAsState()`가 빠른 연속 emit을 드롭 → 올바른 패턴은 `LaunchedEffect` 내 직접 `flow.collect`

---

## 가정 2: proot 샌드박스 미완성 — 검증 결과: 완전 미구현

### 확인된 사실
1. **proot 바이너리**: APK에 번들 안됨, 디바이스에 없음, 다운로드 코드 없음
2. **proot 인자**: `-r rootfs` 등 필수 인자 전달 코드 없음 (TODO 주석만 존재)
3. **JNI 인터페이스**: `args` 파라미터가 없어서 구조적으로 인자 전달 불가
4. **execvp 실패**: 바이너리 미존재 → _exit(127) → 부모가 EOF 수신 → 사일런트 종료

### proot 최소 호출 형식 (Termux proot-distro 참조)
```
proot -r /path/to/rootfs -0 -b /dev -b /proc -b /sys -w /root /bin/bash --login
```

---

## 가정 3: LLM 도구 호출 형식 — 검증 결과: 태그는 일치, 프롬프트 구조 불일치

### 확인된 사실
1. **`<tool_call>` 태그**: Qwen 2.5 공식 학습 형식과 **완전 일치** (tokenizer_config.json 확인)
2. **ChatML 토큰 미사용**: Qwen 2.5는 `<|im_start|>role\n...<|im_end|>` 형식으로 학습됨, 우리는 `[role]` 사용 → 모델 혼란 가능
3. **`<tools>` 태그 미사용**: 공식 형식은 도구를 `<tools>` XML 안에 JSON Schema로 정의, 우리는 한국어 마크다운
4. **3B 모델 한계**: tool calling restraint 부족, 할루시네이션 가능 (7B가 sweet spot)

### 권장 변경
- ChatML 토큰 적용 (`<|im_start|>`, `<|im_end|>`)
- `<tools>` 태그 + JSON Schema로 도구 정의
- 도구 지시문은 영어 사용 (모델 학습 데이터와 일치)
