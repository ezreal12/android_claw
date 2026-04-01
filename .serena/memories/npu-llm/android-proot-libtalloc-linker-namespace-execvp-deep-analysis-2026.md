# Android 앱에서 proot 실행 시 libtalloc.so를 못 찾는 문제 - 심층 분석

## 조사일: 2026-04-01

---

## 1. 문제 상황

앱의 nativeLibraryDir에 libproot.so와 libtalloc.so가 모두 존재하지만, 
execvp로 libproot.so를 실행하면 child process에서 libtalloc.so를 찾지 못함 (EIO 에러).

### 설정 확인:
- `useLegacyPackaging = true` (extractNativeLibs)
- DT_NEEDED: libtalloc.so (libtalloc.so.2에서 패치됨)
- LD_LIBRARY_PATH=$nativeLibDir 환경변수 설정

---

## 2. 발견된 근본 원인들

### 원인 1: DT_RUNPATH가 Termux 경로를 가리킴 (치명적)
```
libproot.so의 DT_RUNPATH: /data/data/com.termux/files/usr/lib
libtalloc.so의 DT_RUNPATH: /data/data/com.termux/files/usr/lib
```
- Termux에서 추출한 바이너리이므로 빌드 시 설정된 RUNPATH가 그대로 남아있음
- Android bionic linker는 DT_RUNPATH를 지원함 (API 24+)
- 하지만 이 경로는 우리 앱에서는 존재하지 않는 경로
- **DT_RUNPATH는 LD_LIBRARY_PATH보다 우선순위가 낮지만**, linker가 RUNPATH의 경로를 먼저 시도한 후 실패하면서 문제를 일으킬 수 있음

### 원인 2: SONAME 불일치
```
libproot.so의 DT_NEEDED: libtalloc.so (패치됨)
libtalloc.so의 SONAME: libtalloc.so.2 (패치 안 됨!)
```
- linker는 DT_NEEDED 이름으로 파일을 찾지만, 로드 후 SONAME을 검증할 수 있음
- SONAME이 불일치하면 로딩이 실패할 수 있음

### 원인 3: execvp와 linker namespace 동작 방식
```
execvp() → 새 프로세스 → bionic linker 재초기화
                        → ld.config.txt 기반으로 namespace 설정
                        → (default) namespace 생성
                        → LD_LIBRARY_PATH는 (default) namespace의 LSPath로 파싱됨
```
- **핵심**: execvp로 실행된 새 프로세스는 Zygote의 classloader-namespace와 다른 (default) namespace에서 시작
- (default) namespace에서는 LD_LIBRARY_PATH가 정상적으로 동작해야 함
- **그러나**: Android의 ld.config.txt가 특정 경로의 바이너리에 대해 다른 namespace 정책을 적용할 수 있음
- /data/app/ 경로의 바이너리는 제한된 namespace에 배치될 수 있음

### 원인 4: W^X 실행 권한 제한 (Android 10+)
- Android 10+에서는 앱 데이터 디렉토리의 파일에 exec 권한이 제한될 수 있음
- 그러나 nativeLibraryDir의 .so 파일은 일반적으로 실행 가능

---

## 3. Android Bionic Linker Namespace 메커니즘 상세

### 프로세스 시작 시 linker 초기화:
1. 프로세스가 exec()되면 bionic linker가 제어권 획득
2. linker는 실행 파일 경로를 기반으로 ld.config.txt 또는 APEX ld.config.txt 로드
3. (default) namespace 생성, LD_LIBRARY_PATH를 LSPath(Library Search Path)로 설정
4. 추가 namespace를 ld.config.txt 설정에 따라 생성

### LD_LIBRARY_PATH 우선순위 (linker.cpp 기반):
1. DT_RUNPATH (if present in the ELF binary)
2. LD_LIBRARY_PATH (환경 변수, (default) namespace의 LSPath)
3. DT_RPATH (Android에서는 미지원)
4. Default library paths (ld.config.txt의 default namespace paths)

**중요**: Android 7.0+에서 DT_RUNPATH는 LD_LIBRARY_PATH **이후에** 검색됨 (POSIX 표준과 동일).
실제 검색 순서: LD_LIBRARY_PATH → DT_RUNPATH → default paths

### execvp 자식 프로세스에서의 동작:
- fork() + execvp()로 새 프로세스가 시작되면, linker는 완전히 새로 초기화됨
- 부모 프로세스(앱)의 classloader-namespace와 무관
- putenv()으로 설정한 LD_LIBRARY_PATH는 새 프로세스에 정상 전달됨
- **따라서 LD_LIBRARY_PATH 자체는 작동해야 함**

---

## 4. 실제 원인 진단 및 해결책

### 4.1 SONAME 패치 필요 (가장 유력한 원인)
```bash
# libtalloc.so의 SONAME을 libtalloc.so로 변경
patchelf --set-soname libtalloc.so libtalloc.so
# 또는 sed로:
sed -i 's/libtalloc.so.2/libtalloc.so\x00\x00/g' libtalloc.so
```
- DT_NEEDED는 libtalloc.so인데 SONAME이 libtalloc.so.2이면 linker가 매칭 실패 가능

### 4.2 DT_RUNPATH 제거 또는 변경
```bash
# patchelf로 RUNPATH 제거
patchelf --remove-rpath libproot.so
patchelf --remove-rpath libtalloc.so
# 또는 termux-elf-cleaner 사용 (DT_RUNPATH 포함 여러 항목 정리)
```
- Termux 경로의 RUNPATH는 불필요하고 혼동을 일으킬 수 있음

### 4.3 LD_LIBRARY_PATH 환경변수 전달 확인
현재 코드에서 putenv()으로 설정하고 있으나, execvp 전에 환경이 정확히 전달되는지 확인:
```c
// 현재 코드
putenv("LD_LIBRARY_PATH=/data/app/.../lib/arm64");
execvp(cmd, argv);
```
- putenv는 현재 프로세스 환경에 추가하므로 exec 시 자식에게 전달됨 ✓
- 그러나 envp를 명시적으로 전달하는 방식(execve + envp)이 더 안전

### 4.4 정적 링킹 (최종 해결책)
```
proot를 talloc 정적 링크로 NDK 크로스 컴파일:
- 외부 .so 의존성 완전 제거
- libc.so만 동적 링크 (bionic에서 제공)
```

---

## 5. Termux가 이 문제를 피하는 방법

1. Termux는 자체 prefix 디렉토리(/data/data/com.termux/files/usr/)에 모든 바이너리와 라이브러리 설치
2. DT_RUNPATH가 이 prefix를 가리키므로 Termux 환경에서는 정상 동작
3. termux-elf-cleaner로 ELF 바이너리 정리 (불필요한 DT_RPATH 등 제거)
4. Termux 앱은 LD_LIBRARY_PATH를 자체 prefix/lib으로 설정
5. **Termux에서 추출한 바이너리를 다른 앱에서 사용할 때** DT_RUNPATH가 맞지 않아 문제 발생

---

## 6. 권장 수정 순서

1. **즉시**: patchelf로 libproot.so와 libtalloc.so의 DT_RUNPATH 제거
2. **즉시**: patchelf로 libtalloc.so의 SONAME을 libtalloc.so로 변경
3. **검증**: readelf로 변경 확인 후 디바이스 테스트
4. **장기**: proot + talloc을 NDK로 정적 크로스 컴파일

---

## 출처
- https://android.googlesource.com/platform/bionic/+/master/android-changes-for-ndk-developers.md
- https://source.android.com/docs/core/architecture/vndk/linker-namespace
- https://zhenhuaw.me/blog/2017/namespace-based-dynamic-linking.html
- https://blog.quarkslab.com/android-runtime-restrictions-bypass.html
- https://fadeevab.com/accessing-system-private-api-through-namespace/
- https://github.com/termux/termux-elf-cleaner
- https://github.com/termux/termux-packages/wiki/Common-porting-problems
- https://www.reddit.com/r/termux/comments/1kjuxcw/
- https://stackoverflow.com/questions/12873261/ld-library-path-ignored-on-android-sometimes
- Android bionic linker.cpp 소스코드 (android10-c2f2-s2-release)
