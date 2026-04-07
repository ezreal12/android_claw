# Watch Aibo UI 리팩토링 심층 분석 보고서

**작성일**: 2026-04-07
**대상**: watch_aibo Wear OS 스마트워치 앱
**목적**: 로봇 눈 화면에 알림/메시지 시스템 추가를 위한 아키텍처 분석 및 설계

---

## 1. 현재 워치 UI 아키텍처 분석

### 1.1 RobotEyeScreen.kt 전체 구조 (664줄, 단일 Composable)

현재 `RobotEyeScreen`은 **거대 단일 Composable 함수**로, 로봇 눈의 모든 로직이 하나의 함수 안에 집중되어 있다.

```
RobotEyeScreen (664줄)
  |
  |-- [1] 컨트롤러 초기화 (8개: Blink, Gaze, Emotion, Behavior, Power, FrameRate, IdleLife, Music)
  |-- [2] 합성 상태 (15개 mutableState 변수)
  |-- [3] 터치 이벤트 리스너 (TouchEventListener 구현 - 5개 콜백)
  |-- [4] 센서 이벤트 리스너 (SensorEventListener 구현 - 8개 콜백)
  |-- [5] 핸들러 인스턴스 (TouchHandler, SensorHandler)
  |-- [6] 라이프사이클 관리 (DisposableEffect x 2: Sensor, Wearable)
  |-- [7] 음악 재생 감지 (LaunchedEffect - AudioManager 폴링)
  |-- [8] 바운스 애니메이션 (LaunchedEffect)
  |-- [9] 메인 프레임 루프 (LaunchedEffect - 12단계 업데이트 파이프라인)
  |-- [10] UI 렌더링 (Box → EyeRenderer / AmbientEyeRenderer / MusicVisualizerRenderer)
  |-- [유틸] handleSpecialBehaviors() (별도 private fun)
```

**핵심 문제점**:
- 600줄 제한을 초과 (664줄)
- 단일 함수에 초기화, 비즈니스 로직, 프레임 루프, UI가 혼재
- 화면 전환 개념 없음 (단일 화면 앱)
- 새 기능 추가 시 더 비대해질 위험

### 1.2 현재 화면 전환 방식

**화면 전환이 없다.** `MainActivity.setContent`에서 곧바로 `RobotEyeScreen()`을 호출하며, Navigation 컴포넌트가 전혀 사용되지 않는다.

```kotlin
// MainActivity.kt (현재)
setContent {
    RobotEyeScreen(
        isAmbient = isAmbient.value,
        isLowBitAmbient = isLowBitAmbient.value,
        burnInProtectionRequired = burnInProtectionRequired.value
    )
}
```

### 1.3 터치 이벤트 처리 방식

```
사용자 터치
   |
   v
Modifier.watchAiboTouchInput(touchHandler)   ← pointerInput 2개:
   |                                              1) detectTapGestures (탭, 더블탭)
   |                                              2) detectDragGestures (드래그)
   v
TouchHandler                                  ← 좌표 정규화(-1~1), 연속탭 감지
   |
   v
TouchEventListener 구현 (RobotEyeScreen 내부)
   |
   +-- onTap → 시선 이동 + SURPRISED + 깜빡임
   +-- onDoubleTap → LOVE + HEART_EYES
   +-- onPetting → HAPPY
   +-- onRapidTaps → DIZZY + DIZZY_SPIN
   +-- onDragGaze → 시선 추적
```

**핵심 관찰**: 현재 모든 터치가 감정/시선 반응으로 연결되어 있다. 알림 아이콘 터치는 **별도 터치 영역 분리**가 필요하다.

### 1.4 Wear OS Compose Navigation 사용 여부

`build.gradle.kts`에 `androidx.wear.compose:compose-navigation:1.4.1`이 이미 의존성에 포함되어 있지만, **실제 코드에서 전혀 사용하지 않는다.** 이는 리팩토링 시 추가 의존성 없이 바로 Navigation을 도입할 수 있다는 뜻이다.

### 1.5 Activity 모드 vs WatchFace 모드의 UI 차이

| 항목 | Activity 모드 (MainActivity) | WatchFace 모드 (RobotEyeWatchFaceService) |
|------|---------------------------|----------------------------------------|
| 진입 | HOME 런처 | 워치페이스 선택 |
| UI | Compose (RobotEyeScreen) | WatchFace Canvas |
| 터치 | 전체 입력 가능 | 제한적 (탭만) |
| Navigation | 도입 가능 | 불가 (워치페이스는 단일 화면) |
| 알림 UI | 구현 가능 | 구현 불가 |

**결론**: 알림/메시지 UI는 **Activity 모드에서만** 구현 가능하다. WatchFace 모드에서는 알림 배지 정도만 표시할 수 있다.

---

## 2. 네비게이션 아키텍처 설계

### 2.1 SwipeDismissableNavHost 도입 방안

Wear OS의 `SwipeDismissableNavHost`는 좌/우 스와이프로 뒤로 가기를 자동 처리하는 Navigation 컴포넌트다.

```
SwipeDismissableNavHost
  |
  +-- "robot_eye" (시작 화면)
  |     로봇 눈 + 알림 배지
  |     [알림 아이콘 탭] → navigate("messages")
  |
  +-- "messages" (메시지 리스트)
  |     ScalingLazyColumn 리스트
  |     [아이템 탭] → navigate("detail/{id}")
  |     [좌 스와이프] → popBackStack() → robot_eye
  |
  +-- "detail/{id}" (메시지 상세)
        전체 메시지 표시
        [좌 스와이프] → popBackStack() → messages
```

### 2.2 Navigation 통합 코드 설계

```kotlin
// WatchAiboNavigation.kt (새 파일)

@Composable
fun WatchAiboNavigation(
    isAmbient: Boolean,
    isLowBitAmbient: Boolean,
    burnInProtectionRequired: Boolean
) {
    val navController = rememberSwipeDismissableNavController()
    val messageRepository = remember { MessageRepository() }

    SwipeDismissableNavHost(
        navController = navController,
        startDestination = NavRoute.ROBOT_EYE
    ) {
        composable(NavRoute.ROBOT_EYE) {
            RobotEyeScreen(
                isAmbient = isAmbient,
                isLowBitAmbient = isLowBitAmbient,
                burnInProtectionRequired = burnInProtectionRequired,
                unreadCount = messageRepository.unreadCount,
                onNotificationTap = {
                    navController.navigate(NavRoute.MESSAGES)
                }
            )
        }

        composable(NavRoute.MESSAGES) {
            MessageListScreen(
                messages = messageRepository.messages,
                onMessageTap = { messageId ->
                    navController.navigate(
                        NavRoute.messageDetail(messageId)
                    )
                }
            )
        }

        composable(
            route = NavRoute.MESSAGE_DETAIL,
            arguments = listOf(
                navArgument("id") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val messageId = backStackEntry.arguments?.getString("id") ?: return@composable
            MessageDetailScreen(
                messageId = messageId,
                messageRepository = messageRepository
            )
        }
    }
}

object NavRoute {
    const val ROBOT_EYE = "robot_eye"
    const val MESSAGES = "messages"
    const val MESSAGE_DETAIL = "detail/{id}"

    fun messageDetail(id: String) = "detail/$id"
}
```

### 2.3 스와이프 동작 매트릭스

```
+------------------+------------------+------------------+
|    화면          |   좌 스와이프    |   우 스와이프    |
+------------------+------------------+------------------+
| 로봇 눈         | (없음/시스템)    | (없음/시스템)    |
| 메시지 리스트    | → 로봇 눈       | (없음)           |
| 메시지 상세      | → 메시지 리스트  | (없음)           |
+------------------+------------------+------------------+
| * SwipeDismissableNavHost가 자동 처리                   |
+--------------------------------------------------------+
```

### 2.4 TouchHandler와 Navigation의 공존 문제

**문제**: 현재 TouchHandler는 전체 화면 터치를 가로챈다. 알림 아이콘 영역의 탭은 Navigation으로, 나머지는 기존 눈 반응으로 분기해야 한다.

**해결 방안**: 히트 테스트 기반 터치 분기

```
사용자 터치 (x, y)
   |
   v
isPointOnNotificationBadge(x, y)?
   |
   +-- YES → onNotificationTap() → navController.navigate("messages")
   |
   +-- NO  → 기존 TouchHandler 로직 (시선/감정 반응)
```

```kotlin
// TouchHandler 확장
class TouchHandler(
    internal val listener: TouchEventListener,
    internal val isPointOnEye: ((Float, Float) -> Boolean)? = null,
    // 새 추가: 알림 배지 영역 히트 테스트
    internal val isPointOnNotificationBadge: ((Float, Float) -> Boolean)? = null,
    // 새 추가: 알림 배지 탭 콜백
    internal val onNotificationBadgeTap: (() -> Unit)? = null
)
```

---

## 3. 알림 배지 UI 설계

### 3.1 와이어프레임 (원형 화면 466x466)

```
              원형 디스플레이 (466x466)
         ╭────────────────────────╮
       ╱    [3]                    ╲
     ╱       알림 배지               ╲
    │        위치 영역                │
    │                                │
    │   ┌──────┐    ┌──────┐        │
    │   │ 왼눈 │    │ 오눈 │        │
    │   │      │    │      │        │
    │   └──────┘    └──────┘        │
    │                                │
     ╲                              ╱
       ╲                          ╱
         ╰────────────────────────╯

  알림 배지 위치 옵션:

  옵션 A: 우측 상단                 옵션 B: 좌측 상단
  ╭───────────╮                     ╭───────────╮
  │        🔔3│                     │🔔3        │
  │  ◼  ◼    │                     │    ◼  ◼  │
  ╰───────────╯                     ╰───────────╯

  옵션 C: 상단 중앙 (권장)
  ╭───────────╮
  │   🔔 3    │
  │  ◼   ◼   │
  ╰───────────╯
```

**권장: 옵션 C (상단 중앙)** - 원형 화면에서 가장 자연스럽고, 눈과의 거리가 적절하다.

### 3.2 배지 레이아웃 상세

```
  상단 중앙 알림 배지 상세:
  
  ┌─────────────────────────┐
  │         padding: 8dp     │
  │    ╭───────────────╮     │
  │    │  🔔  │   3    │     │  ← 24dp 높이
  │    │ icon │ count  │     │
  │    ╰───────────────╯     │
  │         12dp x 30dp      │
  └─────────────────────────┘
  
  - 아이콘: 16x16dp Material Icons bell
  - 카운터: 12sp, Bold, 눈 글로우 색상
  - 배경: Color.Black.copy(alpha=0.5f) + 둥근 모서리
  - 최대 표시: "99+" (3자리 이상일 때)
  - 알림 0개: 배지 완전 숨김
```

### 3.3 Compose 레이어 구조

```kotlin
// RobotEyeScreen UI 렌더링 (수정 후)
Box(
    modifier = Modifier.fillMaxSize()
        .background(Color.Black)
        // ... 기존 modifier
) {
    // Layer 1: 로봇 눈 (기존)
    if (!isScreenSleeping) {
        if (isAmbient) {
            AmbientEyeRenderer(eyeState, burnInOffset, isLowBitAmbient)
        } else {
            EyeRenderer(eyeState, onEyeBoundsCalculated = { ... })
            // 음악 비주얼라이저
            if (musicModeController.transitionProgress > 0f) {
                MusicVisualizerRenderer(...)
            }
        }
    }

    // Layer 2: 알림 배지 오버레이 (새로 추가)
    if (!isAmbient && !isScreenSleeping && unreadCount > 0) {
        NotificationBadge(
            count = unreadCount,
            glowColor = eyeState.glowColor,
            onTap = onNotificationTap,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 24.dp),
            onBoundsCalculated = { rect ->
                notificationBadgeBounds = rect
            }
        )
    }
}
```

### 3.4 배지 애니메이션

```kotlin
@Composable
fun NotificationBadge(
    count: Int,
    glowColor: Color,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    onBoundsCalculated: ((Rect) -> Unit)? = null
) {
    // 새 메시지 도착 시 바운스 애니메이션
    val bounceScale = remember { Animatable(1f) }
    var previousCount by remember { mutableIntStateOf(count) }

    LaunchedEffect(count) {
        if (count > previousCount) {
            // 카운터 증가 시 바운스
            bounceScale.animateTo(1.3f, tween(150))
            bounceScale.animateTo(1.0f, tween(200))
        }
        previousCount = count
    }

    // 글로우 펄스 (3초 주기)
    val glowAlpha by rememberInfiniteTransition().animateFloat(
        initialValue = 0.4f,
        targetValue = 0.8f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500),
            repeatMode = RepeatMode.Reverse
        )
    )

    Box(
        modifier = modifier
            .scale(bounceScale.value)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(onClick = onTap)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .onGloballyPositioned { coords ->
                onBoundsCalculated?.invoke(
                    coords.boundsInWindow().toComposeRect()
                )
            }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // 알림 아이콘 (글로우 효과)
            Icon(
                imageVector = Icons.Filled.Notifications,
                contentDescription = "알림",
                tint = glowColor.copy(alpha = glowAlpha),
                modifier = Modifier.size(16.dp)
            )
            // 카운터
            Text(
                text = if (count > 99) "99+" else count.toString(),
                color = glowColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
```

---

## 4. 메시지 리스트 화면 설계

### 4.1 와이어프레임

```
         ╭────────────────────────╮
       ╱       메시지 리스트        ╲
     ╱         (Messages)           ╲
    │  ╭──────────────────────╮    │
    │  │ 😊 안녕하세요! 오늘...│    │  ← 아이템 1 (읽음)
    │  │       2분 전          │    │
    │  ╰──────────────────────╯    │
    │  ╭──────────────────────╮    │
    │  │ 😢 배터리가 부족해...  │    │  ← 아이템 2 (안읽음, 볼드)
    │  │       15분 전         │    │
    │  ╰──────────────────────╯    │
    │  ╭──────────────────────╮    │
    │  │ 😠 에이전트 오류 발...  │    │  ← 아이템 3
     ╲ │       1시간 전        │  ╱
       ╲╰──────────────────────╯╱
         ╰────────────────────────╯
    
    [위/아래 스와이프] → 스크롤
    [좌 스와이프]      → 로봇 눈 화면으로 복귀
    [아이템 탭]        → 메시지 상세보기
```

### 4.2 메시지 아이템 레이아웃 상세

```
  ╭────────────────────────────────╮
  │ ╭──╮                           │
  │ │😊│ 안녕하세요! 오늘 날씨가... │  ← 텍스트 1줄 말줄임
  │ ╰──╯                    2분 전 │  ← 시간 (우측 정렬)
  │     ───────────────────────── │  ← 구분선 (0.5dp)
  ╰────────────────────────────────╯
  
  - 감정 아이콘: 24x24dp, 좌측
  - 메시지 미리보기: 최대 1줄, ellipsis
  - 시간: 12sp, Gray, 우하단
  - 안읽음 메시지: 텍스트 Bold + 감정 아이콘 글로우
  - 높이: 48dp (Wear OS 터치 타겟 최소 크기)
```

### 4.3 ScalingLazyColumn 구현

```kotlin
@Composable
fun MessageListScreen(
    messages: List<AiboMessage>,
    onMessageTap: (String) -> Unit
) {
    val listState = rememberScalingLazyListState()

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = {
            PositionIndicator(scalingLazyListState = listState)
        }
    ) {
        if (messages.isEmpty()) {
            // 빈 상태 UI
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "메시지가 없습니다",
                    color = Color.Gray,
                    fontSize = 14.sp
                )
            }
        } else {
            ScalingLazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 28.dp,
                    bottom = 28.dp,
                    start = 8.dp,
                    end = 8.dp
                ),
                autoCentering = AutoCenteringParams(itemIndex = 0)
            ) {
                items(
                    items = messages,
                    key = { it.id }
                ) { message ->
                    MessageListItem(
                        message = message,
                        onTap = { onMessageTap(message.id) }
                    )
                }
            }
        }
    }
}

@Composable
fun MessageListItem(
    message: AiboMessage,
    onTap: () -> Unit
) {
    val emotionEmoji = getEmotionEmoji(message.emotion)
    val emotionColor = getEmotionColor(message.emotion)

    Card(
        onClick = onTap,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (!message.isRead)
                emotionColor.copy(alpha = 0.1f)
            else Color.DarkGray.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 감정 아이콘
            Text(
                text = emotionEmoji,
                fontSize = 18.sp,
                modifier = Modifier.padding(end = 8.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                // 메시지 미리보기
                Text(
                    text = message.text,
                    color = if (!message.isRead) Color.White else Color.LightGray,
                    fontSize = 13.sp,
                    fontWeight = if (!message.isRead) FontWeight.Bold
                                else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // 시간
                Text(
                    text = formatRelativeTime(message.timestamp),
                    color = Color.Gray,
                    fontSize = 11.sp
                )
            }
        }
    }
}
```

### 4.4 메시지 데이터 저장 전략

| 옵션 | 장점 | 단점 | 적합도 |
|------|------|------|--------|
| **인메모리 리스트** | 구현 간단, 빠름 | 앱 재시작 시 소실 | 낮음 |
| **SharedPreferences + JSON** | 간단, 의존성 없음 | 대량 데이터 비효율, 스레드 안전X | 중간 |
| **Room DB** | 스레드 안전, 쿼리, 마이그레이션 | 의존성 추가, 셋업 비용 | 높음 |

**권장: SharedPreferences + JSON (Phase 1) -> Room DB (Phase 2)**

이유:
- 워치는 메시지 수가 적음 (최대 50개 제한)
- Phase 1에서는 빠른 구현이 우선
- 추후 Room 마이그레이션 경로를 열어둠

```kotlin
// 최대 메시지 수 제한 (워치 메모리 고려)
private const val MAX_MESSAGE_COUNT = 50

// 오래된 메시지 자동 삭제 (7일)
private const val MESSAGE_TTL_MS = 7 * 24 * 60 * 60 * 1000L
```

---

## 5. 메시지 상세보기 화면 설계

### 5.1 와이어프레임

```
         ╭────────────────────────╮
       ╱       메시지 상세          ╲
     ╱                              ╲
    │         😊 행복                │  ← 감정 아이콘 + 이름 (중앙)
    │    ──────────────────────     │  ← 구분선
    │                               │
    │  안녕하세요! 오늘 날씨가      │  ← 메시지 본문
    │  정말 좋네요. 산책을 가면     │     (스크롤 가능)
    │  기분이 더 좋아질 것          │
    │  같아요.                      │
    │                               │
     ╲    2026-04-07 14:30         ╱  ← 타임스탬프
       ╲                          ╱
         ╰────────────────────────╯
    
    [좌 스와이프] → 메시지 리스트로 복귀
    [위/아래 스와이프] → 긴 메시지 스크롤
```

### 5.2 상세보기 구현

```kotlin
@Composable
fun MessageDetailScreen(
    messageId: String,
    messageRepository: MessageRepository
) {
    val message = messageRepository.getMessageById(messageId)

    // 화면 진입 시 읽음 처리
    LaunchedEffect(messageId) {
        messageRepository.markAsRead(messageId)
    }

    if (message == null) {
        // 메시지를 찾을 수 없는 경우
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text("메시지를 찾을 수 없습니다", color = Color.Gray)
        }
        return
    }

    val emotionColor = getEmotionColor(message.emotion)
    val emotionEmoji = getEmotionEmoji(message.emotion)
    val emotionName = getEmotionDisplayName(message.emotion)
    val listState = rememberScalingLazyListState()

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = {
            PositionIndicator(scalingLazyListState = listState)
        }
    ) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = 32.dp,
                bottom = 32.dp,
                start = 16.dp,
                end = 16.dp
            ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 감정 헤더
            item {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    Text(
                        text = emotionEmoji,
                        fontSize = 32.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = emotionName,
                        color = emotionColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // 구분선
            item {
                Divider(
                    color = emotionColor.copy(alpha = 0.3f),
                    thickness = 1.dp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            // 메시지 본문
            item {
                Text(
                    text = message.text,
                    color = Color.White,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 타임스탬프
            item {
                Text(
                    text = formatTimestamp(message.timestamp),
                    color = Color.Gray,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
        }
    }
}
```

---

## 6. 메시지 데이터 모델 설계

### 6.1 데이터 클래스

```kotlin
// model/AiboMessage.kt

/**
 * AIBO 메시지 데이터 모델.
 * 폰(NPU Agent)에서 전송된 대화 메시지를 나타낸다.
 *
 * @property id 고유 식별자 (UUID)
 * @property text 메시지 본문
 * @property emotion 메시지와 연관된 감정 (Emotion enum name)
 * @property timestamp 메시지 수신 시각 (epoch millis)
 * @property isRead 읽음 여부
 * @property source 메시지 출처 ("agent" = AI 에이전트, "user" = 사용자 입력)
 */
data class AiboMessage(
    val id: String = java.util.UUID.randomUUID().toString(),
    val text: String,
    val emotion: String = "NEUTRAL",
    val timestamp: Long = System.currentTimeMillis(),
    val isRead: Boolean = false,
    val source: String = "agent"
)
```

### 6.2 감정-이모지 매핑

```kotlin
// util/EmotionDisplayUtils.kt

fun getEmotionEmoji(emotion: String): String = when (emotion.uppercase()) {
    "HAPPY"     -> "\uD83D\uDE0A"  // 😊
    "SAD"       -> "\uD83D\uDE22"  // 😢
    "ANGRY"     -> "\uD83D\uDE20"  // 😠
    "SURPRISED" -> "\uD83D\uDE32"  // 😲
    "LOVE"      -> "\uD83D\uDE0D"  // 😍
    "SLEEPY"    -> "\uD83D\uDE34"  // 😴
    "CURIOUS"   -> "\uD83E\uDD14"  // 🤔
    "DIZZY"     -> "\uD83D\uDE35"  // 😵
    "DEAD"      -> "\uD83D\uDC80"  // 💀
    "STAR"      -> "\uD83C\uDF1F"  // 🌟
    "GROOVE"    -> "\uD83C\uDFB6"  // 🎶
    else        -> "\uD83D\uDE10"  // 😐 (NEUTRAL)
}

fun getEmotionColor(emotion: String): Color = when (emotion.uppercase()) {
    "HAPPY"     -> Color(0xFF00FF88)  // 초록
    "SAD"       -> Color(0xFF4488FF)  // 파랑
    "ANGRY"     -> Color(0xFFFF4444)  // 빨강
    "SURPRISED" -> Color(0xFFFFAA00)  // 주황
    "LOVE"      -> Color(0xFFFF66AA)  // 분홍
    "SLEEPY"    -> Color(0xFF8866FF)  // 보라
    "CURIOUS"   -> Color(0xFF00CCFF)  // 시안
    "DIZZY"     -> Color(0xFFFF8800)  // 오렌지
    "DEAD"      -> Color(0xFF666666)  // 회색
    "STAR"      -> Color(0xFFFFDD00)  // 금색
    "GROOVE"    -> Color(0xFF00FFCC)  // 민트
    else        -> Color(0xFF88CCFF)  // 연파랑 (NEUTRAL)
}

fun getEmotionDisplayName(emotion: String): String = when (emotion.uppercase()) {
    "HAPPY"     -> "행복"
    "SAD"       -> "슬픔"
    "ANGRY"     -> "화남"
    "SURPRISED" -> "놀람"
    "LOVE"      -> "사랑"
    "SLEEPY"    -> "졸림"
    "CURIOUS"   -> "호기심"
    "DIZZY"     -> "어지러움"
    "DEAD"      -> "방전"
    "STAR"      -> "반짝임"
    "GROOVE"    -> "리듬"
    else        -> "기본"
}
```

### 6.3 메시지 저장소 (Repository)

```kotlin
// data/MessageRepository.kt

/**
 * AIBO 메시지 저장소.
 * SharedPreferences 기반으로 메시지를 FIFO 방식으로 저장/관리한다.
 *
 * Thread-safe: 모든 쓰기 작업은 synchronized 블록 내에서 수행.
 * 메모리 제한: 최대 MAX_MESSAGE_COUNT(50)개까지 유지, 초과 시 오래된 것부터 삭제.
 */
class MessageRepository(private val context: Context) {

    companion object {
        private const val PREF_NAME = "aibo_messages"
        private const val KEY_MESSAGES = "messages_json"
        private const val MAX_MESSAGE_COUNT = 50
        private const val MESSAGE_TTL_MS = 7L * 24 * 60 * 60 * 1000  // 7일
    }

    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val _messages = mutableStateListOf<AiboMessage>()
    private val _unreadCount = mutableIntStateOf(0)

    /** 전체 메시지 리스트 (최신 우선 정렬) */
    val messages: List<AiboMessage> get() = _messages

    /** 읽지 않은 메시지 수 */
    val unreadCount: Int get() = _unreadCount.intValue

    init {
        loadFromPrefs()
        updateUnreadCount()
    }

    /** 새 메시지 추가 */
    @Synchronized
    fun addMessage(message: AiboMessage) {
        _messages.add(0, message)  // 최신 우선

        // 최대 개수 초과 시 오래된 것 삭제
        while (_messages.size > MAX_MESSAGE_COUNT) {
            _messages.removeAt(_messages.lastIndex)
        }

        // TTL 만료 메시지 삭제
        val cutoff = System.currentTimeMillis() - MESSAGE_TTL_MS
        _messages.removeAll { it.timestamp < cutoff }

        updateUnreadCount()
        saveToPrefs()
    }

    /** 메시지 읽음 처리 */
    @Synchronized
    fun markAsRead(id: String) {
        val index = _messages.indexOfFirst { it.id == id }
        if (index >= 0 && !_messages[index].isRead) {
            _messages[index] = _messages[index].copy(isRead = true)
            updateUnreadCount()
            saveToPrefs()
        }
    }

    /** ID로 메시지 조회 */
    fun getMessageById(id: String): AiboMessage? =
        _messages.firstOrNull { it.id == id }

    /** 모든 메시지 읽음 처리 */
    @Synchronized
    fun markAllAsRead() {
        var changed = false
        for (i in _messages.indices) {
            if (!_messages[i].isRead) {
                _messages[i] = _messages[i].copy(isRead = true)
                changed = true
            }
        }
        if (changed) {
            updateUnreadCount()
            saveToPrefs()
        }
    }

    private fun updateUnreadCount() {
        _unreadCount.intValue = _messages.count { !it.isRead }
    }

    private fun saveToPrefs() {
        val jsonArray = org.json.JSONArray()
        for (msg in _messages) {
            jsonArray.put(org.json.JSONObject().apply {
                put("id", msg.id)
                put("text", msg.text)
                put("emotion", msg.emotion)
                put("timestamp", msg.timestamp)
                put("is_read", msg.isRead)
                put("source", msg.source)
            })
        }
        prefs.edit().putString(KEY_MESSAGES, jsonArray.toString()).apply()
    }

    private fun loadFromPrefs() {
        val json = prefs.getString(KEY_MESSAGES, null) ?: return
        try {
            val jsonArray = org.json.JSONArray(json)
            _messages.clear()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                _messages.add(AiboMessage(
                    id = obj.getString("id"),
                    text = obj.getString("text"),
                    emotion = obj.optString("emotion", "NEUTRAL"),
                    timestamp = obj.getLong("timestamp"),
                    isRead = obj.optBoolean("is_read", false),
                    source = obj.optString("source", "agent")
                ))
            }
        } catch (e: Exception) {
            WatchAiboLogger.e("MessageRepo", "메시지 로드 실패", e)
        }
    }
}
```

---

## 7. 프로토콜 확장 분석

### 7.1 현재 AiboProtocol 경로 분석

```kotlin
// 현재 존재하는 경로 (AiboProtocol.kt)
PATH_EMOTION     = "/aibo/emotion"      // 감정 명령
PATH_GAZE        = "/aibo/gaze"         // 시선 명령
PATH_EFFECT      = "/aibo/effect"       // 효과 명령
PATH_VIBRATE     = "/aibo/vibrate"      // 진동 명령
PATH_CONFIG      = "/aibo/config"       // 설정 명령
PATH_SENSOR      = "/aibo/sensor"       // 센서 데이터 (워치→폰)
PATH_INTERACTION = "/aibo/interaction"  // 인터랙션 이벤트 (워치→폰)
PATH_STATUS      = "/aibo/status"       // 상태 동기화
```

**메시지/채팅용 경로가 없다.** 새 경로를 추가해야 한다.

### 7.2 새 프로토콜 경로 설계

```kotlin
// AiboProtocol.kt에 추가할 내용

// ── 메시지/채팅 경로 ──
const val PATH_CHAT = "/aibo/chat"            // 폰→워치: 대화 메시지
const val PATH_CHAT_READ = "/aibo/chat/read"  // 워치→폰: 읽음 확인
```

### 7.3 새 데이터 클래스

```kotlin
// AiboProtocol.kt에 추가

/**
 * 채팅 메시지 (폰 → 워치).
 * NPU Agent가 생성한 응답 또는 사용자 메시지를 워치로 전달.
 */
data class ChatMessage(
    val id: String,
    val text: String,
    val emotion: String = "NEUTRAL",
    val timestamp: Long = System.currentTimeMillis(),
    val source: String = "agent"  // "agent" or "user"
)

/**
 * 읽음 확인 (워치 → 폰).
 */
data class ChatReadReceipt(
    val messageId: String,
    val readAt: Long = System.currentTimeMillis()
)
```

### 7.4 직렬화/역직렬화

```kotlin
// 직렬화
fun ChatMessage.toBytes(): ByteArray = JSONObject().apply {
    put("id", id)
    put("text", text)
    put("emotion", emotion)
    put("timestamp", timestamp)
    put("source", source)
}.toString().toByteArray(Charsets.UTF_8)

fun ChatReadReceipt.toBytes(): ByteArray = JSONObject().apply {
    put("message_id", messageId)
    put("read_at", readAt)
}.toString().toByteArray(Charsets.UTF_8)

// 역직렬화
fun parseChatMessage(data: ByteArray): ChatMessage? = runCatching {
    val json = JSONObject(String(data, Charsets.UTF_8))
    ChatMessage(
        id = json.getString("id"),
        text = json.getString("text"),
        emotion = json.optString("emotion", "NEUTRAL"),
        timestamp = json.optLong("timestamp", System.currentTimeMillis()),
        source = json.optString("source", "agent")
    )
}.getOrNull()

fun parseChatReadReceipt(data: ByteArray): ChatReadReceipt? = runCatching {
    val json = JSONObject(String(data, Charsets.UTF_8))
    ChatReadReceipt(
        messageId = json.getString("message_id"),
        readAt = json.optLong("read_at", System.currentTimeMillis())
    )
}.getOrNull()
```

### 7.5 PhoneCommandReceiver 확장

```kotlin
// PhoneCommandReceiver.kt 수정

class PhoneCommandReceiver : WearableListenerService() {

    companion object {
        // ... 기존 companion 내용 ...

        /** 메시지 저장소 참조 (RobotEyeScreen에서 주입) */
        var messageRepository: MessageRepository? = null
    }

    override fun onMessageReceived(event: MessageEvent) {
        val path = event.path
        val data = event.data

        when (path) {
            // ... 기존 경로들 ...
            AiboProtocol.PATH_CHAT -> handleChatMessage(data)  // 새 추가
            else -> Log.w(TAG, "알 수 없는 메시지 경로: $path")
        }
    }

    /**
     * PATH_CHAT 메시지를 파싱하여 MessageRepository에 추가한다.
     * 동시에 해당 감정을 EmotionEngine에 설정하여 로봇 눈이 반응하게 한다.
     */
    private fun handleChatMessage(data: ByteArray?) {
        if (data == null || data.isEmpty()) {
            Log.w(TAG, "채팅 메시지 데이터 없음")
            return
        }

        val chatMsg = AiboProtocol.parseChatMessage(data)
        if (chatMsg == null) {
            Log.e(TAG, "채팅 메시지 파싱 실패")
            return
        }

        Log.i(TAG, "채팅 메시지 수신: id=${chatMsg.id}, " +
                "emotion=${chatMsg.emotion}, text=${chatMsg.text.take(30)}...")

        // 1) 메시지 저장
        val repo = messageRepository
        if (repo != null) {
            repo.addMessage(
                AiboMessage(
                    id = chatMsg.id,
                    text = chatMsg.text,
                    emotion = chatMsg.emotion,
                    timestamp = chatMsg.timestamp,
                    source = chatMsg.source
                )
            )
            Log.i(TAG, "메시지 저장 완료 (총 ${repo.messages.size}개, " +
                    "안읽음 ${repo.unreadCount}개)")
        } else {
            Log.w(TAG, "MessageRepository 미주입 - 메시지 저장 실패")
        }

        // 2) 감정 반응 (메시지에 포함된 감정으로 로봇 눈 변경)
        val emotion = try {
            Emotion.valueOf(chatMsg.emotion)
        } catch (e: IllegalArgumentException) {
            null
        }

        if (emotion != null) {
            emotionEngine?.setEmotion(
                emotion = emotion,
                trigger = "채팅 메시지: ${chatMsg.text.take(20)}",
                priority = EmotionEngine.EmotionPriority.BEHAVIOR
            )
        }
    }
}
```

---

## 8. RobotEyeScreen 리팩토링 방안

### 8.1 현재 문제점

```
RobotEyeScreen.kt (664줄)
  = 컨트롤러 초기화 (30줄)
  + 상태 변수 (20줄)
  + 터치 리스너 (60줄)
  + 센서 리스너 (80줄)
  + 핸들러 (10줄)
  + 라이프사이클 (40줄)
  + 프레임 루프 (250줄) ← 핵심 병목
  + UI 렌더링 (40줄)
  + 유틸리티 (25줄)
```

### 8.2 분리 계획

```
[ 리팩토링 후 파일 구조 ]

ui/
  ├── WatchAiboNavigation.kt     (새)  ~80줄  - Navigation Host
  ├── RobotEyeScreen.kt          (수정) ~200줄 - UI 렌더링 + 배지 오버레이
  ├── RobotEyeFrameLoop.kt       (새)  ~280줄 - 프레임 루프 로직
  ├── RobotEyeInputCallbacks.kt  (새)  ~150줄 - 터치/센서 리스너
  ├── NotificationBadge.kt       (새)  ~100줄 - 알림 배지 컴포넌트
  ├── MessageListScreen.kt       (새)  ~150줄 - 메시지 리스트
  ├── MessageDetailScreen.kt     (새)  ~120줄 - 메시지 상세
  └── MessageListItem.kt         (새)  ~80줄  - 리스트 아이템

data/
  └── MessageRepository.kt       (새)  ~150줄 - 메시지 저장소

model/
  └── AiboMessage.kt             (새)  ~30줄  - 메시지 데이터 클래스

util/
  └── EmotionDisplayUtils.kt     (새)  ~60줄  - 감정 이모지/색상/이름 매핑
```

### 8.3 RobotEyeScreen 분리 상세

**Phase 1: 프레임 루프 추출**

```kotlin
// ui/RobotEyeFrameLoop.kt

/**
 * 로봇 눈의 메인 프레임 루프 상태 홀더.
 * RobotEyeScreen에서 매 프레임 호출하는 12단계 업데이트 파이프라인을 캡슐화.
 */
class RobotEyeFrameLoop(
    val blinkController: BlinkController,
    val gazeCompositor: GazeCompositor,
    val emotionEngine: EmotionEngine,
    val behaviorController: BehaviorController,
    val powerProfileManager: PowerProfileManager,
    val frameRateController: FrameRateController,
    val idleLifeController: IdleLifeController,
    val musicModeController: MusicModeController,
    val sensorHandler: SensorHandler
) {
    /**
     * 단일 프레임 업데이트.
     * 현재 RobotEyeScreen.kt의 LaunchedEffect(Unit) 내부 로직을
     * 이 함수로 추출.
     *
     * @return 새로운 EyeState (이전과 동일하면 null)
     */
    fun updateFrame(
        currentTimeMs: Long,
        deltaTimeMs: Long,
        isScreenSleeping: Boolean,
        isDizzyActive: Boolean,
        // ... 기타 외부 상태
    ): FrameResult { ... }
}

data class FrameResult(
    val eyeState: EyeState?,
    val frameDelayMs: Long,
    val isDizzyActive: Boolean,
    val isPseudoAmbient: Boolean
)
```

**Phase 2: 입력 콜백 추출**

```kotlin
// ui/RobotEyeInputCallbacks.kt

/**
 * RobotEyeScreen의 터치/센서 이벤트 리스너를 생성하는 팩토리.
 */
fun createTouchEventListener(
    gazeCompositor: GazeCompositor,
    emotionEngine: EmotionEngine,
    blinkController: BlinkController,
    watchDataSender: WatchDataSender,
    onSpecialEffect: (SpecialEffect) -> Unit,
    onDizzyStart: () -> Unit,
    onInteraction: () -> Unit
): TouchEventListener { ... }

fun createSensorEventListener(
    gazeCompositor: GazeCompositor,
    emotionEngine: EmotionEngine,
    blinkController: BlinkController,
    behaviorController: BehaviorController,
    idleLifeController: IdleLifeController,
    watchDataSender: WatchDataSender,
    onBatteryChange: (Int) -> Unit,
    onChargingChange: (Boolean) -> Unit,
    onWearingChange: (Boolean) -> Unit,
    onStepDetected: () -> Unit,
    onInteraction: () -> Unit
): SensorEventListener { ... }
```

**Phase 3: Navigation 통합**

```kotlin
// ui/WatchAiboNavigation.kt

@Composable
fun WatchAiboNavigation(
    isAmbient: Boolean,
    isLowBitAmbient: Boolean,
    burnInProtectionRequired: Boolean
) {
    val context = LocalContext.current
    val navController = rememberSwipeDismissableNavController()
    val messageRepository = remember { MessageRepository(context) }

    // PhoneCommandReceiver에 저장소 주입
    DisposableEffect(messageRepository) {
        PhoneCommandReceiver.messageRepository = messageRepository
        onDispose {
            PhoneCommandReceiver.messageRepository = null
        }
    }

    SwipeDismissableNavHost(
        navController = navController,
        startDestination = NavRoute.ROBOT_EYE
    ) {
        composable(NavRoute.ROBOT_EYE) {
            RobotEyeScreen(
                isAmbient = isAmbient,
                isLowBitAmbient = isLowBitAmbient,
                burnInProtectionRequired = burnInProtectionRequired,
                unreadCount = messageRepository.unreadCount,
                onNotificationTap = {
                    navController.navigate(NavRoute.MESSAGES)
                }
            )
        }

        composable(NavRoute.MESSAGES) {
            MessageListScreen(
                messages = messageRepository.messages,
                onMessageTap = { id ->
                    navController.navigate(NavRoute.messageDetail(id))
                }
            )
        }

        composable(
            route = NavRoute.MESSAGE_DETAIL,
            arguments = listOf(
                navArgument("id") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val id = backStackEntry.arguments?.getString("id")
                ?: return@composable
            MessageDetailScreen(
                messageId = id,
                messageRepository = messageRepository
            )
        }
    }
}
```

**Phase 4: MainActivity 수정**

```kotlin
// MainActivity.kt (수정 후)
setContent {
    WatchAiboNavigation(
        isAmbient = isAmbient.value,
        isLowBitAmbient = isLowBitAmbient.value,
        burnInProtectionRequired = burnInProtectionRequired.value
    )
}
```

### 8.4 TouchHandler와 Navigation 공존 설계

알림 배지 영역과 눈 영역의 터치를 구분하는 핵심 설계:

```
┌─────────────────────────┐
│ Compose Event Dispatch  │
│ (위→아래 순서)          │
│                         │
│ [Layer 1] NotificationBadge ← clickable() → navController
│   ↓ (이벤트 소비되지 않으면)
│ [Layer 2] Box + watchAiboTouchInput ← pointerInput → TouchHandler
│                         │
└─────────────────────────┘
```

Compose의 이벤트 전파 특성상, `NotificationBadge`가 `Box` 위에 배치되므로:
- 알림 배지 영역 탭 → `NotificationBadge.clickable()`이 이벤트 소비 → Navigation
- 알림 배지 밖 탭 → 이벤트가 아래 `Box`로 전파 → `TouchHandler` → 감정/시선 반응

```kotlin
// 실제 레이아웃 구조
Box(modifier = Modifier.fillMaxSize()) {
    // 바닥 레이어: 로봇 눈 + 터치 핸들러
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .watchAiboCrownInput { ... }
            .focusable()
            .watchAiboTouchInput(touchHandler)
    ) {
        // EyeRenderer, AmbientEyeRenderer, MusicVisualizerRenderer
    }

    // 위 레이어: 알림 배지 (터치 이벤트 우선 소비)
    if (showBadge) {
        NotificationBadge(
            count = unreadCount,
            glowColor = eyeState.glowColor,
            onTap = onNotificationTap,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
        )
    }
}
```

---

## 9. 구현 영향 분석

### 9.1 새로 생성할 파일 목록

| # | 파일 경로 | 설명 | 예상 줄 수 |
|---|----------|------|-----------|
| 1 | `ui/WatchAiboNavigation.kt` | Navigation 호스트 | ~80 |
| 2 | `ui/NotificationBadge.kt` | 알림 배지 Composable | ~100 |
| 3 | `ui/MessageListScreen.kt` | 메시지 리스트 화면 | ~150 |
| 4 | `ui/MessageListItem.kt` | 리스트 아이템 Composable | ~80 |
| 5 | `ui/MessageDetailScreen.kt` | 메시지 상세 화면 | ~120 |
| 6 | `ui/RobotEyeFrameLoop.kt` | 프레임 루프 추출 | ~280 |
| 7 | `ui/RobotEyeInputCallbacks.kt` | 입력 콜백 추출 | ~150 |
| 8 | `data/MessageRepository.kt` | 메시지 저장소 | ~150 |
| 9 | `model/AiboMessage.kt` | 메시지 데이터 클래스 | ~30 |
| 10 | `util/EmotionDisplayUtils.kt` | 감정 표시 유틸 | ~60 |
| | | **합계** | **~1,200** |

### 9.2 수정할 파일 목록과 변경 규모

| # | 파일 | 변경 내용 | 규모 |
|---|------|----------|------|
| 1 | `ui/RobotEyeScreen.kt` | 프레임 루프/입력 콜백 추출, 배지 오버레이 추가, 시그니처에 `unreadCount`/`onNotificationTap` 추가 | **대규모** (664줄 → ~200줄) |
| 2 | `MainActivity.kt` | `RobotEyeScreen()` → `WatchAiboNavigation()` 호출로 변경 | **소규모** (1줄 변경) |
| 3 | `wearable/AiboProtocol.kt` | `PATH_CHAT`, `ChatMessage`, `ChatReadReceipt` 추가 | **중규모** (~40줄 추가) |
| 4 | `wearable/PhoneCommandReceiver.kt` | `PATH_CHAT` 핸들러, `messageRepository` companion 추가 | **중규모** (~50줄 추가) |
| 5 | `input/TouchHandler.kt` | 알림 배지 히트 테스트 지원 (선택적) | **소규모** (~10줄) |
| 6 | `AndroidManifest.xml` | `/aibo/chat` pathPrefix 추가 (기존 `/aibo`로 이미 커버됨 - 변경 불필요) | **변경 없음** |
| 7 | `build.gradle.kts` | 의존성 추가 불필요 (Navigation 이미 포함) | **변경 없음** |

### 9.3 의존성 분석

```
현재 build.gradle.kts에 이미 포함된 의존성:
  - androidx.wear.compose:compose-navigation:1.4.1  ← SwipeDismissableNavHost
  - androidx.wear.compose:compose-foundation:1.4.1  ← ScalingLazyColumn
  - androidx.wear.compose:compose-material3:1.0.0-alpha27  ← Card, Scaffold 등

추가 필요한 의존성: 없음
  - Navigation, ScalingLazyColumn 등 모두 기존 의존성으로 커버됨
  - Material Icons는 compose-material3에 포함
```

### 9.4 구현 우선순위 로드맵

```
Phase 1: 기반 구축 (필수 선행)
  1.1 AiboMessage 데이터 모델 생성
  1.2 MessageRepository 구현
  1.3 AiboProtocol에 PATH_CHAT 추가
  1.4 PhoneCommandReceiver에 채팅 핸들러 추가

Phase 2: Navigation 도입
  2.1 WatchAiboNavigation.kt 생성
  2.2 MainActivity.kt에서 Navigation 호출
  2.3 RobotEyeScreen 시그니처 확장 (unreadCount, onNotificationTap)

Phase 3: 알림 배지 UI
  3.1 NotificationBadge.kt 구현
  3.2 RobotEyeScreen에 배지 오버레이 통합
  3.3 배지 애니메이션 (바운스, 글로우 펄스)

Phase 4: 메시지 화면들
  4.1 MessageListScreen.kt 구현
  4.2 MessageListItem.kt 구현
  4.3 MessageDetailScreen.kt 구현
  4.4 EmotionDisplayUtils.kt 구현

Phase 5: RobotEyeScreen 리팩토링 (독립 수행 가능)
  5.1 RobotEyeFrameLoop.kt 추출
  5.2 RobotEyeInputCallbacks.kt 추출
  5.3 RobotEyeScreen.kt 경량화

Phase 6: 통합 테스트
  6.1 Navigation 흐름 테스트 (로봇눈 → 리스트 → 상세 → 리스트 → 로봇눈)
  6.2 메시지 수신/저장 테스트
  6.3 배지 카운터 업데이트 테스트
  6.4 스와이프 백 동작 테스트
  6.5 Ambient 모드에서 배지 숨김 테스트
```

### 9.5 리스크 및 주의사항

| 리스크 | 영향 | 완화 방안 |
|--------|------|----------|
| SwipeDismissableNavHost와 기존 touchHandler 충돌 | 스와이프 제스처 오인식 | Compose 레이어 분리로 이벤트 소비 순서 보장 |
| 메시지 화면에서 프레임 루프 일시정지 필요 | 메시지 화면에서도 FPS 소비 | Navigation backStack 관찰하여 비활성 시 프레임 루프 throttle |
| SharedPreferences JSON 파싱 성능 | 50개 메시지 직렬화/역직렬화 | 비동기 I/O + 메모리 캐시 (이미 mutableStateList로 캐싱) |
| WatchFace 모드에서 알림 표시 불가 | 워치페이스 모드 사용자는 알림 못 봄 | Activity 모드 전환 유도 or Complication으로 알림 카운트만 표시 |
| Ambient 모드 전환 시 Navigation 상태 | 메시지 화면에서 Ambient 진입 시 | Ambient 진입 시 자동으로 RobotEye 화면으로 popBackStack |

### 9.6 전체 데이터 흐름도

```
폰 (NPU Agent)
   │
   │  Wearable MessageClient
   │  PATH_CHAT: {"id":"...", "text":"...", "emotion":"HAPPY", ...}
   │
   ▼
PhoneCommandReceiver.onMessageReceived()
   │
   ├── handleChatMessage()
   │      │
   │      ├── MessageRepository.addMessage()  ← 저장
   │      │      │
   │      │      └── _messages (mutableStateListOf)  ← Compose 자동 리컴포지션
   │      │             │
   │      │             ├── unreadCount 업데이트 → NotificationBadge 리컴포지션
   │      │             └── messages 리스트 업데이트 → MessageListScreen 리컴포지션
   │      │
   │      └── EmotionEngine.setEmotion()  ← 로봇 눈 반응
   │
   └── 기존 PATH_EMOTION, PATH_GAZE 등 (변경 없음)

워치 사용자
   │
   ├── 알림 배지 탭 → navController.navigate("messages")
   │      │
   │      └── MessageListScreen (ScalingLazyColumn)
   │             │
   │             └── 아이템 탭 → navController.navigate("detail/{id}")
   │                    │
   │                    └── MessageDetailScreen
   │                           │
   │                           └── markAsRead(id)
   │                                  │
   │                                  └── unreadCount 감소 → 배지 업데이트
   │
   └── 좌 스와이프 (어디서든) → popBackStack() → 최종: RobotEyeScreen
```

---

## 부록 A: 감정 Enum 전체 목록 (참조)

```
Emotion.NEUTRAL    → 기본 상태
Emotion.HAPPY      → 행복 (초록 글로우)
Emotion.ANGRY      → 화남 (빨강)
Emotion.SAD        → 슬픔 (파랑)
Emotion.SURPRISED  → 놀람 (주황)
Emotion.SLEEPY     → 졸림 (보라)
Emotion.CURIOUS    → 호기심 (시안)
Emotion.LOVE       → 사랑 (분홍)
Emotion.DIZZY      → 어지러움 (오렌지)
Emotion.DEAD       → 방전 (회색)
Emotion.STAR       → 반짝임 (금색)
Emotion.GROOVE     → 리듬 (민트)
```

## 부록 B: 관련 파일 경로 전체 목록

```
watch_aibo/app/src/main/java/com/watchaibo/
  ├── MainActivity.kt                      ← 수정 (Phase 2)
  ├── ui/
  │   ├── RobotEyeScreen.kt               ← 대규모 수정 (Phase 2, 3, 5)
  │   ├── WatchAiboNavigation.kt           ← 새 파일 (Phase 2)
  │   ├── NotificationBadge.kt             ← 새 파일 (Phase 3)
  │   ├── MessageListScreen.kt             ← 새 파일 (Phase 4)
  │   ├── MessageListItem.kt               ← 새 파일 (Phase 4)
  │   ├── MessageDetailScreen.kt           ← 새 파일 (Phase 4)
  │   ├── RobotEyeFrameLoop.kt            ← 새 파일 (Phase 5)
  │   └── RobotEyeInputCallbacks.kt       ← 새 파일 (Phase 5)
  ├── data/
  │   └── MessageRepository.kt             ← 새 파일 (Phase 1)
  ├── model/
  │   └── AiboMessage.kt                   ← 새 파일 (Phase 1)
  ├── util/
  │   └── EmotionDisplayUtils.kt           ← 새 파일 (Phase 4)
  ├── wearable/
  │   ├── AiboProtocol.kt                  ← 수정 (Phase 1)
  │   └── PhoneCommandReceiver.kt          ← 수정 (Phase 1)
  ├── renderer/
  │   ├── EyeRenderer.kt                   ← 변경 없음
  │   └── AmbientEyeRenderer.kt            ← 변경 없음
  ├── engine/
  │   ├── EmotionEngine.kt                 ← 변경 없음
  │   ├── GazeCompositor.kt                ← 변경 없음
  │   └── BlinkController.kt              ← 변경 없음
  └── input/
      └── TouchHandler.kt                  ← 소규모 수정 (선택적)
```
