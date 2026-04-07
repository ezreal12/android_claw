# Watch Aibo 심층 소스코드 분석

## 목차
1. [프로젝트 개요](#1-프로젝트-개요)
2. [아키텍처 분석](#2-아키텍처-분석)
3. [데이터 모델 분석](#3-데이터-모델-분석)
4. [감정/표현 엔진 분석](#4-감정표현-엔진-분석)
5. [시선/깜빡임 시스템](#5-시선깜빡임-시스템)
6. [렌더링 파이프라인](#6-렌더링-파이프라인)
7. [입력 처리 시스템](#7-입력-처리-시스템)
8. [음악 모드 시스템](#8-음악-모드-시스템)
9. [전원 관리](#9-전원-관리)
10. [서비스 아키텍처](#10-서비스-아키텍처)
11. [외부 연동 가능성 분석](#11-외부-연동-가능성-분석)
12. [현재 한계점 및 확장 포인트](#12-현재-한계점-및-확장-포인트)

---

## 1. 프로젝트 개요

### 앱 목적
Watch Aibo는 Wear OS 스마트워치(TicWatch Pro 5) 위에서 동작하는 **"로봇 눈" 워치페이스 앱**이다. Anki Cozmo/Vector 스타일의 캐릭터 눈을 화면에 표시하며, 다양한 센서 입력(가속도계, 자이로, 심박, 걸음 등)과 터치 제스처에 반응하여 감정 표현을 수행한다.

### 타겟 플랫폼
- **하드웨어**: TicWatch Pro 5 Enduro (454x454 원형 AMOLED)
- **OS**: Wear OS 4 (Android 13, API 33)
- **최소 SDK**: API 30 (Android 11)
- **타겟 SDK**: API 34 (Android 14)

### 빌드 설정

| 항목 | 값 |
|------|-----|
| Gradle Plugin | AGP 8.7.3 |
| Kotlin | 2.0.21 |
| Compose BOM | 2024.09.02 |
| Java Target | 17 |
| Compose | Kotlin Compiler Plugin 방식 |
| ProGuard | Release에서 minify + shrink 활성 |

**주요 의존성**:
```kotlin
// Wear OS WatchFace API
implementation("androidx.wear.watchface:watchface:1.2.1")
// Wear OS Compose
implementation("androidx.wear.compose:compose-material3:1.0.0-alpha27")
// Horologist (Wear OS UI 헬퍼)
implementation("com.google.android.horologist:horologist-compose-layout:0.6.20")
// OngoingActivity (워치페이스 위 복귀 칩)
implementation("androidx.wear:wear-ongoing:1.1.0")
```

### 앱 동작 모드

이 앱은 **두 가지 독립적인 실행 경로**를 가진다:

1. **Activity 모드 (MainActivity + RobotEyeScreen)**: 기본 홈 런처로 등록되어 화면에 Compose 기반 로봇 눈을 표시. `FLAG_KEEP_SCREEN_ON`으로 상시 화면 유지.
2. **WatchFace 모드 (RobotEyeWatchFaceService + RobotEyeCanvasRenderer)**: 표준 Wear OS 워치페이스 서비스로 등록. Canvas API 기반 렌더링.

```xml
<!-- AndroidManifest.xml - 홈 런처로 등록 -->
<activity android:name=".MainActivity">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.HOME" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>

<!-- 워치페이스 서비스로도 등록 -->
<service android:name=".watchface.RobotEyeWatchFaceService"
    android:permission="android.permission.BIND_WALLPAPER">
    <intent-filter>
        <action android:name="android.service.wallpaper.WallpaperService" />
        <category android:name="com.google.android.wearable.watchface.category.WATCH_FACE" />
    </intent-filter>
</service>
```

---

## 2. 아키텍처 분석

### 전체 패키지/모듈 구조

```
com.watchaibo/
├── model/              # 데이터 모델 (순수 Kotlin)
│   ├── EyeExpression   # 눈 형태 파라미터 (8개 속성)
│   ├── Emotion         # 감정 enum (12종, 글로우 색상/전환 속도 포함)
│   └── EyeState        # 렌더러 입력 통합 상태
│
├── engine/             # 핵심 엔진 (순수 Kotlin, UI 무관)
│   ├── EmotionEngine          # 감정 전환 + 보간
│   ├── ExpressionCompositor   # 표정 레이어 합성
│   ├── BlinkController        # 깜빡임 상태 머신
│   ├── GazeController         # 시선 이동 (단일 레이어, 레거시)
│   ├── GazeCompositor         # 시선 다중 레이어 합성
│   ├── IdleLifeController     # 유휴 시 자율 행동
│   ├── MusicModeController    # 음악 반응 모드
│   ├── RhythmSimulationEngine # 가짜 BPM 리듬 생성
│   └── SimplePerlinNoise      # 1D Perlin Noise 유틸
│
├── behavior/           # 행동/성격 시스템
│   └── BehaviorController     # 성격 모드 + 센서 오버라이드
│
├── input/              # 입력 처리
│   ├── TouchHandler           # 터치 제스처 인식
│   ├── SensorHandler          # 하드웨어 센서 관리
│   └── MotionProcessor        # 상보필터 + 모션 제스처
│
├── renderer/           # Compose Canvas 렌더러
│   ├── EyeRenderer            # 인터랙티브 모드 눈 렌더링
│   ├── AmbientEyeRenderer     # Ambient 모드 눈 렌더링
│   └── MusicVisualizerRenderer # 음악 이퀄라이저 바
│
├── watchface/          # WatchFace API 기반 렌더러
│   ├── RobotEyeWatchFaceService    # WatchFaceService 진입점
│   ├── RobotEyeCanvasRenderer      # CanvasRenderer2 오케스트레이터
│   ├── WatchFaceEyeRenderer        # Canvas API 눈 렌더링
│   ├── WatchFaceAmbientRenderer    # Canvas API Ambient 렌더링
│   └── BootCompletedReceiver       # 부팅 시 서비스 시작
│
├── power/              # 전원 관리
│   ├── PowerProfile           # 배터리 단계별 프로필
│   └── FrameRateController    # 동적 프레임 레이트
│
├── service/            # 백그라운드 서비스
│   ├── KeepAliveService       # 포그라운드 서비스 (프로세스 유지)
│   └── MusicNotificationListener  # 음악 재생 감지
│
├── ui/                 # Compose UI
│   └── RobotEyeScreen         # 메인 Composable (오케스트레이터)
│
├── util/               # 유틸리티
│   └── WatchAiboLogger        # 로깅 (logcat + 파일 듀얼)
│
└── MainActivity        # 앱 진입점 (홈 런처)
```

### 의존성 그래프

```
                    ┌─────────────────────────────────────┐
                    │       RobotEyeScreen (Compose)       │
                    │    RobotEyeCanvasRenderer (Canvas)    │
                    │         [오케스트레이터 레이어]          │
                    └──────────────┬──────────────────────┘
                                   │
           ┌───────────┬───────────┼───────────┬──────────────┐
           v           v           v           v              v
    ┌──────────┐ ┌──────────┐ ┌──────────┐ ┌──────────┐ ┌──────────┐
    │ Emotion  │ │  Blink   │ │  Gaze    │ │ Behavior │ │  Music   │
    │ Engine   │ │Controller│ │Compositor│ │Controller│ │  Mode    │
    └────┬─────┘ └──────────┘ └──────────┘ └────┬─────┘ └────┬─────┘
         │                                       │            │
         v                                       v            v
    ┌──────────┐                          ┌──────────┐ ┌──────────┐
    │Expression│                          │  Sensor  │ │  Rhythm  │
    │Compositor│                          │ Handler  │ │Simulation│
    └────┬─────┘                          └────┬─────┘ └────┬─────┘
         │                                     │            │
         v                                     v            v
    ┌──────────┐                          ┌──────────┐ ┌──────────┐
    │ EyeState │                          │  Motion  │ │  Perlin  │
    │  (모델)  │                          │Processor │ │  Noise   │
    └────┬─────┘                          └──────────┘ └──────────┘
         │
    ┌────┴────────────────────────┐
    v                             v
┌──────────┐              ┌──────────────┐
│EyeRenderer│             │WatchFaceEye  │
│(Compose)  │             │Renderer(Canvas)│
└──────────┘              └──────────────┘
```

### 데이터 흐름 (프레임 루프)

매 프레임마다 실행되는 업데이트 순서 (RobotEyeScreen 기준):

```
[센서 이벤트] ─→ SensorHandler ─→ 콜백 ─→ 상태 변수 갱신
[터치 이벤트] ─→ TouchHandler ─→ 콜백 ─→ 상태 변수 갱신

프레임 루프 (withFrameMillis):
  1. PowerProfile 업데이트 (배터리 레벨 → 프로필 결정)
  2. BlinkController.update() → blinkProgress (0~1)
  3. GazeCompositor.composite() → (gazeX, gazeY)
  4. EmotionEngine.update() → EmotionState (expression + glowColor)
  5. BehaviorController.update() → BehaviorParams (blinkSpeed, gazeSpeed...)
  6. IdleLifeController.update() → microOpenness, microHeight, sparkEmotion
  7. MusicModeController.update() → beatIntensity, swayX, eyeScalePulse...
  8. ExpressionCompositor.composite() → 최종 EyeExpression
  9. EyeState 조립 (expression + gaze + blink + glow + specialEffect)
  10. EyeRenderer / WatchFaceEyeRenderer에 EyeState 전달 → 화면 그리기
```

---

## 3. 데이터 모델 분석

### EyeExpression - 눈 형태 파라미터

```kotlin
data class EyeExpression(
    val eyeWidth: Float = 0.25f,       // 눈 너비 (화면 대비 비율)
    val eyeHeight: Float = 0.30f,      // 눈 높이
    val eyeOpenness: Float = 1.0f,     // 열림 정도 (0=닫힘, 1=열림)
    val cornerRadius: Float = 0.35f,   // 모서리 둥글기 (0=직각, 0.5=원형)
    val leftEyeScale: Float = 1.0f,    // 왼쪽 눈 스케일 (비대칭)
    val rightEyeScale: Float = 1.0f,   // 오른쪽 눈 스케일 (비대칭)
    val eyeSpacing: Float = 0.18f,     // 눈 사이 간격
    val verticalOffset: Float = 0f     // 수직 위치 오프셋
)
```

**핵심 설계 원칙**: 모든 값이 화면 크기 대비 비율(0.0~1.0)로 정규화되어, 다양한 해상도에서 일관된 렌더링이 가능하다. Cozmo/Vector 로봇의 "동공 없이 눈 형태만으로 감정을 표현"하는 디자인을 따른다.

**프리셋과 보간**: 12개의 감정별 프리셋이 `companion object`에 정의되어 있으며, `lerpExpression()` 함수로 두 프리셋 사이를 smoothStep 보간한다.

```kotlin
fun lerpExpression(from: EyeExpression, to: EyeExpression, t: Float): EyeExpression {
    val s = smoothStep(t.coerceIn(0f, 1f))  // 3차 스무스 스텝
    return EyeExpression(
        eyeWidth = lerp(from.eyeWidth, to.eyeWidth, s),
        // ... 8개 속성 모두 보간
    )
}
```

### Emotion - 감정 열거형

12종의 감정이 정의되어 있으며, 각각 고유한 속성을 가진다:

| 감정 | 글로우 색상 | 자동 복귀(ms) | 전환 In/Out(ms) |
|------|-----------|-------------|----------------|
| NEUTRAL | 소프트 스카이블루 (#7EE8FA) | 0 (안 함) | 400/400 |
| HAPPY | 파스텔 그린 (#98FB98) | 4000 | 300/600 |
| ANGRY | 소프트 코랄 레드 (#FF6B6B) | 5000 | 200/500 |
| SAD | 파스텔 블루 (#82B1FF) | 6000 | 500/700 |
| SURPRISED | 소프트 레몬 옐로우 (#FFF176) | 2000 | 150/250 |
| SLEEPY | 따뜻한 피치 오렌지 (#FFCC80) | 0 | 600/800 |
| CURIOUS | 민트 (#A0E7E5) | 3000 | 300/400 |
| LOVE | 베이비 핑크 (#FFABCB) | 3500 | 350/500 |
| DIZZY | 파스텔 라벤더 (#D1A3FF) | 4000 | 200/400 |
| DEAD | 어둡고 탁한 레드 (#8B4545) | 0 | 800/1000 |
| STAR | 소프트 골드 (#FFE082) | 3000 | 250/350 |
| GROOVE | 시안 (#00FFFF) | 0 | 800/600 |

**자동 복귀 메커니즘**: `autoRevertMs > 0`인 감정은 설정된 시간 후 자동으로 NEUTRAL로 복귀한다. NEUTRAL, SLEEPY, DEAD, GROOVE는 자동 복귀하지 않는다.

### EyeState - 렌더러 입력 통합 상태

```kotlin
data class EyeState(
    val expression: EyeExpression,    // 눈 형태
    val emotion: Emotion,             // 현재 감정
    val gazeX: Float, gazeY: Float,   // 시선 위치 (-1~1)
    val blinkProgress: Float,         // 깜빡임 (0=열림, 1=닫힘)
    val glowIntensity: Float,         // 글로우 강도
    val glowColor: Color,             // 글로우 색상
    val specialEffect: SpecialEffect, // 특수 이펙트
    val isInteracting: Boolean,       // 인터랙션 중
    val bounceOffsetY: Float,         // 바운스 오프셋
    val dizzyRotation: Float          // 어지러움 회전각
)
```

### SpecialEffect - 특수 시각 이펙트

```kotlin
enum class SpecialEffect {
    NONE,         // 없음
    HEART_EYES,   // 하트 모양 눈 (더블탭)
    STAR_EYES,    // 별 모양 눈
    DEAD_EYES,    // X_X 죽은 눈 (배터리 낮음)
    DIZZY_SPIN,   // 눈 빙글빙글 (연속 빠른 탭)
    BOUNCE        // 통통 튀기 (걸음 감지)
}
```

### 모델 간 관계도

```
Emotion ──(1:1)──→ EyeExpression (fromEmotion 매핑)
   │                    │
   │ glowColor          │ 8개 형태 파라미터
   │ transitionMs       │
   v                    v
EmotionEngine ──(보간)──→ ExpressionCompositor ──→ EyeState
   │                                                  │
   │ EmotionState                                     │
   │ (expression + glowColor)                         v
   └──────────────────────────────────→ EyeRenderer / WatchFaceEyeRenderer
```

---

## 4. 감정/표현 엔진 분석

### EmotionEngine - 감정 상태 관리 엔진

**역할**: 감정 전환 시 부드러운 보간, 자동 복귀, 우선순위 기반 감정 관리를 담당한다.

**우선순위 시스템**:
```kotlin
enum class EmotionPriority {
    BASE,        // 기본 감정 (가장 낮음)
    BEHAVIOR,    // 행동 기반 (센서, 배터리 등)
    INTERACTION  // 인터랙션 (터치, 제스처 - 가장 높음)
}
```

높은 우선순위의 감정만 현재 감정을 덮어쓸 수 있어, 사용자 터치(INTERACTION)가 센서 이벤트(BEHAVIOR)보다 항상 우선한다.

**전환 보간 알고리즘**:
```
1. setEmotion() 호출
2. 이전 감정의 현재 보간 상태를 스냅샷 (getCurrentInterpolatedExpression)
3. 전환 시작 (transitionProgress = 0 → 1)
4. 매 프레임 update()에서:
   - elapsed / transitionDurationMs로 progress 계산
   - smoothStep(progress)로 보간 계수 산출
   - lerpExpression()으로 EyeExpression 보간
   - lerpColor()로 ARGB 채널별 색상 보간
5. progress >= 1 이면 전환 완료
6. autoRevertMs 경과 시 NEUTRAL로 forceRevert
```

**감정별 전환 속도 적응**: 감정 진입 시에는 해당 감정의 `transitionInMs`, 퇴장 시에는 이전 감정의 `transitionOutMs`를 사용한다. 예를 들어 SURPRISED(150ms)로 진입은 빠르고, SURPRISED에서 나갈 때(250ms)는 조금 더 느리다.

### ExpressionCompositor - 표정 레이어 합성기

**역할**: 여러 소스의 표정 파라미터를 레이어별로 합성하여 최종 EyeExpression을 생성한다. 상태를 갖지 않는 순수 함수형(stateless) 설계.

```kotlin
object ExpressionCompositor {
    fun composite(
        base: EyeExpression,          // REPLACE: 감정 기반 기본 표정
        microOpenness: Float = 0f,    // ADDITIVE: IdleLife 미세 표정
        microHeight: Float = 0f,      // ADDITIVE: IdleLife 미세 높이
        blinkProgress: Float = 0f,    // MULTIPLY: 깜빡임 마스크
        eyeScale: Float = 1f,         // MULTIPLY: 크라운 스케일
        musicScalePulse: Float = 0f,  // MULTIPLY: 음악 스케일 펄스
        musicOpennessPulse: Float = 0f // ADDITIVE: 음악 열림 펄스
    ): EyeExpression
}
```

**합성 순서**:
```
Step 1: REPLACE - base 표정이 기본
Step 2: ADDITIVE - microOpenness + musicOpennessPulse를 eyeOpenness에 합산
                   microHeight를 eyeHeight에 합산
Step 3: MULTIPLY - blinkProgress 마스크: openness * (1 - blinkProgress)
Step 4: MULTIPLY - 스케일 적용: leftEyeScale * (eyeScale + musicScalePulse)
Step 5: CLAMP - 모든 값을 유효 범위로 클램핑
```

### BehaviorController - 행동/성격 시스템

**역할**: 시간대 기반 성격 모드, 센서 상태 오버라이드, 특수 행동 판정을 관리한다.

**성격 모드** (현재 CALM_CAT으로 고정):
```kotlin
enum class PersonalityMode {
    CURIOUS_PUPPY,  // 06:00~12:00 - 활발
    PRANKSTER,      // 12:00~18:00 - 장난
    CALM_CAT,       // 18:00~22:00 - 차분
    SLEEPY          // 22:00~06:00 - 졸림
}
```

**행동 파라미터 우선순위**:
```
1. NEUTRAL_BASE (고정 기본 파라미터)
   ↓ 걷기 중?
2. WALKING_OVERRIDE (활발 파라미터로 오버라이드)
   ↓ 감정 오버라이드?
3. overrideEmotion (손목 올림, 오래 안봄 등)
   ↓ 심박수 배율?
4. heartRateMultiplier 적용 (0.5~2.0)
```

**특수 행동 시퀀스 - "삐짐 → 기쁨"**:
10분 이상 손목을 올리지 않으면 SAD(삐짐) 상태 진입. 이후 손목을 올리면:
```
Phase 1: SAD (1초) → Phase 2: SURPRISED (1.5초) → Phase 3: HAPPY (2초) → 종료
```

---

## 5. 시선/깜빡임 시스템

### GazeCompositor - 다중 레이어 시선 합성

**핵심 설계**: 5개의 독립적인 시선 레이어를 priority + blendMode로 합성한다.

```kotlin
val idleGaze  = GazeLayerController(lerpSpeed=0.06f, REPLACE,  priority=0)   // 자동 랜덤 시선
val tiltOffset= GazeLayerController(lerpSpeed=0.15f, ADDITIVE, priority=0)   // 손목 기울기
val tapTarget = GazeLayerController(lerpSpeed=0.12f, REPLACE,  priority=5)   // 탭 위치
val touchDrag = GazeLayerController(lerpSpeed=0.25f, REPLACE,  priority=10)  // 드래그 추적
val musicSway = GazeLayerController(lerpSpeed=0.20f, ADDITIVE, priority=0)   // 음악 스윙
```

**합성 알고리즘**:
```
1. 모든 레이어를 독립적으로 LERP 업데이트 (프레임 독립적)
2. weight > 0인 REPLACE 레이어 중 최고 priority를 base로 선택
3. weight > 0인 모든 ADDITIVE 레이어를 합산
4. 최종 = base + additive, clamp(-1, 1)
```

**Idle 타이머**: 1.5~4초 간격(속도 배율 적용)으로 자동 `randomLook` 실행. X: -0.7~0.7, Y: -0.3~0.3 범위.

**tapTarget 감쇠**: 탭 발생 시 weight=1로 설정, 이후 매 프레임 `tapWeightDecayRate * deltaTime`만큼 감쇠하여 2초에 걸쳐 0으로 소멸.

### BlinkController - 깜빡임 상태 머신

**상태 머신**:
```
IDLE ──(타이머 or 트리거)──→ CLOSING ──(닫힘 완료)──→ OPENING ──(열림 완료)──→ IDLE
                                                                              ↓ (더블 블링크)
                                                                     DOUBLE_BLINK_GAP ──(120ms)──→ CLOSING
```

**비대칭 속도**: 닫히는 단계(35%)가 열리는 단계(65%)보다 빠르다.
- CLOSING: `easeIn(t) = t^2` (가속)
- OPENING: `1 - easeOut(t) = 1 - (1-(1-t)^2)` (감속)

**자동 깜빡임**: 3~8초 간격(속도 배율로 조절). 성격이 빠를수록 더 자주 깜빡인다.

```kotlin
// 속도 배율 적용 예시
val adjustedMin = (minIntervalMs / speedMultiplier).toLong().coerceAtLeast(500L)
val adjustedMax = (maxIntervalMs / speedMultiplier).toLong().coerceAtLeast(adjustedMin + 500L)
```

### GazeController (레거시)

단일 레이어 시선 컨트롤러로, 현재 GazeCompositor로 대체되었다. LERP 기반 부드러운 시선 이동, Idle 모드 자동 시선 이동 등의 기본 기능을 제공하지만, 다중 입력 소스(터치, 센서, 음악)를 동시에 처리하는 데 한계가 있어 GazeCompositor가 도입되었다.

---

## 6. 렌더링 파이프라인

### 이중 렌더링 시스템

이 프로젝트는 두 가지 독립적인 렌더링 파이프라인을 가진다:

**1. Compose Canvas 렌더러** (Activity 모드용):
```
EyeState → EyeRenderer (@Composable) → Compose DrawScope → Canvas
         → AmbientEyeRenderer (Ambient 모드)
         → MusicVisualizerRenderer (음악 모드 오버레이)
```

**2. android.graphics.Canvas 렌더러** (WatchFace 모드용):
```
EyeState → WatchFaceEyeRenderer → android.graphics.Canvas
         → WatchFaceAmbientRenderer (Ambient 모드)
```

### EyeRenderer (Compose) - 렌더링 순서

```kotlin
@Composable
fun EyeRenderer(eyeState: EyeState, onEyeBoundsCalculated: ((EyeBounds) -> Unit)?) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        // 1. 배경 검정
        drawRect(color = Color.Black, size = size)
        
        // 2. 원형 클리핑 (Wear OS 원형 디스플레이)
        clipPath(clipCirclePath) {
            // 3. DIZZY_SPIN 시 전체 회전
            if (isDizzy) {
                rotate(degrees = dizzyAngle) {
                    renderBothEyes(...)
                }
            } else {
                renderBothEyes(...)
            }
            // 4. EyeBounds 콜백 (터치 판정용)
            onEyeBoundsCalculated?.invoke(bounds)
        }
    }
}
```

**단일 눈 렌더링 파이프라인**:
```
1. 눈 크기 계산: baseWidth/Height * eyeScale
2. 깜빡임 적용: baseHeight * (1 - blinkProgress) * eyeOpenness
3. 특수 이펙트 분기:
   - HEART_EYES → renderHeartEye() (베지에 커브 하트)
   - DEAD_EYES → renderDeadEye() (X_X 교차선)
   - 기타 → 일반 RoundRect
4. 시선 오프셋: gaze * eyeSize * 0.18
5. 글로우 레이어: BlurMaskFilter + nativeCanvas
6. 눈 본체: drawRoundRect (단색, 동공 없음)
7. STAR_EYES 오버레이: 5각 별 Path
```

### 네온 글로우 구현

```kotlin
// BlurMaskFilter 캐싱으로 GC 방지
val glowBlurRadius = 28f * eyeState.glowIntensity
glowPaint.asFrameworkPaint().apply {
    color = eyeState.glowColor.copy(alpha = 0.6f * glowIntensity).toArgb()
    maskFilter = BlurMaskFilter(glowBlurRadius, BlurMaskFilter.Blur.NORMAL)
}
// Compose Canvas에서 nativeCanvas로 폴백하여 BlurMaskFilter 적용
drawContext.canvas.nativeCanvas.drawRoundRect(
    left, top, right, bottom,
    cornerRadius, cornerRadius,
    glowPaint.asFrameworkPaint()
)
```

### WatchFaceEyeRenderer vs EyeRenderer

WatchFaceEyeRenderer는 EyeRenderer의 Canvas API 포팅이다:

| 항목 | EyeRenderer (Compose) | WatchFaceEyeRenderer (Canvas) |
|------|----------------------|------------------------------|
| API | Compose DrawScope | android.graphics.Canvas |
| 그리기 | drawRoundRect, drawPath | canvas.drawRoundRect, canvas.drawPath |
| Paint | Compose Paint + nativeCanvas 폴백 | android.graphics.Paint 직접 사용 |
| 클리핑 | clipPath() DSL | canvas.clipPath() |
| 용도 | Activity 내 Composable | WatchFaceService CanvasRenderer |

### Ambient 모드 렌더링

Wear OS 가이드라인에 따라 전력을 최소화한다:
- 검은 배경 + **흰색 윤곽선만** (Stroke 스타일)
- 글로우 효과 없음
- 특수 이펙트 무시
- 번인 보호 오프셋 적용 (랜덤 -10~+10px)
- Low-bit Ambient 시 안티앨리어싱 비활성화

### MusicVisualizerRenderer

화면 하단에 16개의 이퀄라이저 바를 표시한다:
- **레이아웃**: 화면 폭의 85% 영역에 16개 바 균등 배치
- **높이**: amplitude * 화면 높이의 40%
- **글로우**: BlurMaskFilter + nativeCanvas 패턴
- **원형 클리핑**: 각 바의 X좌표 기반 원형 경계 계산을 **캐싱**하여 매 프레임 sqrt 재계산 방지
- **성능 최적화**: `glowIntensity <= 0.5`이면 글로우 레이어 스킵

---

## 7. 입력 처리 시스템

### TouchHandler - 터치 제스처 인식

**지원 제스처**:
| 제스처 | 감지 방법 | 결과 |
|--------|---------|------|
| 탭 | detectTapGestures.onTap | 시선 이동 + SURPRISED |
| 더블탭 | detectTapGestures.onDoubleTap | HEART_EYES + LOVE |
| 쓰다듬기 | 눈 위 드래그 3회+ 이동 | HAPPY |
| 연속 빠른 탭 | 500ms 내 3회+ 탭 | DIZZY_SPIN |
| 드래그 시선 추적 | 눈 밖 드래그 | 시선이 손가락 따라감 |

**좌표 정규화**: 454x454 원형 화면 기준으로 (-1, -1) ~ (1, 1)로 정규화.

```kotlin
fun normalizeCoordinates(x: Float, y: Float): Pair<Float, Float> {
    val normalizedX = ((x - 227f) / 227f).coerceIn(-1f, 1f)
    val normalizedY = ((y - 227f) / 227f).coerceIn(-1f, 1f)
    return normalizedX to normalizedY
}
```

**눈 위/밖 판정**: `EyeBounds.containsPoint(x, y, padding=20f)` 함수로 렌더링된 눈의 바운딩박스(20px 패딩) 안에 있는지 판정. 눈 위 드래그는 쓰다듬기, 눈 밖 드래그는 시선 추적이 된다.

### SensorHandler - 하드웨어 센서 관리

**지원 센서**:
| 센서 | 용도 | 샘플링 주기 |
|------|------|-----------|
| TYPE_ACCELEROMETER | 기울기, 손목올림, 흔들림 | SENSOR_DELAY_UI (~60ms) |
| TYPE_GYROSCOPE | 상보필터, 급회전 | 100ms |
| TYPE_STEP_DETECTOR | 걸음 감지 | SENSOR_DELAY_NORMAL |
| TYPE_HEART_RATE | 심박수 | 30초 측정 / 5분 휴식 |
| TYPE_LOW_LATENCY_OFFBODY_DETECT | 착용 감지 | SENSOR_DELAY_NORMAL |
| BroadcastReceiver | 배터리 레벨/충전 | 이벤트 기반 |

**심박수 주기적 샘플링**: PPG LED 상시 발광을 방지하기 위해 30초 측정 → 5분 휴식 사이클로 운영한다.

```kotlin
private fun startPeriodicHeartRate() {
    hrPeriodicJob = hrCoroutineScope.launch {
        while (isActive) {
            registerHeartRate()           // 30초간 센서 등록
            delay(HR_MEASURE_DURATION_MS) // 30초 대기
            unregisterHeartRate()         // 센서 해제
            delay(HR_REST_DURATION_MS)    // 5분 대기
        }
    }
}
```

**3센서 융합 착용 판정**: Off-Body IR 센서, 가속도계 분산, 심박수 감지를 OR 로직으로 융합하고, 30초 hysteresis를 적용하여 오판을 방지한다.

```
착용 판정 = offBodyWearing OR accelActive OR hrDetected
- 하나라도 true → 즉시 "착용" 판정
- 모두 false → 30초 연속 유지 후 "미착용" 판정
```

### MotionProcessor - 상보필터 + 모션 제스처

가속도계와 자이로스코프를 상보필터(Complementary Filter)로 융합하여 안정적인 기울기를 계산한다:

```kotlin
// 상보필터: 2% 가속도계 + 98% 자이로 (COMPLEMENTARY_ALPHA = 0.02f)
filteredPitch = ALPHA * accelPitch + (1 - ALPHA) * filteredPitch
filteredRoll  = ALPHA * accelRoll  + (1 - ALPHA) * filteredRoll

// 자이로 없으면 가속도계 단독 (로우패스 필터)
tiltX = (accelRoll / (PI/2)).coerceIn(-1f, 1f)
```

**제스처 감지**:
- **흔들림**: 3축 합성 가속도 > 12 m/s^2, 1초 쿨다운
- **급회전**: 3축 합성 각속도 > 2 rad/s, 1초 쿨다운

---

## 8. 음악 모드 시스템

### MusicNotificationListener - 음악 재생 감지

`NotificationListenerService`를 상속하여 `MediaSessionManager.getActiveSessions()`로 음악 재생 상태를 감지한다.

```
감지 흐름:
1. NotificationListenerService 연결 (ADB로 권한 부여 필요)
2. MediaSessionManager에 ActiveSessionsChangedListener 등록
3. 각 MediaController에 Callback 등록 (PlaybackState, Metadata 변경)
4. PlaybackState.STATE_PLAYING 감지 시 isMusicPlaying = true
5. 알림 Post/Remove 시에도 재확인
```

**폴백 메커니즘**: RobotEyeScreen/RobotEyeCanvasRenderer에서 `MusicNotificationListener.isMusicPlaying || AudioManager.isMusicActive`로 하이브리드 감지. NotificationListener가 BT 폰 음악을, AudioManager가 워치 로컬 음악을 커버한다.

### MusicModeController - 음악 반응 모드

**전환 애니메이션**: 진입 1.5초, 퇴장 2초의 부드러운 전환.

**출력값**:
| 출력 | 범위 | 용도 |
|------|------|------|
| beatIntensity | 0~1 | 비트 강도 |
| swayX | -0.3~0.3 | 좌우 시선 스윙 |
| swayY | 0~0.15 | 상하 바운스 |
| eyeScalePulse | 0~0.05 | 눈 크기 펄스 |
| glowPulse | 0~0.25 | 글로우 밝기 펄스 |
| isSquinting | bool | 눈 가늘게 감기 |
| barAmplitudes | 16x [0~1] | 비주얼라이저 바 |

**Squint (가늘게 감기)**: 2~3비트 중 1번, beatIntensity > 0.7이고 강박일 때 트리거. 550ms (150ms 감기 + 400ms 복귀) 유지.

### RhythmSimulationEngine - 가짜 BPM 리듬 생성

실제 오디오 데이터 없이 자연스러운 리듬감을 생성한다.

```
구성:
- BPM: 80~140 범위에서 부드럽게 변동 (Perlin noise 미세 변동)
- 강세 패턴: BASIC, SYNCO, HALF, BUILDUP 순환 (16비트마다)
- 비트 곡선: ADSR 엔벨로프 (attack 0~0.1, decay 0.1~0.3, sustain+release 0.3~1.0)
- 에너지: Perlin noise로 0.4~1.0 범위 변동
- 스웨이: Perlin noise로 자연스러운 좌우 흔들림 위상 생성
```

### 비주얼라이저 바 생성 파이프라인

```
1. 8밴드 Perlin noise 생성
   → bands[i] = base(0.3) + beat(0.5*beatIntensity) + noise(0.2*perlin) → clamp(0,1)
2. 8밴드 → 16바 선형 보간
3. 양방향 스무딩 (좌→우 30%, 우→좌 15%)
4. transitionProgress 적용 (전환 중 스케일링)
```

---

## 9. 전원 관리

### PowerProfile - 배터리 레벨별 프로필

5단계 배터리 프로필과 충전 중 풀 파워:

| 배터리 | 프로필 | FPS (Active/Idle) | 글로우 | 애니메이션 | 센서 |
|--------|--------|-------------------|--------|-----------|------|
| >50% / 충전 | FULL_POWER | 30/5 | 100% | FULL | ALL |
| 20~50% | MODERATE | 30/4 | 70% | REDUCED | NO_STEP |
| 10~20% | LOW_POWER | 15/3 | 40% | MINIMAL | ACCEL_ONLY |
| 5~10% | CRITICAL | 5/5 | 20% | STATIC | NONE |
| <5% | EMERGENCY | 1/1 | 10% | DEAD | NONE |

**AnimationLevel 단계**:
- **FULL**: 모든 애니메이션 (깜빡임, 시선, 바운스, 어지러움)
- **REDUCED**: 바운스/어지러움 제거, 시선+깜빡임만
- **MINIMAL**: 깜빡임만
- **STATIC**: 정적 (애니메이션 없음)
- **DEAD**: DEAD 표정 고정 (X_X)

### FrameRateController - 동적 프레임 레이트

```kotlin
fun getDelayMs(): Long {
    if (isAmbient) return 1000L           // 1fps
    if (isPseudoAmbient) return 500L      // 2fps
    if (isAnimating) return activeInterval // PowerProfile에 따름
    return idleInterval                    // PowerProfile에 따름
}
```

**Pseudo-Ambient 모드**: 5분 동안 상호작용 없으면 진입. 착용 중이고 음악 미재생일 때만. 2fps로 감소하고 글로우를 끈다.

**애니메이션 상태 판별**: 어지러움, 바운스, 음악 전환 중일 때만 "animating"으로 판정. 자동 깜빡임과 센서 노이즈는 의도적으로 제외하여 idle FPS 전환이 원활하게 동작한다.

### 센서 정책

```kotlin
enum class SensorPolicy {
    ALL,        // 가속도계 + 자이로 + 걸음 + 심박 + Off-Body
    NO_STEP,    // 걸음 비활성
    ACCEL_ONLY, // 가속도계 + 자이로만
    NONE        // 모두 비활성
}
```

배터리 프로필 변경 시 `sensorHandler.applySensorPolicy()`로 불필요한 센서를 해제하여 전력을 절약한다.

---

## 10. 서비스 아키텍처

### KeepAliveService - 포그라운드 서비스

```kotlin
class KeepAliveService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, createNotification())
        return START_STICKY  // 시스템에 의해 종료 시 재시작
    }
}
```

- `START_STICKY`로 시스템 종료 후 자동 재시작
- `OngoingActivity`로 워치페이스에 복귀 칩 표시
- 부팅 시 `BootCompletedReceiver`가 자동 시작

### RobotEyeWatchFaceService - 워치페이스 서비스

`WatchFaceService`를 상속하여 표준 워치페이스로 등록된다:

```kotlin
override suspend fun createWatchFace(...): WatchFace {
    val renderer = RobotEyeCanvasRenderer(context, surfaceHolder, watchState, ...)
    return WatchFace(watchFaceType = WatchFaceType.DIGITAL, renderer = renderer)
        .apply { setTapListener(renderer) }
}
```

### RobotEyeCanvasRenderer - WatchFace 오케스트레이터

Activity의 `RobotEyeScreen`과 동일한 오케스트레이션 로직을 `Renderer.CanvasRenderer2`에서 구현한다.

**생명주기**:
```
init() → 센서 시작
render() → 매 프레임 업데이트 + 렌더링 (interactiveDrawModeUpdateDelayMillis로 FPS 제어)
renderHighlightLayer() → 검정 배경
onDestroy() → 센서 정지
```

**두 오케스트레이터(RobotEyeScreen vs RobotEyeCanvasRenderer)의 차이점**:

| 항목 | RobotEyeScreen | RobotEyeCanvasRenderer |
|------|---------------|----------------------|
| UI 프레임워크 | Compose | Canvas API |
| 프레임 루프 | `withFrameMillis` + `delay` | `interactiveDrawModeUpdateDelayMillis` |
| 터치 처리 | TouchHandler + Modifier | WatchFace.TapListener |
| 바운스 | Compose Animatable | 수동 상태 머신 |
| 음악 폴링 | LaunchedEffect 코루틴 | render() 내 타이머 |

---

## 11. 외부 연동 가능성 분석

### 현재 외부 통신 현황

현재 앱은 **외부 통신 인터페이스가 전혀 없다**. 블루투스, Wearable Data API, MessageClient, DataClient 등 어떤 것도 구현되어 있지 않다. 유일한 외부 소스는 `MusicNotificationListener`의 MediaSession 감지(단방향, 읽기 전용)이다.

### 스마트폰 NPU LLM 에이전트 연동 포인트 분석

향후 스마트폰의 NPU LLM 에이전트와 블루투스로 연동할 때, 다음 포인트들이 핵심 인터페이스가 된다:

#### 포인트 1: EmotionEngine - 감정 주입

**가장 직접적인 연동 포인트.** LLM 에이전트가 대화 맥락에 따라 워치의 감정을 제어할 수 있다.

```kotlin
// 현재 인터페이스 - 외부에서 호출 가능
emotionEngine.setEmotion(
    emotion = Emotion.HAPPY,       // 12종 감정 중 선택
    trigger = "LLM: 사용자 칭찬",   // 트리거 설명 (로깅)
    priority = EmotionEngine.EmotionPriority.INTERACTION  // 최고 우선순위
)
```

**필요한 확장**:
- 외부 메시지 수신 → `setEmotion()` 호출 라우터
- 감정 전환 속도를 외부에서 제어하는 API (`setTransitionDuration` 이미 존재)
- 커스텀 감정 조합 지원 (EyeExpression 직접 전달)

#### 포인트 2: GazeCompositor - 시선 제어

**LLM 에이전트가 눈의 시선 방향을 제어**할 수 있다. 이미 다중 레이어 시스템이 있으므로, 새 레이어를 추가하면 된다.

```kotlin
// 새 레이어 추가 예시
val llmGaze = GazeLayerController(
    lerpSpeed = 0.10f,
    blendMode = GazeBlendMode.REPLACE,
    priority = 8  // tapTarget(5)보다 높고 touchDrag(10)보다 낮음
)
```

#### 포인트 3: BehaviorController - 성격 모드 전환

**LLM 에이전트가 로봇의 성격을 동적으로 변경**할 수 있다.

```kotlin
// 현재 코드 (고정)
var currentMode: PersonalityMode = PersonalityMode.CALM_CAT
    private set

// 확장 필요: public setter 또는 setPersonality(mode) 메서드 추가
```

성격 모드 변경 시 `BehaviorParams`의 모든 파라미터(blinkSpeed, gazeSpeed, gazeFrequency, reactionIntensity, baseEmotion)가 한꺼번에 바뀌므로, 눈 전체의 느낌이 달라진다.

#### 포인트 4: SpecialEffect - 특수 이펙트 트리거

```kotlin
// 현재 지원 이펙트
enum class SpecialEffect {
    NONE, HEART_EYES, STAR_EYES, DEAD_EYES, DIZZY_SPIN, BOUNCE
}
```

LLM 에이전트가 특정 상황에서 특수 이펙트를 트리거할 수 있다. 예: 칭찬받으면 STAR_EYES, 충격적인 소식에 DEAD_EYES.

#### 포인트 5: IdleLifeController - 자율 행동 제어

```kotlin
// 이미 외부에서 제어 가능한 속성들
idleLifeController.isEnabled = true/false
idleLifeController.heartRateMultiplier = 1.0f  // 스파크 빈도 조절
```

LLM 에이전트가 대화 중에는 `isEnabled = false`로 자율 행동을 억제하고, 직접 감정을 제어할 수 있다.

#### 포인트 6: MusicModeController - 음악 모드 오버라이드

LLM 에이전트가 음악 재생 감지를 오버라이드하거나, 음악 모드의 파라미터를 조절할 수 있다.

### 구체적 연동 아키텍처 제안

```
[스마트폰]                              [TicWatch Pro 5]
                                        
NPU LLM Agent                          Watch Aibo
    │                                       │
    │ 추론 결과                               │
    v                                       │
BluetoothGatt/                    BluetoothGatt/
MessageClient  ──── BLE ────→    MessageClient
    │                                       │
    │                                       v
    │                               ┌──────────────┐
    │                               │ CommandRouter │
    │                               │ (새로 구현)    │
    │                               └──────┬───────┘
    │                                      │
    │                          ┌───────────┼───────────┐
    │                          v           v           v
    │                    EmotionEngine  GazeComp  BehaviorCtrl
    │                                       │
    │                                       v
    │                                   EyeState
    │                                       │
    │                                       v
    │                                   Renderer
    │
    │ 상태 보고 (역방향)
    │
    ◄───── 현재 감정, 센서 데이터, 배터리 등 ─────
```

**추천 통신 프로토콜**:

1. **Wearable MessageClient** (간단한 명령 전달):
```kotlin
// 스마트폰 → 워치: 감정 변경 명령
data class EmotionCommand(
    val emotion: String,        // "HAPPY", "SAD", etc.
    val priority: String,       // "INTERACTION", "BEHAVIOR"
    val trigger: String,        // "LLM: 사용자 칭찬"
    val durationMs: Long?,      // null이면 자동 복귀
    val transitionMs: Long?     // null이면 기본값
)
```

2. **Wearable DataClient** (상태 동기화):
```kotlin
// 워치 → 스마트폰: 현재 상태 보고
data class WatchState(
    val currentEmotion: String,
    val heartRate: Float,
    val batteryLevel: Int,
    val isWearing: Boolean,
    val isWalking: Boolean,
    val isAmbient: Boolean
)
```

### AndroidManifest.xml에 필요한 추가 권한

```xml
<!-- 블루투스 연동용 (현재 없음) -->
<uses-permission android:name="android.permission.BLUETOOTH" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />

<!-- Wearable Data Layer API용 -->
<uses-permission android:name="com.google.android.gms.permission.WEARABLE_DATA" />
```

---

## 12. 현재 한계점 및 확장 포인트

### 한계점

#### H1. 두 오케스트레이터의 코드 중복
`RobotEyeScreen`(Compose)과 `RobotEyeCanvasRenderer`(Canvas)가 거의 동일한 프레임 루프 로직을 각각 구현하고 있다. 엔진 클래스는 공유하지만 오케스트레이션 코드가 ~400줄씩 중복된다.

**확장 포인트**: 공통 오케스트레이션 로직을 `EyeOrchestrator` 클래스로 추출하고, 두 렌더러가 이를 위임(delegate)하는 구조로 리팩토링.

#### H2. 외부 통신 인터페이스 부재
블루투스, Wearable Data API 등 외부 통신이 전혀 없다.

**확장 포인트**: `CommandRouter` 또는 `ExternalCommandService` 구현. BLE GATT 서버 또는 Wearable MessageClient 리스너를 추가하여 스마트폰 연동.

#### H3. 성격 모드 고정 (CALM_CAT)
`BehaviorController`에 4종의 성격 모드가 정의되어 있지만, 현재 `CALM_CAT`으로 하드코딩. 시간대 기반 자동 전환이 비활성화.

**확장 포인트**: `currentMode`에 public setter 추가. LLM 에이전트가 상황에 따라 성격을 동적으로 전환.

#### H4. 음악 모드에서 실제 오디오 데이터 미사용
`RhythmSimulationEngine`이 가짜 BPM으로 리듬을 시뮬레이션한다. 실제 오디오 FFT 데이터를 사용하지 않아 음악과 비주얼라이저가 동기화되지 않는다.

**확장 포인트**: `AudioManager.generateAudioSessionId()` + `Visualizer` API로 실제 오디오 데이터 획득. 또는 스마트폰에서 FFT 데이터를 BLE로 전송.

#### H5. 감정 확장성
현재 12종의 감정이 `enum class`로 고정되어 있어, 새 감정 추가 시 코드 수정이 필요하다.

**확장 포인트**: `EyeExpression`을 직접 전달받는 `setCustomExpression()` API 추가. LLM 에이전트가 사전 정의되지 않은 미세한 감정 조합을 표현.

#### H6. Compose Path → Android Path 변환의 리플렉션 의존
`EyeRenderer.kt`에서 Compose Path를 Android Path로 변환할 때 리플렉션(`getDeclaredField("internalPath")`)을 사용한다:

```kotlin
private fun Path.asAndroidPath(): android.graphics.Path {
    try {
        val field = this::class.java.getDeclaredField("internalPath")
        field.isAccessible = true
        return field.get(this) as android.graphics.Path
    } catch (e: Exception) {
        // 폴백: 빈 패스 반환 (글로우만 생략)
        return android.graphics.Path()
    }
}
```

이는 Compose 내부 구현에 의존하므로 버전 업데이트 시 깨질 수 있다.

### 확장 포인트 요약

| 번호 | 확장 포인트 | 난이도 | 우선순위 |
|------|-----------|--------|---------|
| E1 | 블루투스 CommandRouter 구현 | 중 | **최우선** (LLM 연동 핵심) |
| E2 | Wearable DataClient 상태 동기화 | 중 | **최우선** (양방향 통신) |
| E3 | 공통 오케스트레이터 추출 | 중 | 높음 (유지보수성) |
| E4 | 성격 모드 동적 전환 API | 낮 | 높음 (LLM 활용) |
| E5 | 커스텀 감정/표정 API | 낮 | 높음 (LLM 미세 제어) |
| E6 | 실제 오디오 FFT 연동 | 높 | 중간 |
| E7 | TTS 립싱크 (눈 열림 동기화) | 중 | 중간 (LLM 음성 출력 시) |
| E8 | 알림 연동 (메시지/전화) | 중 | 중간 |
| E9 | 리플렉션 제거 (Path 변환) | 낮 | 낮음 |

### LLM 에이전트 연동 시 권장 구현 순서

```
Phase 1: 기반 통신 (E1 + E2)
  → BluetoothGattServer 또는 MessageClient 구현
  → 명령 수신 + 상태 보고 양방향 통신
  → CommandRouter: JSON 명령 → EmotionEngine/GazeCompositor 라우팅

Phase 2: 감정/행동 제어 (E4 + E5)
  → 성격 모드 동적 전환 API
  → 커스텀 EyeExpression 직접 전달 API
  → 특수 이펙트 트리거 API

Phase 3: 고급 연동 (E7 + E8)
  → TTS 출력 시 눈 열림 동기화 (립싱크)
  → 알림 수신 시 감정 반응 (메시지: CURIOUS, 전화: SURPRISED)

Phase 4: 리팩토링 (E3 + E9)
  → 오케스트레이터 통합
  → 기술 부채 해소
```

---

## 부록: 파일별 줄 수

| 파일 | 줄 수 |
|------|-------|
| RobotEyeScreen.kt | 627 |
| SensorHandler.kt | 722 |
| EyeRenderer.kt | 566 |
| BehaviorController.kt | 520 |
| RobotEyeCanvasRenderer.kt | 415 |
| EmotionEngine.kt | 441 |
| BlinkController.kt | 331 |
| GazeController.kt | 297 |
| WatchFaceEyeRenderer.kt | 274 |
| MusicModeController.kt | 330 |
| TouchHandler.kt | 225 |
| RhythmSimulationEngine.kt | 195 |
| IdleLifeController.kt | 194 |
| MusicVisualizerRenderer.kt | 198 |
| GazeCompositor.kt | 188 |
| WatchAiboLogger.kt | 187 |
| PowerProfile.kt | 149 |
| FrameRateController.kt | 167 |
| EyeExpression.kt | 147 |
| MotionProcessor.kt | 118 |
| AmbientEyeRenderer.kt | 161 |
| WatchFaceAmbientRenderer.kt | 114 |
| Emotion.kt | 103 |
| KeepAliveService.kt | 95 |
| MusicNotificationListener.kt | 183 |
| MainActivity.kt | 90 |
| ExpressionCompositor.kt | 51 |
| EyeState.kt | 51 |
| RobotEyeWatchFaceService.kt | 57 |
| SimplePerlinNoise.kt | 39 |
| BootCompletedReceiver.kt | 27 |
