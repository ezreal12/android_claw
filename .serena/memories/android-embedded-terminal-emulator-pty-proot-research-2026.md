# Android 앱 내 터미널 에뮬레이터 임베드 조사 결과 (2026-03-30)

## 1. 터미널 에뮬레이터 라이브러리

### 1-1. Termux terminal-emulator / terminal-view
- **소스**: https://github.com/termux/termux-app (terminal-emulator, terminal-view 모듈)
- **라이선스**: terminal-view와 terminal-emulator 모듈은 GPLv3 **예외** 처리됨 (termux-app 전체는 GPLv3이지만, 이 두 모듈은 별도 라이선스 가능 - LICENSE.md 확인 필요)
- **구조**: Java 기반, Android View 시스템 사용, TerminalView + TerminalEmulator 클래스
- **Compose 통합**: 네이티브 Compose 지원 없음. AndroidView wrapper 필요
- **문서화**: 공식 문서 없음 (Issue #4397에서 문서 요청됨)
- **사용 예시**: ReTerminal (MIT 라이선스) - Termux TerminalView 기반 모던 터미널 앱 (501 stars)
- **JitPack**: Termux 라이브러리는 JitPack에서 제공됨

### 1-2. ConnectBot termlib (connectbot/termlib)
- **소스**: https://github.com/connectbot/termlib
- **라이선스**: Apache 2.0 (매우 유리!)
- **구조**: Jetpack Compose 네이티브 컴포넌트 + libvterm (JNI)
- **특징**: 
  - Compose 전용으로 설계됨
  - libvterm 통한 정확한 터미널 에뮬레이션
  - 현재 개발 진행 중 (220 commits)
  - imgcat 등 계획됨
- **장점**: Compose 네이티브, Apache 라이선스, 정확한 VT 에뮬레이션
- **단점**: 아직 개발 중이라 안정성 미확인

### 1-3. jackpal/Android-Terminal-Emulator
- **소스**: https://github.com/jackpal/android-terminal-emulator
- **라이선스**: Apache 2.0
- **상태**: 개발 종료 (더 이상 PR 불가)
- **구조**: emulatorview 모듈 + libtermexec (JNI)
- **구성**: termExec.cpp (PTY 생성), process.cpp, common.cpp
- **참고**: Android AOSP의 "Term" 앱 기반

### 1-4. Termi (MannanSaood/termi)
- **소스**: https://github.com/MannanSaood/termi
- **라이선스**: MIT
- **구조**: Kotlin Jetpack Compose + Rust Core (JNI)
- **특징**: PTY, VFS, ANSI Parser, State Management를 Rust로 구현
- **아키텍처**:
  ```
  Android App (Kotlin, Jetpack Compose, Material 3)
       |  JNI (safe wrappers)
  Rust Core Library (PTY, VFS, ANSI Parser, State Mgmt)
  ```
- **상태**: Month 1 (Core Terminal) 진행 중
- **장점**: 모던 아키텍처, Rust 안전성
- **단점**: 초기 단계 (3 commits)

## 2. PTY (Pseudo Terminal) 처리

### Android Bionic libc의 PTY 지원
- **forkpty(), openpty()**: Android Bionic libc에 완전 구현됨!
  - 소스: https://android.googlesource.com/platform/bionic/+/refs/heads/main/libc/bionic/pty.cpp
  - openpty(): getpt() → grantpt() → unlockpt() → ptsname_r() → open() 순서
  - forkpty(): openpty() + fork() + login_tty() 조합
  - login_tty(): setsid() → TIOCSCTTY → dup2(stdin/stdout/stderr)
- **JNI 사용법**: NDK에서 <pty.h> include하여 직접 사용 가능
- **Termux 방식**: JNI로 forkpty() 호출 → PTY fd 반환 → Java에서 I/O 처리

### JNI를 통한 PTY 생성/관리 패턴
```c
// 핵심 JNI 함수 (Termux의 termExec.cpp 참고)
JNIEXPORT jint JNICALL Java_...createSubprocess(
    JNIEnv *env, jobject, jstring cmd, jstring[] args,
    jstring[] envVars, jint rows, jint cols) {
    struct winsize ws = {.ws_row = rows, .ws_col = cols};
    int ptm;
    pid_t pid = forkpty(&ptm, NULL, NULL, &ws);
    if (pid == 0) { // child
        execvp(cmd_str, argv);
    }
    return ptm; // parent returns PTY master fd
}
```

## 3. proot-distro 프로그래밍 통합

### proot 동작 원리
- ptrace() 시스템콜을 사용해 경로 재매핑
- root 권한 불필요 (userland 동작)
- Android 커널 공유 (별도 커널 아님)
- Systemd 미지원 (Android 커널 제한)

### Termux 없이 앱 내 proot 실행
1. **proot 바이너리 번들링**: 
   - proot는 C로 작성된 단일 바이너리
   - NDK로 크로스 컴파일하여 APK의 assets 또는 lib에 포함
   - 앱 실행 시 앱 데이터 디렉토리로 추출
2. **Ubuntu rootfs 설치**:
   - rootfs tarball을 다운로드 (Ubuntu aarch64 최소 rootfs ~150MB)
   - 앱 데이터 디렉토리에 압축 해제 (예: /data/data/com.myapp/files/ubuntu-rootfs/)
3. **실행 명령어**:
   ```
   proot -r /data/data/com.myapp/files/ubuntu-rootfs/ \
     -b /dev -b /proc -b /sys \
     -w /root \
     /bin/bash
   ```
4. **apt/sudo 사용**: rootfs 내부에서 정상 동작 (fake root)

### 제한사항
- Docker, Snap, Flatpak 불가
- 하드웨어 직접 접근 불가 (USB, Bluetooth 등)
- FUSE 마운트 불가
- /dev/fuse 접근 제한
- Systemd 미지원

## 4. Android Process API

### ProcessBuilder 사용
```kotlin
val process = ProcessBuilder("sh", "-c", "ls -la")
    .directory(File("/data/data/com.myapp/files"))
    .redirectErrorStream(true)
    .start()

// stdin 쓰기
val stdin = process.outputStream.bufferedWriter()
stdin.write("echo hello\n")
stdin.flush()

// stdout 읽기
val stdout = process.inputStream.bufferedReader()
val line = stdout.readLine()

// 프로세스 종료
process.waitFor(30, TimeUnit.SECONDS)
process.destroyForcibly()
```

### stdin/stdout/stderr 스트리밍
- process.getOutputStream() → stdin으로 쓰기
- process.getInputStream() → stdout 읽기
- process.getErrorStream() → stderr 읽기
- redirectErrorStream(true) → stderr를 stdout으로 합침
- 별도 스레드에서 읽기 필수 (블로킹 방지)

## 5. UI 구현 (Jetpack Compose)

### 모노스페이스 폰트
```kotlin
val fontFamily = FontFamily(Typeface(android.graphics.Typeface.MONOSPACE))
// 또는 커스텀 폰트 사용 (JetBrains Mono, Fira Code 등)
```

### ANSI 색상 처리
- AnnotatedString + SpanStyle로 구현
- buildAnnotatedString으로 ANSI 이스케이프 시퀀스 파싱 → 색상 적용

### 스크롤 처리
- LazyColumn: 대량 라인 처리에 적합 (lazy composition)
- verticalScroll: 적은 텍스트에 적합
- rememberScrollState() + 자동 스크롤

## 6. 추천 조합

### LLM이 명령을 보내고 결과를 받는 구조:

**추천 아키텍처**:
1. **터미널 백엔드**: JNI + forkpty() (Bionic libc 직접 사용)
2. **셸 환경**: proot + Ubuntu rootfs (앱 데이터 디렉토리)
3. **터미널 UI**: ConnectBot termlib (Compose 네이티브, Apache 2.0) 또는 직접 구현
4. **LLM 통합**: PTY master fd를 통해 stdin 쓰기/stdout 읽기

**이유**:
- PTY를 사용하면 완전한 터미널 에뮬레이션 (ANSI 코드, 인터랙티브 셸)
- ProcessBuilder는 PTY 없이 파이프만 제공 → 인터랙티브 프로그램 미지원
- proot으로 glibc 기반 패키지 사용 가능 (apt install 등)
- ConnectBot termlib은 유일한 Compose 네이티브 + Apache 2.0 터미널 라이브러리
