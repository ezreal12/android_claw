# Sandbox Module Migration Guide

npu-llm-sample의 sandbox 코드를 qwen-sandbox-agent로 이식한 내용을 설명합니다.

## 파일 구성

### Kotlin 소스 (sandbox 패키지)

| 파일 | 역할 |
|------|------|
| `SandboxManager.kt` | proot 기반 샌드박스 생명주기 관리 (세션 생성/종료) |
| `PtySession.kt` | PTY 세션을 통한 명령 실행 + 마커 기반 완료 감지 |
| `PtyNative.kt` | JNI 브릿지 (C++ pty_jni.cpp 연결) |
| `CommandResult.kt` | 명령 실행 결과 데이터 클래스 + 상태 enum |
| `CommandRegistry.kt` | 백그라운드/타임아웃 명령 추적 레지스트리 |
| `RootfsInstaller.kt` | Ubuntu rootfs 다운로드 + tar.gz 추출 |

### C++ 네이티브 (cpp 디렉토리)

| 파일 | 역할 |
|------|------|
| `pty_jni.cpp` | PTY 생성/읽기/쓰기/닫기 JNI 구현 |
| `CMakeLists.txt` | 네이티브 빌드 설정 |

### jniLibs 바이너리

| 파일 | 역할 | 크기 |
|------|------|------|
| `libproot.so` | proot 실행 바이너리 (DT_NEEDED 패치됨) | ~214KB |
| `libproot_loader.so` | proot 로더 바이너리 | ~18KB |
| `libtalloc.so` | talloc 라이브러리 (proot 의존성) | ~31KB |

## jniLibs 바이너리 복사

proot 실행에 필요한 3개 바이너리는 npu-llm-sample에서 복사해야 합니다.

### 수동 복사

```bash
# 소스: npu-llm-sample의 jniLibs
SRC=npu-llm-sample/app-agent/src/main/jniLibs/arm64-v8a

# 대상: qwen-sandbox-agent의 jniLibs
DST=qwen-sandbox-agent/app/src/main/jniLibs/arm64-v8a

mkdir -p $DST
cp $SRC/libproot.so $DST/
cp $SRC/libproot_loader.so $DST/
cp $SRC/libtalloc.so $DST/
```

### 바이너리 설명

- **libproot.so**: proot의 메인 바이너리. `DT_NEEDED`가 `libtalloc.so.2`에서 `libtalloc.so`로 패치되어 있어 Android 링커가 정상적으로 로드합니다.
- **libproot_loader.so**: proot가 루트 파일시스템 내에서 바이너리를 실행할 때 사용하는 로더.
- **libtalloc.so**: proot가 의존하는 메모리 할당 라이브러리.

이 파일들은 `jniLibs/arm64-v8a/`에 배치되면 Android PackageManager가 앱 설치 시 `nativeLibraryDir`에 자동으로 복사합니다. lib 접두사 + .so 확장자 규칙 덕분에 일반 네이티브 라이브러리로 인식됩니다.

## proot 최적화 상세

### 1. 바인드 마운트 최소화

**기존 (npu-llm-sample):**
```
-b /dev      # /dev 전체 마운트
-b /proc     # /proc 전체 마운트
-b /sys      # /sys 전체 마운트
```

**최적화 (qwen-sandbox-agent):**
```
# /dev: 필수 디바이스 노드만
-b /dev/null
-b /dev/zero
-b /dev/urandom
-b /dev/pts

# /proc: 필수 엔트리만
-b /proc/self
-b /proc/version
-b /proc/cpuinfo
-b /proc/meminfo
-b /proc/stat
-b /proc/loadavg

# /sys: 바인드 안 함 (CLI 작업에서 거의 불필요)
```

**효과:**
- proot가 파일 경로를 가로챌 때 확인해야 하는 바인드 마운트 수가 줄어 성능 향상
- 불필요한 디바이스 노드 노출 방지로 보안 향상
- `/sys` 제거로 proot의 syscall 인터셉션 오버헤드 감소

### 2. PROOT_NO_SECCOMP=1

```
PROOT_NO_SECCOMP=1
```

**효과:**
- proot의 seccomp-based syscall 인터셉션을 비활성화
- Android에서 seccomp 필터가 이미 적용되어 있어 proot의 추가 seccomp 필터는 불필요한 오버헤드
- 명령 실행 속도 체감 향상 (특히 많은 syscall을 발생시키는 패키지 설치 등)

### 3. SharedFlow 버퍼 최적화

```kotlin
// 기존: extraBufferCapacity = 2000
// 최적화: extraBufferCapacity = 4000
```

대용량 출력을 생성하는 명령(예: `apt update`, `ls -laR`) 실행 시 버퍼 초과로 인한 출력 손실을 줄입니다.

## 기존 코드 대비 변경사항 요약

| 항목 | npu-llm-sample | qwen-sandbox-agent |
|------|---------------|-------------------|
| 패키지 | `com.example.npuagent.sandbox` | `com.example.qwenagent.sandbox` |
| 로깅 | `AppLogger` (커스텀) | `android.util.Log` (표준) |
| JNI 라이브러리명 | `npuagent_pty` | `qwenagent_pty` |
| JNI 함수 경로 | `com_example_npuagent_sandbox_PtyNative` | `com_example_qwenagent_sandbox_PtyNative` |
| /dev 바인드 | 전체 (`/dev`) | 선택적 (null, zero, urandom, pts) |
| /proc 바인드 | 전체 (`/proc`) | 선택적 (self, version 등 6개) |
| /sys 바인드 | 전체 (`/sys`) | 제거 |
| PROOT_NO_SECCOMP | 미사용 | `PROOT_NO_SECCOMP=1` |
| SharedFlow 버퍼 | 2000 | 4000 |
| 파일 로그 (JNI) | 지원 (`nativeSetLogPath`) | 미사용 (logcat만) |

## 추가 고려사항

### /proc 바인드 확장이 필요한 경우

일부 프로그램이 `/proc/net`, `/proc/mounts` 등을 요구할 수 있습니다. 그 경우 `SandboxManager.kt`의 args 배열에 해당 경로를 추가하면 됩니다:

```kotlin
"-b", "/proc/net",
"-b", "/proc/mounts",
```

### /sys 바인드가 필요한 경우

하드웨어 정보 조회가 필요한 작업(예: `lsusb`, `lspci`)에서는 `/sys` 바인드가 필요할 수 있습니다:

```kotlin
"-b", "/sys/class",
"-b", "/sys/devices",
```
