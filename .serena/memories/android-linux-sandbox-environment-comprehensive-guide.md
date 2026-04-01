# Android에서 리눅스 샌드박스 환경 실행 종합 가이드

## 조사일: 2026-03-30

---

## 1. Android에서 리눅스 실행 방법 비교

### 1.1 PRoot (사용자 공간 루트 에뮬레이션)
- **원리**: chroot, mount --bind, binfmt_misc의 사용자 공간 구현
- **root 필요**: 아니오
- **성능**: 시스콜 인터셉트 오버헤드 있음 (ptrace 기반, 네이티브 대비 느림)
- **sudo/root**: fake root만 지원 (실제 권한 없음, UID 가장만)
- **파일시스템**: 임의 디렉토리를 root로 사용 가능
- **한계**: Docker/systemd 불가, 권한 분리 없음 (root/non-root 동일)
- **Galaxy S25 Ultra**: 완벽 호환 (Termux 통해)

### 1.2 Termux
- **원리**: Android 터미널 에뮬레이터 + apt/pkg 패키지 매니저
- **root 필요**: 아니오
- **성능**: 네이티브 (Android Bionic libc 직접 사용)
- **파일시스템**: /data/data/com.termux/files/ 하위
- **패키지**: Python, Node.js, Git, SSH 등 2000+ 패키지
- **설치**: F-Droid 권장 (Play Store 버전 deprecated)
- **Galaxy S25 Ultra**: 완벽 호환
- **버전**: v0.118.3 (2025년 5월)

### 1.3 Termux + proot-distro
- **원리**: Termux 내에서 proot으로 Ubuntu/Debian/Arch 등 실행
- **지원 배포판**: Ubuntu, Debian, Arch, Fedora, Alpine, Void Linux 등
- **root 필요**: 아니오
- **성능**: proot 오버헤드 있음
- **GUI**: VNC 또는 Termux:X11 통해 가능
- **Galaxy S25 Ultra**: 완벽 호환

### 1.4 Chroot
- **원리**: 실제 커널 chroot() 시스콜
- **root 필요**: 예 (반드시)
- **성능**: 네이티브 (오버헤드 거의 없음)
- **보안**: 탈출 가능 (root 프로세스), 완전한 격리 아님
- **한계**: proc/sys bind mount 필요
- **Galaxy S25 Ultra**: root 필요 (Knox 해제 시만)

### 1.5 Linux Deploy
- **원리**: Android에서 Linux chroot 컨테이너 (GUI 앱)
- **root 필요**: 예
- **특징**: 쉬운 GUI 설정, 자동 rootfs 설치
- **Galaxy S25 Ultra**: root 필요

### 1.6 QEMU
- **원리**: 전체 시스템 에뮬레이션
- **root 필요**: 아니오
- **성능**: 매우 느림 (소프트웨어 에뮬레이션)
- **장점**: 모든 아키텍처 실행 가능 (x86 등)
- **Galaxy S25 Ultra**: 호환되나 매우 느림

### 1.7 Android Virtualization Framework (AVF)
- **원리**: Android 13+ 공식 VM 지원, pKVM + crosvm
- **구성**: pKVM (Protected KVM) 하이퍼바이저 + crosvm (Rust VMM)
- **성능**: 네이티브에 가까움 (하드웨어 가상화)
- **격리**: 완전한 격리 (호스트에서 VM 메모리 접근 불가)
- **Android 16**: 공식 Linux Terminal 앱 제공
- **Galaxy S25 Ultra 호환성**: ⚠️ 현재 미지원!
  - Samsung이 Knox RKP(Real-time Kernel Protection)와 충돌로 AVF 비활성화
  - Snapdragon 8 Elite는 하드웨어적으로 지원 가능
  - Samsung만 유일하게 AVF 비활성화 (다른 OEM은 지원)
  - S26에서 지원 기대, S25는 소프트웨어 업데이트 가능성 불확실

### 1.8 KVM/crosvm
- AVF의 핵심 구성요소
- pKVM: Android 커널의 KVM 확장
- crosvm: Rust 기반 VMM, 안전성 강조

---

## 2. 기술 비교표

| 기술 | root 필요 | 성능 | sudo 지원 | 파일시스템 | 네트워크 | S25 Ultra 호환 |
|------|----------|------|----------|-----------|---------|--------------|
| PRoot | X | 중 (ptrace 오버헤드) | fake root | 제한적 | O | ✅ |
| Termux | X | 높음 (네이티브) | X | Termux 전용 | O | ✅ |
| proot-distro | X | 중 | fake root | proot 내부 | O | ✅ |
| Chroot | O | 높음 (네이티브) | O (실제 root) | bind mount | O | ❌ (root 필요) |
| Linux Deploy | O | 높음 | O | chroot | O | ❌ (root 필요) |
| QEMU | X | 낮음 (에뮬) | O | 가상 디스크 | O | ✅ (느림) |
| AVF | X | 높음 (HW 가상화) | O | virtio-fs | O | ❌ (Samsung 비활성화) |

---

## 3. 프로그래밍 방식 셸 제어

### 3.1 ProcessBuilder / Runtime.exec()
```kotlin
// Kotlin에서 셸 명령 실행
val process = Runtime.getRuntime().exec("ls /system/bin")
val reader = BufferedReader(InputStreamReader(process.inputStream))
reader.forEachLine { Log.d("Shell", it) }

// ProcessBuilder 사용
val pb = ProcessBuilder("ls", "/system/bin")
pb.redirectErrorStream(true)
val proc = pb.start()
```
- 간단하지만 제한적 (비대화형)
- stdin/stdout/stderr 스트림 제어 가능
- PTY 미지원 (대화형 프로그램 불가)

### 3.2 PTY (Pseudo Terminal)
- **구조**: master/slave 쌍의 가상 터미널 디바이스
- **master**: 터미널 에뮬레이터가 제어
- **slave**: 셸/프로세스가 실제 터미널로 인식
- **Android에서**: JNI를 통해 openpty() 호출 가능
- **Termux 구현**: 네이티브 C 코드로 PTY 생성, JNI 통해 Java/Kotlin과 연동

### 3.3 Termux 연동 방법
- **RUN_COMMAND Intent**: 외부 앱에서 Termux 셸 명령 실행
  ```java
  // com.termux.permission.RUN_COMMAND 권한 필요
  Intent intent = new Intent("com.termux.RUN_COMMAND");
  intent.setClassName("com.termux", "com.termux.app.RunCommandService");
  intent.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
  intent.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-c", "echo hello"});
  ```
- **Termux:API**: 셸에서 Android API 접근 (GPS, SMS, 카메라 등)
- **termux-shared 라이브러리**: Termux 내부 기능 공유

### 3.4 jackpal/Android-Terminal-Emulator
- 오픈소스 터미널 에뮬레이터 라이브러리
- JNI로 PTY 생성 (RegisterNatives 사용)
- 현재 비활성 (2017년 마지막 업데이트)
- 코드 참고용으로 유용

---

## 4. LLM 에이전트 + 리눅스 터미널 통합 사례

### 4.1 Claude Code (Anthropic)
- **터미널 네이티브**: CLI에서 직접 실행
- **셸 통합**: 양방향 (Claude가 CLI 도구 사용 + 다른 도구가 Claude 호출)
- **명령 실행**: 각 명령에 대해 권한 요청, 자동 승인 설정 가능
- **에이전트 루프**: 계획 → 실행 → 테스트 → 커밋 자동화
- **Multi-agent**: 여러 에이전트 병렬 실행 가능
- **보안**: 샌드박스된 터미널 접근, 명령별 화이트리스트

### 4.2 OpenClaw (구 Clawdbot)
- **원리**: TypeScript 기반 자율 AI 에이전트
- **셸 실행**: 로컬 머신에서 직접 터미널 명령 실행
- **플랫폼**: Mac, Linux, Windows (WSL2), Raspberry Pi
- **모바일**: iOS/Android companion app (카메라, 화면 녹화, 위치 등 노출)
- **모델**: Anthropic Claude, OpenAI GPT, Google Gemini, DeepSeek 등 지원
- **보안 위험**: root 접근, 프롬프트 인젝션 위험

### 4.3 Aider
- **터미널 기반 AI 코딩 도구**
- Git 통합이 핵심 (코드 변경 자동 커밋)
- 음성-코드 변환, 이미지 입력 지원
- 다중 모델 지원

### 4.4 기타 터미널 AI 에이전트
- **Gemini CLI** (Google): 대용량 컨텍스트 윈도우
- **Codex CLI** (OpenAI): 샌드박스 실행
- **Warp**: 다중 AI 에이전트 터미널 환경
- **Augment Code**: 대규모 코드베이스 인식

### 4.5 모바일에서의 AI + 터미널 통합
- **현재**: 대부분 데스크톱/서버 대상
- **OpenClaw Android Node**: 모바일 기기를 노드로 연결 (카메라, 스크린 캡처 등)
- **Termux + LLM**: Termux에서 직접 LLM 실행 가능 (llama.cpp 등)
- **가능한 아키텍처**: Android 앱 → Termux RUN_COMMAND → proot Linux → LLM 에이전트

---

## 5. 보안 고려사항

### 5.1 Android 앱 샌드박스 기본 구조
- 각 앱에 고유 Linux UID 할당
- DAC (Discretionary Access Control) + MAC (SELinux) 이중 보호
- 프로세스 격리 (별도 ART 런타임, 별도 Linux 프로세스)
- 파일시스템 격리 (/data/data/<package>/)

### 5.2 PRoot 보안
- fake root만 제공 (실제 권한 상승 없음)
- 호스트 Android 시스템 보호됨
- 단점: proot 내부의 root/non-root 구분 없음
- 파일 소유권이 실제 사용자 UID로 표시

### 5.3 Chroot 보안
- root 권한으로 탈출 가능 (알려진 취약점)
- 완전한 격리 아님 (커널 서비스 접근 가능)
- 권장: chroot 후 즉시 root 권한 드랍
- 프로세스 분리 없음 (같은 커널 공유)

### 5.4 AVF 보안 (가장 강력)
- pKVM으로 완전한 메모리 격리
- 호스트 Android에서 VM 메모리 접근 불가
- SELinux + seccomp 추가 적용
- VM 라이프사이클 관리 (Android 앱 백그라운드 시 메모리 회수)

### 5.5 파일시스템 마운트 방식
- **proot**: FUSE 없이 ptrace로 경로 변환
- **chroot**: bind mount (proc, sys, dev 필요)
- **AVF**: virtio-fs (/sdcard 매핑 가능), 가상 디스크

### 5.6 LLM 에이전트 보안
- Claude Code: 명령별 권한 요청, 화이트리스트
- OpenClaw: root 접근 위험, 프롬프트 인젝션 취약
- 권장: 최소 권한 원칙, 명령 필터링, 격리된 환경에서 실행

---

## 6. Galaxy S25 Ultra 최적 추천

### 추천 순위:

**1순위: Termux + proot-distro (가장 현실적)**
- root 불필요, 즉시 사용 가능
- Ubuntu/Debian 전체 배포판 실행
- 패키지 매니저 (apt) 완전 지원
- Termux:API로 Android 기능 접근
- RUN_COMMAND Intent로 외부 앱 연동 가능

**2순위: Termux 네이티브**
- 가장 빠른 성능
- 간단한 셸 작업에 최적
- 2000+ 패키지 사용 가능

**3순위: AVF (미래 대비)**
- 현재 S25 Ultra에서 Samsung Knox RKP 충돌로 미지원
- S26 또는 향후 One UI 업데이트에서 지원 가능성
- 지원 시 가장 이상적인 솔루션 (네이티브 성능 + 완전 격리)

### 앱 아키텍처 제안:
```
Android App (Kotlin/Java)
  ├── ProcessBuilder/Runtime.exec() - 간단한 명령 실행
  ├── Termux RUN_COMMAND Intent - Termux 연동
  ├── JNI + PTY - 네이티브 터미널 세션 관리
  └── proot-distro - Linux 환경 (Ubuntu)
        └── LLM Agent 실행 환경
```

---

## 출처
- Android Developers Blog: AVF 관련
- source.android.com: AVF 아키텍처
- GitHub: termux/proot-distro, termux/termux-api
- LPC 2025: "A Linux VM on Android via AVF" (Jeongik Cha, Google)
- Mishaal Rahman: Galaxy S25 AVF 미지원 보도
- Samsung Community: S25 Ultra Linux Terminal 이슈
