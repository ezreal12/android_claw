package com.example.qwenagent.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 메인 채팅 화면 Composable.
 *
 * 구성:
 *   1. 상단: 앱 제목 + 모델 상태 표시
 *   2. 중앙: 채팅 메시지 목록 (LazyColumn)
 *   3. 하단: 스텝 진행 바 + 텍스트 입력 + 전송 버튼
 */
@Composable
fun ChatScreen(viewModel: MainViewModel) {
    val messages by viewModel.messages.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isProcessing by viewModel.isProcessing.collectAsState()
    val currentStep by viewModel.currentStep.collectAsState()
    val modelLoaded by viewModel.modelLoaded.collectAsState()
    val watchConnected by viewModel.watchConnected.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        // 1. 상단: 상태 바
        TopStatusBar(
            isLoading = isLoading,
            isProcessing = isProcessing,
            modelLoaded = modelLoaded,
            watchConnected = watchConnected,
            onInitialize = { viewModel.initializeAgent() }
        )

        // 2. 중앙: 채팅 메시지 목록
        MessageList(
            messages = messages,
            modifier = Modifier.weight(1f)
        )

        // 3. 하단: 스텝 진행 바 + 입력 바
        AnimatedVisibility(
            visible = currentStep != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            currentStep?.let { step ->
                StepProgressBar(progress = step)
            }
        }

        InputBar(
            onSend = { text -> viewModel.sendMessage(text) },
            onStop = { viewModel.stopAgent() },
            enabled = modelLoaded && !isLoading,
            isProcessing = isProcessing
        )
    }
}

// ---- 상단 상태 바 ----

@Composable
private fun TopStatusBar(
    isLoading: Boolean,
    isProcessing: Boolean,
    modelLoaded: Boolean,
    watchConnected: Boolean,
    onInitialize: () -> Unit
) {
    val (label, dotColor) = when {
        isLoading -> "모델 로딩 중..." to MaterialTheme.colorScheme.secondary
        isProcessing -> "에이전트 실행 중..." to MaterialTheme.colorScheme.primary
        modelLoaded -> "준비 완료" to MaterialTheme.colorScheme.tertiary
        else -> "모델 미로드" to MaterialTheme.colorScheme.outline
    }

    val backgroundColor = when {
        isLoading -> MaterialTheme.colorScheme.secondaryContainer
        isProcessing -> MaterialTheme.colorScheme.primaryContainer
        modelLoaded -> MaterialTheme.colorScheme.surface
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = backgroundColor,
        tonalElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 상태 점
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(8.dp))

            // 앱 제목
            Text(
                text = "Qwen Agent",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.width(8.dp))

            // 상태 텍스트
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )

            // 워치 연결 상태 아이콘
            Spacer(modifier = Modifier.width(6.dp))
            Canvas(modifier = Modifier.size(12.dp)) {
                drawCircle(
                    color = if (watchConnected) Color(0xFF4CAF50) else Color(0xFF9E9E9E),
                    radius = size.minDimension / 2
                )
            }
            Spacer(modifier = Modifier.width(6.dp))

            // 로딩 인디케이터
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
            }

            // 초기화 버튼 (모델 미로드 시)
            if (!modelLoaded && !isLoading) {
                Button(onClick = onInitialize) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "초기화",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("시작")
                }
            }
        }
    }
}

// ---- 메시지 목록 ----

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    // 새 메시지 추가 시 자동 스크롤
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    if (messages.isEmpty()) {
        // 빈 상태 안내
        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "메시지를 입력하여 에이전트와 대화를 시작하세요",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(32.dp)
            )
        }
    } else {
        LazyColumn(
            state = listState,
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item { Spacer(modifier = Modifier.height(8.dp)) }
            items(messages.size) { index ->
                val message = messages[index]
                MessageBubble(message = message)
            }
            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

// ---- 메시지 버블 ----

@Composable
private fun MessageBubble(message: ChatMessage) {
    when (message.role) {
        "user" -> UserBubble(content = message.content)
        "assistant" -> AssistantBubble(content = message.content)
        "system" -> SystemMessage(content = message.content)
        "error" -> ErrorMessage(content = message.content)
    }
}

@Composable
private fun UserBubble(content: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp, 4.dp, 16.dp, 16.dp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Text(
                text = content,
                modifier = Modifier.padding(12.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun AssistantBubble(content: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(4.dp, 16.dp, 16.dp, 16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Text(
                text = content,
                modifier = Modifier.padding(12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun SystemMessage(content: String) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = content,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
            textAlign = TextAlign.Center,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ErrorMessage(content: String) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp)
        ) {
            Text(
                text = content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(8.dp)
            )
        }
    }
}

// ---- 스텝 진행 바 ----

@Composable
fun StepProgressBar(progress: StepProgress) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = progress.currentTask,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${progress.currentStep}/${progress.totalSteps}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            val fraction = if (progress.totalSteps > 0) {
                progress.currentStep.toFloat() / progress.totalSteps
            } else {
                0f
            }

            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
    }
}

// ---- 입력 바 ----

@Composable
fun InputBar(
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    enabled: Boolean,
    isProcessing: Boolean
) {
    var inputText by remember { mutableStateOf("") }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        if (enabled) "메시지 입력..." else "모델을 먼저 로드하세요"
                    )
                },
                maxLines = 4,
                shape = RoundedCornerShape(24.dp),
                enabled = enabled && !isProcessing
            )

            // 전송 버튼
            IconButton(
                onClick = {
                    val msg = inputText.trim()
                    if (msg.isNotEmpty()) {
                        onSend(msg)
                        inputText = ""
                    }
                },
                enabled = inputText.isNotBlank() && enabled && !isProcessing
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "전송",
                    tint = if (inputText.isNotBlank() && enabled && !isProcessing) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    }
                )
            }

            // 중지 버튼 (처리 중일 때만)
            if (isProcessing) {
                IconButton(
                    onClick = onStop,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "중지",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
