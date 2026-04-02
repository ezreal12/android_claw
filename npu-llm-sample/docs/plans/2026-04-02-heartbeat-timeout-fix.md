# 하트비트 타임아웃 수정 플랜

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Yi 6B의 600초 타임아웃이 AgenticLoop에 실제 적용되도록 버그를 수정한다.

**Architecture:** AgentController.initialize()에서 현재 모델의 ModelInfo.timeoutMs를 읽어 modelTimeoutMs에 반영하는 1줄 추가. 로깅으로 적용 확인.

**Tech Stack:** Kotlin, Android

---

### Task 1: AgentController에서 모델별 타임아웃 자동 적용

**Files:**
- Modify: `app-agent/src/main/java/com/example/npuagent/agent/AgentController.kt`

**Step 1: initialize()에서 현재 모델의 timeoutMs를 적용**

현재 initialize()는 modelPath와 ModelConfig만 받습니다. ModelInfo의 timeoutMs를 전달하는 가장 단순한 방법: initialize()에 timeoutMs 파라미터 추가.

```kotlin
suspend fun initialize(modelPath: String, config: ModelConfig = modelConfig, timeoutMs: Long = 300_000L) {
    ...
    modelTimeoutMs = timeoutMs
    Log.i(TAG, "Model timeout set: ${modelTimeoutMs}ms")
    agenticLoop = AgenticLoop(engine, toolRouter, memory, timeoutMs = modelTimeoutMs) { ... }
    ...
}
```

또는 더 간단하게: modelTimeoutMs를 MainViewModel에서 initialize() 호출 전에 설정하도록 MainViewModel 수정.

**Step 2: MainViewModel에서 모델의 timeoutMs 전달**

MainViewModel이 AgentController.initialize()를 호출하는 부분을 찾아서, 선택된 모델의 timeoutMs를 전달.

**Step 3: 빌드 확인**

Run: `./gradlew :app-agent:compileDebugKotlin`

---

### Task 2: 빌드 + 디바이스 테스트

**Step 1: 설치 + Yi 6B 에이전트 시작**
**Step 2: 로그에서 `timeout=600000ms` 확인**
**Step 3: 하트비트 또는 사용자 메시지가 타임아웃 없이 완료되는지 확인**
