# NPU Agent 샌드박스 / 메모리 / 백그라운드 서비스 비판적 분석

> 분석일: 2026-04-01
> 비교 대상: OpenClaw 에이전틱 루프 런타임 아키텍처
> 분석 범위: sandbox, memory, service, tools, 전체 데이터 흐름

---

## 목차

1. [샌드박스 완성도 분석](#1-샌드박스-완성도-분석)
2. [메모리 시스템 비판적 분석](#2-메모리-시스템-비판적-분석)
3. [백그라운드 서비스 분석](#3-백그라운드-서비스-분석)
4. [ShellTool executeCommand() 분석](#4-shelltool-executecommand-분석)
5. [전체 데이터 흐름 분석](#5-전체-데이터-흐름-분석)
6. [개선 우선순위 제안](#6-개선-우선순위-제안)

---

## 1. 샌드박스 완성도 분석

### 1.1 현재 구현 상태

#### proot 바이너리 추출 — 동작하지만 반쪽짜리

`SandboxManager.extractProot()`는 APK assets에서 `sandbox/proot` 바이너리를 `filesDir/bin/proot`로 복사하고 실행 권한을 부여한다. 코드 자체는 정상이다.

```kotlin
// SandboxManager.kt:27-46
private fun extractProot() {
    val prootFile = File(binDir, "proot")
    if (prootFile.exists()) return  // 이미 존재하면 스킵
    context.assets.open(PROOT_ASSET_PATH).use { input ->
        prootFile.outputStream().use { output -> input.copyTo(output) }
    }
    Os.chmod(prootFile.absolutePath, PROOT_FILE_MODE)  // 0755
}
```

**문제점:**
- `assets/sandbox/proot` 바이너리가 실제로 APK에 번들되어 있는지 빌드 시점에서 검증하지 않는다. 만약 없으면 `IOException`이 발생하고 `catch`에서 로그만 찍고 넘어간다 — 이후 `createSession()`에서 proot 경로로 subprocess를 만들려다 `execvp` 실패로 exit code 127을 받게 되지만, 이 에러는 PTY read에서 "셸 프로세스 종료"라는 모호한 메시지로만 나타난다.
- 바이너리 버전 관리가 없다. 앱 업데이트 시 새 proot 바이너리를 덮어써야 하는데, `exists()` 체크 때문에 영원히 구버전이 남는다.

#### rootfs 다운로드 — 코드만 존재, 호출하는 곳이 없음

`RootfsInstaller`는 완전한 다운로드+압축해제 로직을 갖추고 있다. Ubuntu 24.04 ARM64 base tarball (~45MB)을 다운로드하고 `tar xzf`로 풀어서 `filesDir/ubuntu-rootfs/`에 설치한다. 그러나:

```
전체 코드베이스에서 RootfsInstaller.install()을 호출하는 곳이 단 한 곳도 없다.
```

UI에서도, AgentController에서도, 어디서도 rootfs 설치를 트리거하지 않는다. 따라서 `SandboxManager.isRootfsInstalled()`는 항상 `false`를 반환하고, 모든 세션은 fallback인 `/system/bin/sh`로 생성된다.

**현실적 결과:** 현재 앱의 "샌드박스"는 proot+Ubuntu가 아니라 Android의 vanilla `sh` 셸이다. `apt`, `sudo`, `python`, `gcc` 등 Ubuntu 패키지를 사용할 수 없다.

#### proot 인자 전달 — 올바르게 구현됨

rootfs가 설치되었다고 가정하면, proot 인자 구성은 올바르다:

```kotlin
cmd = "${binDir.absolutePath}/proot"
args = arrayOf(
    "-r", rootfsDir.absolutePath,   // rootfs
    "-0",                            // fake root (UID 0)
    "-b", "/dev", "-b", "/proc", "-b", "/sys",
    "-w", "/root",
    "--link2symlink", "--kill-on-exit",
    "/bin/bash", "--login"
)
```

`-0` (fake root), `-b` (bind mount), `--link2symlink`, `--kill-on-exit` 등 Termux proot-distro와 동일한 패턴이다. 단, 실제 동작 검증은 rootfs 부재로 불가능하다.

#### PTY 세션 — JNI 레벨에서는 견고함

`pty_jni.cpp`는 Termux 패턴을 충실히 따른다:

1. `forkpty()` — Android Bionic libc의 PTY 지원을 직접 사용
2. 자식 프로세스에서 시그널 언블록 (`sigfillset` + `SIG_UNBLOCK`)
3. Android Java 프로세스에서 누수된 fd를 `/proc/self/fd` 스캔으로 정리
4. `putenv()`로 환경변수 설정
5. `execvp()`로 셸 실행

이것은 올바르게 구현되어 있다. 다만:

**문제점:**
- `nativeWaitFor(pid)`가 정의되어 있으나, `SandboxManager`에서 PID를 저장하지 않는다. `nativeCreateSubprocess()`는 PTY master fd만 반환하고 child PID는 버린다. 좀비 프로세스 회수가 불가능하다.
- `nativeClose(fd)` 호출 시 child 프로세스에 SIGHUP이 전달되는데, 이에 대한 처리가 없다. proot 하위 프로세스가 정리되지 않을 수 있다.

### 1.2 OpenClaw과의 비교: Docker sandbox vs proot sandbox

| 항목 | OpenClaw | NPU Agent (현재) |
|------|----------|------------------|
| **격리 기술** | Docker 컨테이너 (Linux namespaces + cgroups) | proot (ptrace 기반 userland) — 미동작, /system/bin/sh fallback |
| **파일시스템 격리** | 완전한 격리 (overlay fs) | 없음 (앱 데이터 디렉토리 직접 접근) |
| **네트워크 격리** | Docker bridge network | 없음 (호스트 네트워크 공유) |
| **리소스 제한** | cgroups (CPU, memory limits) | 없음 |
| **프로세스 격리** | PID namespace | 없음 (Android 앱 프로세스 내) |
| **보안 정책** | safeBins allowlist, env 변수 필터링, 승인 시스템 | 없음 |
| **셸 환경** | 완전한 Ubuntu/Debian (apt, python, node 등) | Android /system/bin/sh (toybox 한정 명령) |
| **타임아웃** | 명령별 timeout + background + yieldMs | 30초 고정 |

**격리 수준 차이의 의미:** OpenClaw에서는 에이전트가 `rm -rf /`를 실행해도 Docker 컨테이너만 파괴된다. 우리 앱에서는 같은 명령이 앱의 전체 filesDir를 삭제할 수 있다 — 메모리 데이터, rootfs, 모델 파일 모두 포함.

### 1.3 보안 취약점

#### FileTools: Path Traversal

```kotlin
// FileTools.kt:21
val file = File(baseDir, path)
```

`path`가 `../../data/data/com.other.app/databases/secret.db` 같은 값이면 baseDir 바깥의 파일에 접근할 수 있다. `file.canonicalPath.startsWith(baseDir.canonicalPath)` 같은 경로 검증이 전혀 없다. LLM이 악의적 프롬프트 인젝션을 받으면 앱 데이터 디렉토리 전체를 읽거나 덮어쓸 수 있다.

#### ShellTool: 명령 필터링 없음

```kotlin
// ShellTool.kt:29
val output = session.executeCommand(command, timeoutMs = 30000)
```

어떤 명령이든 무조건 실행한다. OpenClaw은 `safeBins` allowlist, `strictInlineEval`, `exec-approvals.json` 등 다중 방어막이 있다. 우리 앱은:
- `rm -rf /` 실행 가능
- `cat /proc/self/environ` 으로 환경변수 유출 가능
- 네트워크 명령으로 데이터 외부 전송 가능 (curl, wget 등 — Android sh에서는 제한적이지만 proot+rootfs 시 완전 가능)

---

## 2. 메모리 시스템 비판적 분석

### 2.1 CoreMemory — 파일 기반, Race Condition

```kotlin
// CoreMemory.kt:63-66
fun addTask(task: AgentTask) {
    val tasks = getTaskQueue().toMutableList()  // 1. 파일 읽기
    tasks.add(task)                              // 2. 수정
    saveTaskQueue(tasks)                          // 3. 파일 쓰기
}
```

이것은 전형적인 **read-modify-write race condition**이다. 하트비트와 사용자 요청이 동시에 task를 추가하면 하나가 유실된다. `AgenticLoop`에서 `loopMutex`로 직렬화하고 있긴 하지만, 이것은 AgenticLoop 레벨의 보호이지 CoreMemory 레벨의 보호가 아니다. MemoryTools에서 직접 CoreMemory를 호출하는 경로에서는 mutex 없이 접근한다.

**동일한 패턴이 반복된다:**
- `updateTask()` — read + modify + write
- `removeCompletedTasks()` — read + filter + write
- `completeTask()` → `updateTask()` — 같은 문제

파일 I/O는 Android에서 상대적으로 느리다. NAND flash write는 10~100ms가 걸릴 수 있다. `File.writeText()`는 `FileOutputStream` → truncate → write 순서이므로, write 도중 앱이 크래시하면 데이터가 손실된다. `AtomicFile`이나 write-to-temp-then-rename 패턴이 필요하다.

**토큰 예산 분석:**
```
IDENTITY.md 기본값: ~100자 → ~50 tokens
USER_PROFILE.md 기본값: ~60자 → ~30 tokens
TASK_QUEUE: 빈 상태 "할 일 없음" → ~10 tokens
합계: ~90 tokens (최소)
```

사용자 프로필이 업데이트되고 task가 쌓이면 Core Memory만 200~500 tokens를 소비할 수 있다. n_ctx=4096에서 이것은 5~12%를 차지한다.

### 2.2 EpisodicMemory — SQLite 기반, 구조적 문제

#### 스키마 설계

```sql
CREATE TABLE episodes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    timestamp INTEGER NOT NULL,
    type TEXT NOT NULL,         -- "chat", "heartbeat", "tool_result", "action"
    role TEXT NOT NULL,          -- "user", "assistant", "system", "tool"
    content TEXT NOT NULL,
    summary TEXT,                -- 항상 NULL (요약 생성 로직 없음)
    metadata TEXT                -- JSON 문자열 또는 NULL
)
```

**문제점:**
1. `summary` 컬럼은 한 번도 쓰이지 않는다. `addEpisode()`에서 summary 파라미터가 없다. 스키마에만 존재하는 유령 컬럼이다.
2. 인덱스는 `timestamp`와 `type`에만 있다. `searchByKeyword()`는 `content LIKE '%keyword%'`를 사용하는데, 이는 Full Table Scan이다. FTS (Full Text Search) 인덱스가 없으므로 에피소드가 수천 개 쌓이면 검색이 느려진다.
3. `metadata`가 자유 형식 JSON 문자열이다. 쿼리 불가능하고 파싱해야 한다.

#### 출력 절삭 — 200자

```kotlin
// EpisodicMemory.kt:109
appendLine("[$time][${e.type}][${e.role}] ${e.content.take(200)}")
```

`toRecentContextBlock()`에서 각 에피소드를 200자로 자른다. 도구 결과가 수천 자일 수 있는데, 이 중 200자만 컨텍스트에 들어간다. 이것은 LLM이 과거 도구 실행 결과를 거의 기억하지 못한다는 뜻이다.

**토큰 예산 분석:**
```
maxEntries=10일 때:
- 헤더 "## 최근 활동": ~5 tokens
- 각 에피소드: [시간][타입][역할] + 200자 ≈ ~80 tokens
- 최대: 10 × 80 = 800 tokens
- 하트비트 요약 3개: ~60 tokens

합계: ~865 tokens (최대)
```

#### 데이터 무한 증가

`pruneOldEpisodes(keepDays=30)`가 정의되어 있지만, 이를 호출하는 코드가 없다. 30일이 지나도 에피소드는 삭제되지 않는다. 하트비트가 3분마다 에피소드를 추가하므로:
```
1일 = 480개 에피소드 (하트비트만)
30일 = 14,400개
1년 = 175,200개
```

SQLite 자체는 이 정도를 처리할 수 있지만, `LIKE '%keyword%'` 검색은 점점 느려진다.

### 2.3 ProceduralMemory — JSON 파일, O(N) 모든 연산

```kotlin
// ProceduralMemory.kt:30-53
private fun loadAll(): MutableList<Procedure> {
    val arr = JSONArray(procFile.readText())  // 전체 파일 읽기
    // ... 모든 프로시저를 파싱
}

private fun saveAll(procs: List<Procedure>) {
    procFile.writeText(arr.toString(2))  // 전체 파일 쓰기
}
```

**모든 연산이 O(N)이다:**
- `getProcedure(name)` — 전체 로드 후 `find`
- `saveProcedure(procedure)` — 전체 로드 + 전체 저장
- `recordSuccess(name)` — 전체 로드 + 전체 저장
- `recordFailure(name)` — 전체 로드 + 전체 저장

`loadAll()` → `saveAll()` 패턴이 CoreMemory와 동일한 read-modify-write race condition을 가진다. 그리고 동시 접근 보호가 전혀 없다 (`synchronized`, `Mutex`, `ReentrantLock` 등 없음).

### 2.4 OpenClaw vs 우리 앱: 메모리 아키텍처 비교

| 항목 | OpenClaw | NPU Agent |
|------|----------|-----------|
| **시맨틱 검색** | QMD 벡터 검색 (memory_search) | 없음 (LIKE '%keyword%' 뿐) |
| **메모리 계층** | 4계층 (Bootstrap → Daily → Context → Vector) | 3계층 (Core → Episodic → Procedural) |
| **자기 편집** | 에이전트가 SOUL.md, USER.md 등을 직접 수정 | identity/user_profile 텍스트 덮어쓰기만 가능 |
| **컨텍스트 압축** | memoryFlush + 요약 기반 compaction | 없음 (n_ctx 초과 시 그냥 잘림) |
| **메모리 플러시** | 압축 전 중요 정보를 memory/YYYY-MM-DD.md에 저장 | 없음 |
| **벡터 임베딩** | QMD 사용 | 없음 |
| **Bootstrap 파일** | 8개 (AGENTS, SOUL, USER, IDENTITY, TOOLS, MEMORY, HEARTBEAT, BOOTSTRAP) | 2개 (IDENTITY, USER_PROFILE) |
| **일일 메모리** | memory/YYYY-MM-DD.md 자동 생성 | 없음 |
| **최대 컨텍스트** | 128K~200K tokens | 4,096 tokens |

**핵심 격차: 벡터 검색 부재**

OpenClaw의 `memory_search`는 시맨틱 유사도로 과거 경험을 검색한다. "비슷한 작업을 과거에 어떻게 해결했는지"를 찾을 수 있다. 우리 앱은 키워드 매칭만 가능하다. "Python 설치"를 검색하면 "파이썬을 설치했다"는 찾지 못한다.

Serena 메모리 조사에 따르면, 모바일에서 사용 가능한 경량 벡터 DB 옵션이 있다:
- **ObjectBox**: < 1MB 바이너리, HNSW 인덱스 내장
- **sqlite-vec**: SQLite 확장, 기존 인프라 활용 가능
- **EmbeddingGemma**: 308M, 768차원, 15ms 미만 추론

이 중 sqlite-vec가 가장 현실적이다 (이미 SQLite를 사용 중이므로).

### 2.5 토큰 예산 총계 (n_ctx=4096)

```
시스템 프롬프트 구성:
├── Core Memory (identity + user_profile + tasks):  ~90-500 tokens
├── Tool Definitions (8개 도구 JSON 스키마):         ~600-800 tokens
├── 하트비트 모드 안내 (해당 시):                     ~100 tokens
├── 컨텍스트 블록 (최근 에피소드 10개):               ~865 tokens
└── 사용자 메시지 + 대화 이력:                        ~???

시스템 프롬프트만으로: ~1,555 - 2,265 tokens (38% - 55%)
```

**n_ctx=4096에서 시스템 프롬프트가 절반 이상을 소비한다.** 사용자 메시지와 대화 이력을 위한 공간이 극히 제한된다. 도구 호출 + 결과를 포함하면 2턴 이상의 대화가 거의 불가능하다.

OpenClaw은 128K~200K tokens 컨텍스트를 사용하므로 이 문제가 없다. 우리는 3B 모델의 4K 컨텍스트 안에 모든 것을 압축해 넣어야 한다.

---

## 3. 백그라운드 서비스 분석

### 3.1 AgentForegroundService — 정의되었지만 절대 시작되지 않음 (Dead Code)

```kotlin
// AgentForegroundService.kt:20-27
companion object {
    fun start(context: Context) {
        val intent = Intent(context, AgentForegroundService::class.java)
        context.startForegroundService(intent)
    }
    fun stop(context: Context) {
        context.stopService(Intent(context, AgentForegroundService::class.java))
    }
}
```

**전체 코드베이스에서 `AgentForegroundService.start()`를 호출하는 곳이 단 한 곳도 없다.**

이 서비스는 다음을 제공하도록 설계되었다:
- Foreground notification ("AI 에이전트 동작 중")
- `PARTIAL_WAKE_LOCK` (10시간)
- `START_STICKY` (시스템 종료 후 재시작)

그러나 이 서비스가 시작되지 않으므로, 위의 모든 것이 동작하지 않는다.

### 3.2 HeartbeatScheduler — ViewModel 수명에 종속

```kotlin
// HeartbeatScheduler.kt:6
class HeartbeatScheduler(private val scope: CoroutineScope)

// AgentController.kt:28-29
private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private val heartbeat = HeartbeatScheduler(scope)
```

`HeartbeatScheduler`는 `AgentController`의 `CoroutineScope`에서 실행된다. `AgentController`는 ViewModel 또는 Activity에서 생성되므로:

1. **사용자가 앱을 백그라운드로 보내면** → Activity가 onStop → 잠시 후 onDestroy → ViewModel.onCleared() → scope.cancel() → **하트비트 중지**
2. **시스템이 메모리 회수하면** → 프로세스 자체가 종료 → **모든 것 중지**

**자율 에이전트의 근본적 모순:** "사용자가 없을 때도 행동한다"는 요구사항이 있는데, 사용자가 앱을 닫으면 에이전트가 죽는다.

### 3.3 Samsung Freecesss — 더 큰 문제

Galaxy S25 Ultra는 Samsung의 독자적 배터리 최적화인 **Freecesss**(Free + Process)를 적용한다:
- 사용하지 않는 앱의 프로세스를 **SIGSTOP**으로 동결
- Foreground Service가 있어도 **15분 후 동결 가능**
- `PARTIAL_WAKE_LOCK`이 있어도 Doze 모드에서 **무시될 수 있음**
- One UI의 "백그라운드 사용량 제한" 설정에 의해 강제 종료 가능

설사 `AgentForegroundService`를 정상적으로 시작한다 해도, Samsung 기기에서 장기간 생존이 보장되지 않는다.

### 3.4 OpenClaw과의 비교: 영속성

| 항목 | OpenClaw | NPU Agent |
|------|----------|-----------|
| **런타임** | 영구 서버 프로세스 (Gateway → Agent Runtime) | 앱 프로세스 내 CoroutineScope |
| **하트비트** | cron 기반 (OS 레벨 스케줄러) | CoroutineScope.launch + delay() |
| **백그라운드** | 서버이므로 항상 실행 | 앱 포그라운드일 때만 실행 |
| **재시작** | systemd/pm2 등으로 자동 재시작 | 없음 (START_STICKY 미사용) |
| **상태 보존** | 세션 영속화 (persistence 단계) | 없음 (프로세스 종료 시 모든 상태 소실) |

**현실:** 현재 NPU Agent는 "자율 에이전트"가 아니라 "사용자가 앱을 보고 있을 때만 동작하는 챗봇"이다.

### 3.5 가능한 개선 방향

Android에서 장기 백그라운드 실행을 위한 현실적 옵션:

1. **WorkManager + Periodic Work** — 최소 15분 간격, 정확한 타이밍 보장 없음
2. **AlarmManager + setExactAndAllowWhileIdle** — Doze 모드에서도 실행, 하지만 Samsung 기기에서 제한
3. **Foreground Service + 사용자 배터리 최적화 예외 요청** — 가장 현실적이지만 사용자 경험 저하
4. **Samsung-specific: RequestIgnoreBatteryOptimizations + 앱 백그라운드 제한 해제 안내** — OEM 종속적

어떤 방법이든 Android 플랫폼의 근본적 제약 (배터리 최적화)과 싸워야 한다. OpenClaw처럼 "항상 실행되는 서버"는 Android에서 불가능하다.

---

## 4. ShellTool executeCommand() 분석

### 4.1 Marker 기반 완료 감지

```kotlin
// PtySession.kt:77-111
suspend fun executeCommand(command: String, timeoutMs: Long = 30000): String {
    val marker = "___CMD_DONE_${System.currentTimeMillis()}___"
    val fullCommand = "$command; echo $marker\n"

    val collected = StringBuilder()
    val job = scope.launch {
        outputFlow.collect { text ->
            collected.append(text)
            if (collected.contains(marker)) {
                cancel()
            }
        }
    }

    write(fullCommand)  // ← 여기서 PTY에 쓰기

    try {
        withTimeout(timeoutMs) { job.join() }
    } catch (e: TimeoutCancellationException) {
        job.cancel()
    }
    // ... marker 제거 후 반환
}
```

### 4.2 Race Condition: 수집이 쓰기 이후에 시작될 수 있음

코드를 자세히 보면:

```kotlin
val job = scope.launch {     // (A) 코루틴 생성 — 아직 시작 안 됨
    outputFlow.collect { ... }
}
write(fullCommand)            // (B) PTY에 쓰기
```

`scope.launch`는 코루틴을 스케줄링하지만, `Dispatchers.Default`에서 실행된다. `write()`는 `Dispatchers.IO`에서 실행된다. **두 디스패처가 다르므로, (B)가 (A)보다 먼저 실행될 수 있다.**

만약 셸이 매우 빠르게 응답하면 (예: `echo hello`), outputFlow에 마커가 이미 emit된 후에 collect가 시작될 수 있다. `SharedFlow`의 `replay=100`이 이를 어느 정도 완화하지만, replay 버퍼가 가득 차면 놓칠 수 있다.

**더 심각한 문제:** `outputFlow`의 `replay=100`은 100개의 **이전 emit**을 새 collector에 전달한다. 그런데 이 replay에는 이전 명령의 출력도 포함된다. 따라서 collected에는 현재 명령의 출력뿐 아니라, 이전 명령의 잔여 출력도 포함될 수 있다.

### 4.3 타임아웃: 30초 고정

```kotlin
// ShellTool.kt:29
val output = session.executeCommand(command, timeoutMs = 30000)
```

30초 타임아웃은:
- `apt update` (수 분 소요) → 타임아웃으로 실패
- `pip install tensorflow` (수십 분) → 실패
- `find / -name "*.log"` (수 분) → 실패
- `gcc -O2 large_project.c` (수 분) → 실패

OpenClaw은 명령별 `timeout` 파라미터와 `background: true` 옵션을 제공한다. 우리 앱은 모든 명령이 30초 안에 끝나야 한다는 가정을 하고 있다.

### 4.4 출력 절삭: 4000자

```kotlin
// ShellTool.kt:32
ToolResult(true, output.take(4000))
```

4000자를 초과하는 출력은 잘린다. LLM은 잘린 출력의 끝 부분 (에러 메시지가 보통 마지막에 나옴)을 볼 수 없다.

OpenClaw의 exec 도구는 `head`, `tail`, 또는 전체 출력을 선택할 수 있고, 큰 출력은 파일로 저장하여 `read` 도구로 접근할 수 있다.

### 4.5 OpenClaw exec 도구와의 비교

| 항목 | OpenClaw exec | NPU Agent ShellTool |
|------|---------------|---------------------|
| **타임아웃** | 명령별 timeout 파라미터 | 30초 고정 |
| **백그라운드** | background: true + process 도구 | 없음 |
| **yieldMs** | 백그라운드 전환 전 대기 시간 | 없음 |
| **PTY 지원** | pty: true/false 선택 | 항상 PTY |
| **출력 처리** | 전체/head/tail 선택 | 4000자 절삭 |
| **보안** | safeBins allowlist, 승인 시스템 | 없음 |
| **exit code** | 반환됨 | 반환되지 않음 |
| **workdir** | 명령별 지정 가능 | 고정 |
| **환경변수** | 명령별 env 지정 | 고정 |

**exit code 미반환은 치명적이다.** LLM이 `apt install python3`를 실행했을 때, 출력만으로는 성공/실패를 판단하기 어려운 경우가 많다. exit code가 0인지 아닌지를 알려줘야 한다.

---

## 5. 전체 데이터 흐름 분석

### 5.1 요청-응답 데이터 흐름

```
User Input
  │
  ▼
sendMessage(message)                    [AgentController.kt:166]
  │
  ▼
EventBus.tryEmit(UserChat(message))     [EventBus.kt:27]
  │                                      ⚠️ tryEmit은 버퍼 풀이면 false 반환 — 메시지 유실
  ▼
EventBus.events.collect { event -> }    [AgentController.kt:86]
  │
  ▼
handleUserChat(message)                 [AgentController.kt:99]
  │ loopMutex.withLock                   ⚠️ 이미 잠겨있으면 대기 (하트비트 실행 중)
  │
  ▼
agenticLoop.run(userMessage=message)    [AgenticLoop.kt:29]
  │
  ├── buildSystemPrompt()               ⚠️ ~1500-2200 tokens 소비
  ├── memory.buildContextBlock()        ⚠️ ~865 tokens 추가 소비
  │
  ▼
engine.generate(fullPrompt, config)     [LlmEngine]
  │                                      ⚠️ NPU 추론 — 3B 모델, 수 초 소요
  ▼
ToolCallParser.parse(llmOutput)         [ToolCallParser.kt:15]
  │                                      ⚠️ Regex 파싱 — 3B 모델의 출력 형식이 불안정할 수 있음
  │
  ├── [텍스트 응답] → 루프 종료 → UI에 표시
  │
  └── [도구 호출] → toolRouter.execute(toolCall)
                      │
                      ▼
                    ShellTool.execute()
                      │
                      ▼
                    PtySession.executeCommand()
                      │
                      ▼
                    PtySession.write() → FileOutputStream → PTY master fd
                      │
                      ▼
                    (커널) PTY slave → /system/bin/sh → 명령 실행
                      │
                      ▼
                    PTY master fd → FileInputStream → outputFlow.emit()
                      │
                      ▼
                    collected.contains(marker) → 반환
                      │
                      ▼
                    ToolResult(true, output.take(4000))
                      │
                      ▼
                    memory.onToolResult(toolName, result.output)
                      │                                      ⚠️ SQLite INSERT
                      ▼
                    conversationHistory.add("tool", result)
                      │
                      ▼
                    [다음 turn: 도구 결과 포함하여 LLM 재호출]
```

### 5.2 각 경계에서 조용히 실패하는 지점

| 경계 | 실패 모드 | 에러 처리 | 심각도 |
|------|----------|---------|--------|
| `EventBus.tryEmit()` | 버퍼 풀 (64개) → 메시지 드롭 | 반환값 무시 | **높음** — 사용자 메시지 유실 |
| `engine.generate()` | NPU 오류, OOM | `[오류` 접두사 문자열 반환 | 중간 — 루프 종료 |
| `ToolCallParser.parse()` | 3B 모델의 비정형 출력 | consecutiveParseErrors ≥ 2면 raw 출력 반환 | 중간 — 에이전트 행동 불가 |
| `toolRouter.execute()` | 알 수 없는 도구 이름 | 에러 문자열 반환 | 낮음 — LLM이 재시도 가능 |
| `PtySession.write()` | PTY fd가 닫힘 | 로그 + "[PTY 쓰기 오류]" emit | 높음 — 이후 모든 명령 실패 |
| `PtySession.executeCommand()` | 타임아웃 | 수집된 부분 출력 반환 | 중간 — 불완전한 결과 |
| `memory.onToolResult()` | SQLite 오류 | 무시 (addEpisode 내 예외 미처리) | 낮음 — 메모리 누락 |

### 5.3 가장 위험한 사일런트 실패: EventBus.tryEmit()

```kotlin
// AgentController.kt:168
EventBus.tryEmit(AgentEvent.UserChat(message))
```

`tryEmit()`의 반환값을 확인하지 않는다. `MutableSharedFlow(extraBufferCapacity=64)`이므로, 64개의 이벤트가 처리되지 않은 상태에서 65번째 이벤트는 버려진다. 사용자가 메시지를 보내도 에이전트가 반응하지 않는 상황이 발생할 수 있다 — 어떤 에러 메시지도 없이.

### 5.4 메모리 영속성 신뢰도

**Episodic Memory (SQLite):**
- `addEpisode()`는 `db.insert()`를 호출하고 반환값을 확인하지 않는다. 실패해도 조용히 넘어간다.
- 트랜잭션을 사용하지 않는다 (단일 INSERT이므로 큰 문제는 아님).
- 앱 크래시 시 SQLite의 WAL (Write-Ahead Log)이 데이터를 보호하므로, 상대적으로 안전하다.

**Core Memory (파일 기반):**
- `File.writeText()`는 atomic하지 않다. write 도중 프로세스 종료 → 파일 손상 가능.
- 특히 `TASK_QUEUE.json`은 자주 쓰여지므로 위험하다.

**Procedural Memory (JSON 파일):**
- 같은 문제. 전체 파일을 매번 다시 쓴다.

---

## 6. 개선 우선순위 제안

### 영향도 vs 노력 매트릭스

```
         높은 영향도
              │
              │  ★1 ForegroundService 연결
              │  ★2 RootfsInstaller 호출 연결
              │
              │  ★3 FileTools 경로 검증
              │  ★4 ShellTool exit code + 가변 타임아웃
              │  ★5 컨텍스트 윈도우 최적화
              │
         ─────┼──────────────────────
              │              높은 노력
              │
```

### TOP 5 개선 제안 (영향도 순)

---

#### 1위: AgentForegroundService 연결 + HeartbeatScheduler 이전

**현재 상태:** 서비스가 정의만 되어 있고 시작되지 않음. 하트비트가 CoroutineScope에 종속.
**영향:** 자율 에이전트의 핵심 기능 (백그라운드 지속 실행) 완전 미동작.
**노력:** 낮음 (1-2일)

**구체적 작업:**
- `AgentController.initialize()`에서 `AgentForegroundService.start(context)` 호출
- `HeartbeatScheduler`를 서비스의 CoroutineScope로 이전
- AndroidManifest.xml에 `<service>` 선언 확인
- 사용자에게 배터리 최적화 예외 요청 (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)
- `stop()`에서 `AgentForegroundService.stop(context)` 호출

---

#### 2위: RootfsInstaller.install() 호출 연결

**현재 상태:** rootfs 다운로드 코드가 존재하지만 호출되지 않음. 에이전트가 Android sh에서만 동작.
**영향:** proot+Ubuntu 샌드박스 미동작 → apt/sudo/python 등 사용 불가 → 에이전트 능력 극히 제한.
**노력:** 낮음-중간 (2-3일)

**구체적 작업:**
- UI에 rootfs 설치 버튼/진행률 추가
- 또는 `AgentController.initialize()`에서 자동 설치 (첫 실행 시)
- 설치 실패 시 재시도 로직
- 설치 완료 후 세션 재생성

---

#### 3위: FileTools 경로 검증 (Path Traversal 수정)

**현재 상태:** `../` 경로로 baseDir 바깥의 파일에 접근 가능.
**영향:** 보안 취약점 — LLM이 프롬프트 인젝션을 받으면 앱 데이터 전체에 접근 가능.
**노력:** 매우 낮음 (1시간)

**구체적 작업:**
```kotlin
val file = File(baseDir, path).canonicalFile
if (!file.path.startsWith(baseDir.canonicalPath)) {
    return ToolResult(false, "접근이 허용되지 않는 경로입니다")
}
```

---

#### 4위: ShellTool 개선 — exit code 반환 + 가변 타임아웃

**현재 상태:** 30초 고정 타임아웃, exit code 미반환, 4000자 절삭.
**영향:** 장시간 명령 실행 불가, LLM이 명령 성공/실패 판단 어려움.
**노력:** 중간 (2-3일)

**구체적 작업:**
- 마커에 exit code 포함: `echo "___CMD_DONE_${ts}___$?"` → exit code 파싱
- `parametersSchema`에 `timeout` 파라미터 추가 (LLM이 타임아웃 지정)
- 출력 절삭 시 head + tail 조합 (처음 2000자 + 마지막 2000자)
- collect 시작을 write 이전으로 이동하여 race condition 수정

---

#### 5위: 컨텍스트 윈도우 최적화

**현재 상태:** 시스템 프롬프트가 n_ctx=4096의 55%를 소비. 대화 공간 부족.
**영향:** 에이전트의 실질적 추론 능력 결정. 2턴 이상 도구 사용 불가.
**노력:** 중간 (3-5일)

**구체적 작업:**
- 도구 정의 간소화 (8개 → 핵심 3-4개, 설명 축약)
- 컨텍스트 블록의 에피소드 수 동적 조절 (남은 토큰에 따라)
- 시스템 프롬프트 토큰 수 측정 로직 추가
- 대화 이력 슬라이딩 윈도우 (오래된 turn 제거)
- 도구 결과의 요약 (LLM 자체 요약 or 규칙 기반 절삭)

---

### 장기 개선 (향후 2-4주)

| 순위 | 항목 | 노력 | 영향 |
|------|------|------|------|
| 6 | CoreMemory/ProceduralMemory에 AtomicFile 또는 write-rename 패턴 적용 | 1일 | 데이터 손실 방지 |
| 7 | ShellTool 명령 필터링 (위험 명령 차단 allowlist/blocklist) | 2일 | 보안 강화 |
| 8 | EpisodicMemory에 sqlite-vec 확장으로 벡터 검색 추가 | 1-2주 | 시맨틱 메모리 검색 |
| 9 | 컨텍스트 압축 (compaction) — 오래된 대화를 LLM으로 요약 | 1주 | 장기 대화 지원 |
| 10 | pruneOldEpisodes() 주기적 호출 (WorkManager) | 0.5일 | 저장소 관리 |
| 11 | EventBus를 Channel로 교체 (메시지 유실 방지) | 1일 | 안정성 |
| 12 | PID 추적 + 좀비 프로세스 회수 | 1일 | 리소스 누수 방지 |

---

## 결론

NPU Agent 앱은 OpenClaw 스타일 자율 에이전트의 **뼈대(skeleton)**를 갖추고 있지만, 현재 상태에서는 자율 에이전트로 동작하지 않는다.

**세 가지 치명적 간극:**

1. **샌드박스가 미동작** — rootfs가 설치되지 않아 proot+Ubuntu가 아닌 Android sh로 폴백. 에이전트의 실행 환경이 극히 제한됨.

2. **백그라운드 서비스가 Dead Code** — ForegroundService가 정의만 되어 있고 시작되지 않음. 하트비트 스케줄러가 앱 포그라운드에서만 동작. "자율 행동"이 앱을 닫으면 멈춤.

3. **4K 컨텍스트 윈도우에 모든 것을 우겨넣음** — 시스템 프롬프트만으로 절반 이상 소비. 벡터 검색, 컨텍스트 압축, 메모리 플러시 등 OpenClaw이 제공하는 메모리 관리 기법이 전무.

이 세 가지를 해결하지 않으면, 나머지 기능(도구 호출, 메모리 시스템, 이벤트 버스 등)이 아무리 잘 동작해도 "자율 에이전트"라는 목표에 도달할 수 없다.
