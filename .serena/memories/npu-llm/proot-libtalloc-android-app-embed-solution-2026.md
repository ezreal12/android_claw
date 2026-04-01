# Android 앱에서 proot + libtalloc 임베드 솔루션

## 문제
Termux에서 추출한 proot 바이너리가 libtalloc.so.2를 필요로 하지만:
1. Android jniLibs는 `lib*.so` 형식만 지원 (libtalloc.so.2 불가)
2. LD_LIBRARY_PATH가 Android linker namespace 제한으로 앱 프로세스에서 무시됨
3. 앱 데이터 디렉토리의 바이너리는 linker가 검색하지 않음

## 해결책 (Reddit r/termux 검증됨)

### 방법 1: sed로 proot 바이너리의 라이브러리 이름 변경 (가장 쉬움)
```bash
sed -i 's/libtalloc.so.2/libtalloc_tc.so/g' proot
```
- proot ELF 바이너리 내의 DT_NEEDED 엔트리를 직접 수정
- libtalloc.so.2를 libtalloc_tc.so (또는 libtalloc.so)로 변경
- 라이브러리 파일도 같은 이름으로 변경
- jniLibs에 넣을 수 있는 이름 형식으로 변환

### 방법 2: applicationInfo.nativeLibraryDir 활용
```kotlin
val nativeLibDir = context.applicationInfo.nativeLibraryDir
// /data/app/.../lib/arm64/ 경로
// 이 경로는 Android linker가 자동으로 검색
```
- jniLibs/arm64-v8a/에 `libtalloc.so`로 넣으면 자동 설치됨
- proot 바이너리의 DT_NEEDED도 `libtalloc.so`로 변경 필요

### 방법 3: proot를 정적 링크로 빌드
- talloc을 정적으로 링크하여 외부 의존성 제거
- NDK 크로스 컴파일 필요

## Android 핵심 제약
- API 24+: 비공개 네이티브 라이브러리 접근 제한
- extractNativeLibs=true: jniLibs .so 파일이 /data/app/.../lib/에 추출됨
- 라이브러리 이름: `lib*.so` 패턴만 PackageManager가 추출
- DT_RPATH: Android linker 미지원 (DT_RUNPATH는 지원)
- LD_LIBRARY_PATH: 앱 namespace에서 제한적 (shell에서는 동작)

## 출처
- https://www.reddit.com/r/termux/comments/1kjuxcw/
- https://android.googlesource.com/platform/bionic/+/master/android-changes-for-ndk-developers.md
- https://source.android.com/docs/core/permissions/namespaces_libraries
