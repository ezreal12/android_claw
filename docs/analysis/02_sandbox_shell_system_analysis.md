# npu-llm-sample 샌드박스/쉘 시스템 심층 분석

## 1. 전체 아키텍처 개요

### 1.1 시스템 구성도

```
+------------------------------------------------------------------+
|                     Android Application                          |
|  +------------------------------------------------------------+  |
|  |                    Agent Layer (Kotlin)                      |  |
|  |  +----------+  +----------+  +-----------+  +----------+   |  |
|  |  | ShellTool|  |ShellBgTool| |ShellCheck |  |ShellKill |   |  |
|  |  +----+-----+  +----+-----+  +-----+-----+  +----+-----+   |  |
|  |       |             |              |              |          |  |
|  |       +------+------+--------------+--------------+          |  |
|  |              |                                               |  |
|  |  +-----------v-----------+   +------------------+            |  |
|  |  |   SandboxManager      |   | CommandRegistry  |            |  |
|  |  |  (세션 생성/관리)       |   | (작업 추적/관리)  |            |  |
|  |  +-----------+-----------+   +------------------+            |  |
|  |              |                                               |  |
|  +------------------------------------------------------------+  |
|              |                                                    |
|  +-----------v-----------+                                        |
|  |    PtySession (Kotlin) |                                       |
|  |  - executeCommand()    |                                       |
|  |  - write() / read      |                                       |
|  |  - marker 기반 완료 감지 |                                       |
|  +-----------+-----------+                                        |
|              |                                                    |
|  +-----------v-----------+                                        |
|  |   PtyNative (Kotlin)   |  <-- JNI Bridge                      |
|  +-----------+-----------+                                        |
|              |                                                    |
|  +-----------v-----------+                                        |
|  |   pty_jni.cpp (C++)    |                                       |
|  |  - forkpty()           |                                       |
|  |  - execvp()            |                                       |
|  |  - ioctl(TIOCSWINSZ)   |                                       |
|  +-----------+-----------+                                        |
|              |                                                    |
|  +-----------v-------------------------------------------+        |
|  |              proot (libproot.so)                       |        |
|  |  - 사용자 공간 파일시스템 가상화                         |        |
|  |  - ptrace 기반 시스콜 인터셉트                          |        |
|  |  - 바인드 마운트: /dev, /proc, /sys                    |        |
|  |  +--------------------------------------------------+ |        |
|  |  |         Ubuntu rootfs (ARM64, Noble 24.04)        | |        |
|  |  |  /bin/bash, apt, gcc, python3 등                   | |        |
|  |  +--------------------------------------------------+ |        |
|  +--------------------------------------------------------+        |
|                                                                    |
+------------------------------------------------------------------+
|                   Android Linux Kernel                             |
+------------------------------------------------------------------+
```

### 1.2 데이터 흐름

```
LLM (Qwen) ──tool_call──> ShellTool.execute(command)
                              |
                              v
                        PtySession.executeCommand()
                              |
                       1. UUID 기반 마커 생성
                       2. onSubscription으로 구독 준비 대기
                       3. "command; echo MARKER\n" 전송
                              |
                              v
                        PtyNative (JNI)
                              |
                              v
                     forkpty() + execvp()
                              |
                              v
                   proot --> Ubuntu rootfs
                              |
                         명령 실행
                              |
                              v
                     PTY stdout/stderr
                              |
                       4. SharedFlow로 출력 수집
                       5. 마커 감지시 수집 종료
                       6. ANSI 이스케이프 제거 + 에코 제거
                              |
                              v
                        CommandResult
                     (status, output, elapsed)
                              |
                              v
                        ToolResult
                     (LLM에게 반환)
```

---

## 2. 샌드박스 아키텍처: proot 기반 격리

### 2.1 proot의 역할과 동작 방식

proot는 **사용자 공간(user-space)** 에서 동작하는 파일시스템 가상화 도구이다. 커널 레벨의 chroot와 달리 root 권한이 필요 없으며, `ptrace` 시스템 콜을 이용하여 자식 프로세스의 시스콜을 가로채서 경로를 재작성한다.

#### 핵심 메커니즘

```
프로세스가 open("/etc/passwd") 호출
        |
        v
proot가 ptrace로 시스콜 인터셉트
        |
        v
경로 재작성: "/etc/passwd" -> "{rootfs}/etc/passwd"
        |
        v
실제 커널에 재작성된 경로로 시스콜 전달
```

#### SandboxManager의 proot 실행 설정

```kotlin
// SandboxManager.kt (56-78행)
cmd = getProotPath()   // nativeLibDir/libproot.so
args = arrayOf(
    "-r", rootfsDir.absolutePath,  // rootfs 경로
    "-0",                          // fake root (UID 0 시뮬레이션)
    "-b", "/dev",                  // 디바이스 노드 바인드
    "-b", "/proc",                 // procfs 바인드
    "-b", "/sys",                  // sysfs 바인드
    "-w", "/root",                 // 작업 디렉토리
    "--link2symlink",              // 하드링크를 심볼릭 링크로 변환
    "--kill-on-exit",              // proot 종료시 자식도 종료
    "/bin/bash", "--login"         // 초기 쉘
)
envVars = arrayOf(
    "HOME=/root",
    "TERM=xterm-256color",
    "LANG=en_US.UTF-8",
    "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
    "PROOT_TMP_DIR=${filesDir.absolutePath}/tmp",
    "PROOT_LOADER=$nativeLibDir/libproot_loader.so",
    "LD_LIBRARY_PATH=$nativeLibDir"
)
```

**주요 플래그 분석:**

| 플래그 | 역할 | 제약 |
|--------|------|------|
| `-r rootfs` | 루트 파일시스템 변경 | 실제 커널 격리 아님, ptrace 오버헤드 |
| `-0` | UID 0 시뮬레이션 (fake root) | 실제 root 아님, 커널 수준 권한 없음 |
| `-b /dev` | 호스트 디바이스 노드 공유 | 격리 없음, 호스트 디바이스 직접 접근 |
| `-b /proc` | 호스트 procfs 공유 | 호스트 프로세스 목록 노출 |
| `-b /sys` | 호스트 sysfs 공유 | 하드웨어 정보 노출 |
| `--link2symlink` | 하드링크 -> 심볼릭링크 | 일부 소프트웨어 비호환 |
| `--kill-on-exit` | 자식 프로세스 정리 | 간혹 좀비 프로세스 잔존 |

### 2.2 rootfs 설치 및 관리

#### 다운로드 및 추출 프로세스

```
RootfsInstaller.install()
        |
        v
1. isInstalled() 확인 -> bin/bash 존재 여부
        |
        v (미설치)
2. downloadTarball()
   - URL: ubuntu-base-24.04.4-base-arm64.tar.gz
   - HTTP 다운로드 (8KB 버퍼)
   - 진행률 콜백 (0.0 ~ 0.9)
        |
        v
3. extractTarball() - 순수 Java tar 파싱
   - Android toybox tar의 하드링크 미지원 대응
   - 하드링크 -> 심볼릭링크 자동 변환
   - 실행 권한 비트 보존
   - 진행률 (0.9 ~ 1.0)
        |
        v
4. 타르볼 삭제 + 검증 (bin/bash 존재 확인)
```

#### 하드링크 문제 처리 (RootfsInstaller.kt 196-209행)

```kotlin
'1' -> {
    // Hard link -- Android app dir에서 하드링크 미지원
    // 심볼릭링크로 변환, 실패시 파일 복사 fallback
    try {
        val targetRelative = outFile.parentFile?.toPath()
            ?.relativize(target.toPath())
        Files.createSymbolicLink(outFile.toPath(), targetRelative)
    } catch (_: Exception) {
        if (target.exists()) target.copyTo(outFile, overwrite = true)
    }
}
```

이 처리가 필요한 이유: Android의 앱 데이터 디렉토리(`/data/data/...`)는 일반적으로 ext4이지만, SELinux와 파일시스템 정책으로 인해 하드링크 생성이 제한된다.

### 2.3 파일 시스템 격리 수준 평가

| 격리 항목 | 수준 | 설명 |
|-----------|------|------|
| 파일시스템 경로 | **중간** | proot가 경로 재작성하나, `-b` 바인드로 /dev, /proc, /sys 직접 노출 |
| 프로세스 격리 | **없음** | /proc 바인드로 호스트 전체 프로세스 보임 |
| 네트워크 격리 | **없음** | 호스트 네트워크 스택 공유 |
| 사용자 격리 | **가짜** | `-0` fake root, 실제 UID는 앱 UID |
| 리소스 격리 | **없음** | cgroup 미적용, CPU/메모리 제한 없음 |
| 시스콜 격리 | **없음** | 모든 시스콜 허용 (Android seccomp 제외) |

**결론**: proot 기반 격리는 **편의성을 위한 환경 시뮬레이션**이지, **보안 격리가 아니다**.

---

## 3. PTY 세션 관리: 명령어 실행과 출력 캡처

### 3.1 JNI를 통한 PTY 관리

#### 네이티브 계층 구조

```
PtyNative.kt (Kotlin JNI 인터페이스)
        |
        | System.loadLibrary("npuagent_pty")
        |
        v
pty_jni.cpp (C++ 구현)
        |
        |-- nativeCreateSubprocess()  : forkpty() + execvp()
        |-- nativeResizeWindow()      : ioctl(TIOCSWINSZ)
        |-- nativeClose()             : close(fd)
        |-- nativeWaitFor()           : waitpid()
        |-- nativeSetLogPath()        : 파일 로깅 경로 설정
```

#### forkpty 기반 서브프로세스 생성 (pty_jni.cpp 68-165행)

핵심 로직:

```cpp
// 1. PTY 마스터-슬레이브 쌍 생성 + fork
pid_t pid = forkpty(&ptm, nullptr, nullptr, &ws);

if (pid == 0) {
    // 자식 프로세스 (PTY 슬레이브 측)

    // 2. Android에서 차단된 시그널 해제
    sigset_t signals_to_unblock;
    sigfillset(&signals_to_unblock);
    sigprocmask(SIG_UNBLOCK, &signals_to_unblock, nullptr);

    // 3. 부모(Android Java VM)에서 누출된 FD 정리
    // /proc/self/fd 순회하여 fd > 2 모두 닫기
    DIR* proc_fd_dir = opendir("/proc/self/fd");
    // ... fd 정리 ...

    // 4. 환경변수 설정 + 명령 실행
    execvp(cmdStr.c_str(), argv);
}

// 부모 프로세스: PTY 마스터 FD 반환
return ptm;
```

**Android 환경 대응 포인트:**
- **시그널 차단 해제**: Android JVM이 일부 시그널을 차단하고 있으므로, 자식 프로세스에서 `sigfillset + SIG_UNBLOCK`으로 전체 해제
- **FD 누출 정리**: Java 프로세스에서 열려있는 수백 개의 파일 디스크립터가 fork로 상속됨. `/proc/self/fd`를 순회하여 stdin(0), stdout(1), stderr(2) 외 모두 닫음 (Termux 패턴)

### 3.2 명령 실행 및 결과 수집 방식

#### executeCommand() 핵심 플로우 (PtySession.kt 109-205행)

```
1. UUID 기반 고유 마커 생성
   marker = "___DONE_cmd_a1b2c3d4___"

2. SharedFlow 구독 시작 (onSubscription으로 준비 대기)
   |
3. 구독 준비 완료 확인 (collectorReady.await())
   |
4. 명령 전송: "$command; echo $marker\n"
   |
5. 출력 수집 루프:
   - SharedFlow에서 텍스트 청크 수신
   - collected StringBuilder에 누적
   - "\n$marker" 또는 "\r$marker" 패턴 감지시 종료
   |
6. 후처리:
   - 마커 이전 텍스트만 추출
   - 명령 에코 제거 (PTY 에코)
   - ANSI/VT 이스케이프 시퀀스 제거
   - CommandResult 반환
```

#### 마커 기반 완료 감지의 중요 디테일

```kotlin
// 에코 구분 문제 (FIX #10, #11):
// PTY가 입력을 에코하므로 "cmd; echo ___DONE_xxx___" 자체가 출력에 나타남
// 실제 마커는 echo 명령의 결과로 "\n" 뒤에 독립 줄로 나타남

// 올바른 감지:
if (s.contains("\n$marker") || s.contains("\r$marker")) {
    // 줄바꿈 뒤의 마커만 진짜
}
```

### 3.3 타임아웃/에러 처리

#### 타임아웃 처리 체인

```
withTimeout(timeoutMs) { job.join() }
        |
        | TimeoutCancellationException
        v
cleanupAfterTimeout()
        |
        v
outputStream.write(3)  // Ctrl+C (ETX, 0x03) 전송
        |
        v
delay(500)  // 쉘 복구 대기
        |
        v
CommandResult(status=TIMED_OUT, isPartial=true)
        |
        v
CommandRegistry.register()  // 타임아웃 작업 등록
```

#### 에러 처리 매트릭스

| 상황 | 처리 | 상태 |
|------|------|------|
| 정상 완료 (마커 감지) | 마커 앞 출력 반환 | COMPLETED |
| 타임아웃 | Ctrl+C 전송 + 레지스트리 등록 | TIMED_OUT |
| 외부 취소 (코루틴) | CancellationException 재전파 | FAILED |
| PTY 읽기 에러 | 에러 메시지 emit | FAILED |
| PTY 쓰기 에러 | 에러 메시지 emit | FAILED |
| 쉘 프로세스 종료 | `bytesRead <= 0` 감지 | (세션 종료) |

---

## 4. Shell 도구의 제약 분석

### 4.1 동기/비동기 실행의 문제

#### ShellTool (동기): 블로킹 실행의 한계

```kotlin
// ShellTool.kt: 모든 명령이 완료 또는 타임아웃까지 블로킹
val result = session.executeCommand(command, timeoutMs = timeoutMs)
```

**문제점:**
1. **LLM 응답 지연**: 명령이 오래 걸리면 전체 에이전틱 루프가 블로킹됨
2. **타임아웃 한계**: 최대 180초(패키지 설치). 그 이상은 shell_bg로 전환 필요
3. **인터럽트 불가**: 타임아웃 전까지 LLM이 개입할 수 없음

#### ShellBgTool (비동기): nohup 기반의 제약

```kotlin
// ShellBgTool.kt: nohup + & + 리다이렉트
val bgCommand = "nohup sh -c '$escapedCmd' > $logFile 2>&1 & echo \$! > $pidFile"
```

**문제점:**
1. **실시간 출력 불가**: 출력을 로그 파일로 리다이렉트하므로 실시간 모니터링 불가
2. **로그 크기 제한**: `tail -c 2000`으로 마지막 2000바이트만 확인 가능
3. **PID 의존성**: nohup 프로세스의 PID 기반 관리이므로, 프로세스 트리가 복잡하면 추적 실패
4. **환경 격리 부재**: 백그라운드 프로세스도 같은 PTY 세션의 환경을 공유

### 4.2 출력 캡처 크기 제한

```
계층별 출력 크기 제한:

PtySession.outputBuffer   : 512KB (MAX_OUTPUT_BUFFER)
  -> 초과시 앞부분 50% 삭제 (절반 유지)

SharedFlow 버퍼            : 2000 항목 (extraBufferCapacity)
  -> 초과시 DROP_OLDEST (가장 오래된 청크 버림)

ShellTool 반환 출력         : 4000자 (MAX_OUTPUT_CHARS)
  -> 초과시 앞부분 잘림

ShellCheckTool 로그 출력    : 2000자 (takeLast)
  -> 마지막 2000자만 표시

CommandRegistry.lastOutput : 2000자 (takeLast)
  -> 타임아웃시 마지막 2000자만 저장
```

**실제 시나리오에서의 문제:**

```
예: "apt install build-essential" 실행

1. 패키지 매니저가 수천 줄 출력
2. SharedFlow 2000 항목 초과 -> 중간 청크 DROP
3. outputBuffer 512KB 초과 -> 앞부분 삭제
4. ShellTool이 4000자로 잘라서 LLM에 반환
5. LLM은 설치 성공 여부를 판단하기 어려움
   (에러 메시지가 중간에 있었으면 유실)
```

### 4.3 명령어 체이닝과 인터랙티브 프로세스 한계

#### 명령어 체이닝

```
지원되는 패턴:
  "cd /tmp && ls -la"                    -> OK (단일 명령으로 처리)
  "apt update && apt install vim -y"     -> OK (타임아웃 내에서)

지원되지 않는 패턴:
  "python3 -c 'x=input(); print(x)'"    -> FAIL (stdin 대기)
  "ssh user@host"                        -> FAIL (인터랙티브)
  "vim file.txt"                         -> FAIL (TUI 앱)
  "sudo apt install"                     -> FAIL (proot -0이 fake root이므로 sudo 불필요하지만 혼란 유발)
```

#### 인터랙티브 프로세스 제한

```
근본 원인: executeCommand()의 마커 기반 감지 방식

  명령 전송: "interactive_command; echo MARKER\n"
  
  문제:
  1. 인터랙티브 프로그램이 stdin을 읽으려 대기
  2. echo MARKER는 해당 프로그램의 stdin으로 들어감 (쉘 파이프가 아님)
  3. 마커가 출력되지 않음 -> 타임아웃

  결과:
  - 모든 인터랙티브 프로세스는 타임아웃으로 종료
  - yes/no 프롬프트도 처리 불가 (apt install의 -y 플래그 필수)
```

### 4.4 환경 변수 및 세션 지속성

#### 세션 모델

```
SandboxManager
  |
  +-- currentSession: PtySession? (단일 세션)
       |
       +-- 하나의 PTY (fd)
       +-- 하나의 proot + bash 프로세스
       +-- 환경 변수는 세션 전체에서 공유

특성:
  - 단일 세션: 동시에 하나의 PTY 세션만 존재
  - 세션 지속성: 앱이 살아있는 동안 유지
  - 환경 공유: export VAR=value 후 다음 명령에서 사용 가능
  - cd 지속: 디렉토리 변경이 다음 명령에 유지됨

제약:
  - 멀티 세션 미지원 (동시 여러 명령 실행 불가)
  - 세션 재생성시 이전 환경 소실 (FIX #9)
  - 백그라운드 작업과 포그라운드 작업이 같은 PTY 공유
    -> 백그라운드 출력이 포그라운드 출력에 섞일 가능성
```

---

## 5. Android 환경의 제약

### 5.1 Android 보안 정책에 의한 제한

```
+------------------------------------------+
|        Android Security Stack             |
|                                           |
|  +--------------------------------------+ |
|  | SELinux (Mandatory Access Control)    | |
|  |  - 앱 도메인 제한 (untrusted_app)     | |
|  |  - 파일 컨텍스트 강제                 | |
|  |  - 시스콜 제한                        | |
|  +--------------------------------------+ |
|  | seccomp-bpf (System Call Filter)      | |
|  |  - 위험한 시스콜 차단                 | |
|  |  - clone(NEWNS) 등 차단              | |
|  +--------------------------------------+ |
|  | App Sandbox (UID 격리)                | |
|  |  - 앱별 고유 UID                     | |
|  |  - /data/data/pkg 접근 제한          | |
|  +--------------------------------------+ |
|  | Permissions (런타임 권한)              | |
|  |  - 네트워크, 파일시스템 등            | |
|  +--------------------------------------+ |
+------------------------------------------+
```

#### 구체적 제약 사항

| 제약 | 영향 | 우회 방법 |
|------|------|-----------|
| SELinux `untrusted_app` 도메인 | 시스템 파일 수정 불가, 일부 디바이스 접근 차단 | proot로 rootfs 내부에서만 작업 |
| seccomp-bpf 시스콜 필터 | `mount()`, `pivot_root()`, `clone(NEWNS)` 등 차단 | proot가 ptrace로 우회 시도 |
| 앱 UID 격리 | 다른 앱/시스템 파일 접근 불가 | `-b` 바인드 마운트로 제한적 노출 |
| 파일시스템 제약 | 하드링크 제한, 일부 심볼릭링크 제한 | `--link2symlink` 플래그 |
| 네트워크 제약 | 특정 포트 바인딩 불가 (< 1024) | fake root (-0)으로 시뮬레이션 |
| ptrace 제한 (Android 10+) | `ptrace` 디버거 사용 제한 가능 | proot 자체가 ptrace 기반이므로 심각한 호환성 문제 |

### 5.2 proot 기반의 한계 (vs 리눅스 네이티브)

#### 성능 오버헤드

```
리눅스 네이티브 시스콜 경로:
  앱 -> 시스콜 -> 커널 -> 결과

proot 시스콜 경로:
  앱 -> 시스콜 시도
    -> ptrace STOP (커널이 proot에 통지)
    -> proot가 시스콜 인자 검사/수정
    -> ptrace CONT (시스콜 재개)
    -> 커널이 (수정된) 시스콜 실행
    -> 결과 반환
    -> (경우에 따라) proot가 결과도 수정

오버헤드: 모든 파일 관련 시스콜마다 2~4회 컨텍스트 스위치 추가
예상 성능 저하: I/O 집약적 작업에서 2~10배 느림
```

#### 호환성 문제

```
proot에서 동작하지 않거나 제한되는 기능:

1. 커널 모듈           : 로드 불가 (insmod, modprobe)
2. Docker/containerd   : namespace/cgroup 미지원
3. systemd             : PID 1이 아니므로 실행 불가
4. 네트워크 설정        : iptables, ip route 등 불가
5. 마운트 작업          : mount/umount 실제로는 불가
6. 디바이스 노드 생성   : mknod 불가
7. 일부 보안 기능       : capabilities 조작 불가
8. 패키지 매니저 일부   : post-install 스크립트에서
                          chown/chmod 실패 가능
9. 멀티스레드 ptrace    : 복잡한 멀티스레드 앱에서
                          race condition 가능
```

### 5.3 성능 오버헤드 정량 분석

```
                리눅스 네이티브    proot (Android)    차이
파일 I/O           1x              3~5x             ptrace 인터셉트
프로세스 생성       1x              5~10x            fork+exec+ptrace 설정
패키지 설치        ~30초           ~2~5분            모든 파일 작업에 ptrace
빌드 (gcc)         ~10초           ~30~60초          파일 읽기/쓰기마다 인터셉트
Python 실행        ~1초            ~2~3초            import마다 파일 접근
네트워크 I/O        1x              ~1x              네트워크 시스콜은 거의 무관
메모리 사용         기본             +50~100MB        proot 프로세스 + ptrace 오버헤드
```

---

## 6. 리눅스 네이티브 환경으로의 전환 시 고려사항

### 6.1 proot 없이 직접 제어 가능한 범위

리눅스 서버 환경에서는 proot의 제약이 완전히 해소된다:

```
+---------------------------------------------------------------+
|  리눅스 네이티브 환경에서의 가능성                               |
+---------------------------------------------------------------+
|                                                               |
|  [직접 제어 가능]                                              |
|  - 커널 시스콜 직접 호출 (ptrace 오버헤드 없음)                |
|  - 실제 chroot / pivot_root                                   |
|  - 진짜 root 권한 (또는 rootless로도 namespace 사용 가능)       |
|  - mount, cgroup, namespace 모두 사용 가능                     |
|  - Docker/Podman 컨테이너 직접 실행                            |
|  - systemd 서비스 관리                                         |
|  - 네트워크 설정 (iptables, ip route 등)                       |
|  - 패키지 매니저 정상 동작 (apt, dnf, pacman 등)                |
|                                                               |
|  [PTY 관리]                                                    |
|  - 동일한 forkpty() 접근 가능 (JNI 불필요, 직접 호출)           |
|  - 또는 Go/Rust/Python의 PTY 라이브러리 사용                   |
|  - 멀티 세션 자유롭게 생성                                      |
|                                                               |
+---------------------------------------------------------------+
```

### 6.2 보안 격리 방법 비교

```
+-------------------------------------------------------------------+
|               보안 격리 옵션 비교                                    |
+-------------------------------------------------------------------+
|                                                                   |
|  방법 1: Linux Namespace (가벼움)                                  |
|  +-------------------------------------------------------------+ |
|  | unshare --mount --pid --net --uts --ipc --user                | |
|  |                                                               | |
|  | 장점:                                                         | |
|  |  - 커널 레벨 격리 (proot 대비 근본적 보안 향상)                | |
|  |  - 오버헤드 거의 없음 (ptrace 불필요)                          | |
|  |  - rootless 모드 지원 (user namespace)                        | |
|  |                                                               | |
|  | 단점:                                                         | |
|  |  - 네트워크 격리 설정 복잡 (veth pair 등)                     | |
|  |  - rootfs 직접 관리 필요                                      | |
|  |  - 커널 버전 의존 (4.18+)                                     | |
|  +-------------------------------------------------------------+ |
|                                                                   |
|  방법 2: Docker/Podman 컨테이너 (중간)                             |
|  +-------------------------------------------------------------+ |
|  | docker run --rm -it ubuntu:24.04 /bin/bash                    | |
|  |                                                               | |
|  | 장점:                                                         | |
|  |  - 이미지 관리 자동화 (pull/push)                             | |
|  |  - 네트워크, 볼륨, 리소스 제한 내장                           | |
|  |  - 표준 에코시스템 (Docker Hub 이미지)                        | |
|  |  - Podman rootless 모드                                      | |
|  |                                                               | |
|  | 단점:                                                         | |
|  |  - 데몬 프로세스 필요 (Docker) 또는 Podman 사용               | |
|  |  - 이미지 레이어 스토리지 오버헤드                             | |
|  |  - 중첩 컨테이너(DinD) 복잡도                                | |
|  +-------------------------------------------------------------+ |
|                                                                   |
|  방법 3: gVisor / Firecracker (강함)                               |
|  +-------------------------------------------------------------+ |
|  | gVisor (runsc): 사용자 공간 커널                               | |
|  | Firecracker: 경량 microVM                                     | |
|  |                                                               | |
|  | 장점:                                                         | |
|  |  - 가장 강한 보안 격리                                        | |
|  |  - 시스콜 레벨 격리 (gVisor)                                  | |
|  |  - 하드웨어 레벨 격리 (Firecracker)                           | |
|  |                                                               | |
|  | 단점:                                                         | |
|  |  - 성능 오버헤드 (gVisor: 5~30%, Firecracker: 1~5%)          | |
|  |  - 복잡한 설정 및 관리                                        | |
|  |  - 호환성 이슈 (gVisor: 일부 시스콜 미구현)                   | |
|  +-------------------------------------------------------------+ |
+-------------------------------------------------------------------+
```

### 6.3 리눅스 네이티브 환경 권장 아키텍처

```
+--------------------------------------------------------------------+
|                    권장 아키텍처                                      |
+--------------------------------------------------------------------+
|                                                                    |
|  LLM (Qwen/기타)                                                   |
|       |                                                            |
|       v                                                            |
|  에이전트 서버 (Python/Go/Rust)                                      |
|       |                                                            |
|       +-- Tool Router                                              |
|       |       |                                                    |
|       |       +-- ShellTool                                         |
|       |       +-- FileReadTool                                     |
|       |       +-- FileWriteTool                                    |
|       |       +-- ...기타 도구들                                    |
|       |                                                            |
|       +-- SandboxManager                                           |
|               |                                                    |
|               +-- Docker/Podman API 또는 Namespace 관리             |
|               |                                                    |
|               v                                                    |
|       +------------------+                                         |
|       |   컨테이너/샌드박스  |                                       |
|       |                  |                                         |
|       |  - PTY 세션      |  <-- 직접 forkpty() 또는                |
|       |  - 파일시스템     |      exec.Cmd (Go) 등                  |
|       |  - 네트워크       |                                        |
|       |  - cgroup 제한   |                                         |
|       +------------------+                                         |
+--------------------------------------------------------------------+
```

### 6.4 성능 향상 기대치

| 항목 | proot (현재) | 네이티브 (예상) | 개선 배율 |
|------|-------------|----------------|-----------|
| 파일 I/O | 3~5x 느림 | 1x (기준) | **3~5배** |
| 프로세스 생성 | 5~10x 느림 | 1x | **5~10배** |
| 패키지 설치 | 2~5분 | 30초~1분 | **3~5배** |
| 빌드/컴파일 | 30~60초 | 10초 | **3~6배** |
| PTY 응답 시간 | ~50ms | ~5ms | **~10배** |
| 메모리 사용 | +50~100MB | +10MB | **5~10배** |

---

## 7. 핵심 발견사항 요약

### 7.1 현재 시스템의 강점

1. **JNI 기반 PTY 관리**: `forkpty()` 직접 호출로 안정적인 터미널 에뮬레이션
2. **마커 기반 완료 감지**: UUID + 개행 기반 신뢰성 있는 명령 완료 판단
3. **에러 복구**: Ctrl+C 자동 전송, 코루틴 취소 전파, 타임아웃 처리
4. **출력 정제**: ANSI 이스케이프 제거, 에코 제거, 노이즈 필터링
5. **백그라운드 작업 관리**: nohup + PID 기반 라이프사이클 추적
6. **FD 누출 방지**: Android Java VM에서 상속되는 FD를 자식 프로세스에서 정리

### 7.2 현재 시스템의 한계

1. **proot 성능 오버헤드**: 모든 파일 시스콜에 ptrace 인터셉트 (3~10배 느림)
2. **가짜 격리**: 보안 격리가 아닌 편의성 시뮬레이션
3. **단일 세션**: 동시 명령 실행 불가, 세션 경합
4. **출력 크기 제한**: 다단계 잘림으로 중요 정보 유실 가능
5. **인터랙티브 프로세스 미지원**: stdin 대기 프로그램 실행 불가
6. **ptrace 호환성**: Android 10+ ptrace 제한, 멀티스레드 race condition

### 7.3 새 앱(리눅스 네이티브) 설계 방향 제안

| 영역 | 현재 (Android + proot) | 권장 (리눅스 네이티브) |
|------|----------------------|---------------------|
| 격리 | proot (user-space, ptrace) | Docker/Podman 또는 Linux Namespace |
| PTY | JNI + forkpty (C++) | 언어 네이티브 PTY (Go: os/exec, Python: pty, Rust: nix) |
| 세션 | 단일 세션 | 멀티 세션 풀 (동시 명령 지원) |
| 출력 캡처 | SharedFlow + 마커 | 스트리밍 + 마커 (또는 exec API 직접 사용) |
| 타임아웃 | 정적 추정 (30~180초) | 동적 조정 + 스트리밍으로 실시간 판단 |
| 백그라운드 | nohup + PID 파일 | 컨테이너 exec + 프로세스 관리 API |
| 보안 | Android sandbox + fake root | namespace + cgroup + seccomp 프로파일 |
| 성능 | ptrace 오버헤드 | 네이티브 시스콜 (오버헤드 없음) |
| 환경 관리 | 단일 rootfs tar.gz | OCI 이미지 (Docker Hub 호환) |
| 인터랙티브 | 미지원 | WebSocket 기반 터미널 스트리밍 |

### 7.4 마이그레이션 우선순위

```
Phase 1: 기본 전환 (필수)
  - proot 제거, Docker/Podman 기반 샌드박스
  - PTY 관리를 서버 언어 네이티브로 전환
  - 마커 기반 완료 감지 패턴은 유지 (검증된 방식)

Phase 2: 아키텍처 개선 (권장)
  - 멀티 세션 풀 도입 (동시 명령 지원)
  - 출력 스트리밍 (WebSocket 기반 실시간 출력)
  - 인터랙티브 프로세스 지원

Phase 3: 고급 기능 (선택)
  - gVisor/Firecracker 기반 강화 격리
  - 스냅샷/복원 (컨테이너 체크포인트)
  - 멀티 환경 관리 (프로젝트별 독립 컨테이너)
```

---

## 8. 부록: 코드 파일 목록 및 역할

| 파일 | 줄 수 | 역할 |
|------|-------|------|
| `SandboxManager.kt` | 113 | proot 세션 생성/관리, rootfs 경로 관리 |
| `PtySession.kt` | 273 | PTY I/O, 명령 실행, 마커 감지, 출력 정제 |
| `PtyNative.kt` | 27 | JNI 브릿지 인터페이스 (네이티브 함수 선언) |
| `CommandResult.kt` | 33 | 명령 결과 데이터 클래스 + 상태 enum |
| `CommandRegistry.kt` | 82 | 백그라운드/타임아웃 작업 라이프사이클 추적 |
| `RootfsInstaller.kt` | 253 | Ubuntu rootfs 다운로드 + tar.gz 추출 |
| `pty_jni.cpp` | 195 | forkpty + execvp 네이티브 구현 |
| `CMakeLists.txt` | 10 | JNI 라이브러리 빌드 설정 |
| `ShellTool.kt` | 137 | 동기 쉘 명령 도구 (동적 타임아웃) |
| `ShellBgTool.kt` | 72 | 백그라운드 명령 도구 (nohup) |
| `ShellCheckTool.kt` | 79 | 백그라운드 상태 확인 도구 |
| `ShellKillTool.kt` | 61 | 백그라운드 프로세스 종료 도구 |
