package com.example.npuagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.npuagent.sandbox.PtySession
import kotlinx.coroutines.launch

private val TerminalGreen = Color(0xFF00FF41)
private val TerminalBackground = Color(0xFF0D0D0D)
private val TerminalInputBackground = Color(0xFF1A1A2E)

@Composable
fun TerminalScreen(ptySession: PtySession?) {
    val outputLines = remember { mutableStateListOf<String>() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // Collect PTY output — direct flow collection processes EVERY emission
    // (collectAsState drops rapid emissions between recompositions)
    if (ptySession != null) {
        LaunchedEffect(ptySession) {
            ptySession.outputFlow.collect { chunk ->
                if (chunk.isNotEmpty()) {
                    chunk.split("\n").forEach { line ->
                        if (line.isNotEmpty()) {
                            outputLines.add(line)
                        }
                    }
                    // Auto-scroll to bottom
                    if (outputLines.isNotEmpty()) {
                        listState.animateScrollToItem(outputLines.size - 1)
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TerminalBackground)
    ) {
        // ── Terminal output area ──
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            if (outputLines.isEmpty()) {
                item {
                    Text(
                        text = if (ptySession != null) {
                            "$ 터미널 준비 완료. 명령어를 입력하세요."
                        } else {
                            "터미널 세션이 없습니다. 에이전트를 먼저 초기화하세요."
                        },
                        color = TerminalGreen.copy(alpha = 0.6f),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }
            items(outputLines) { line ->
                TerminalLine(line)
            }
        }

        // ── Input field ──
        TerminalInput(
            enabled = ptySession != null,
            onSubmit = { command ->
                if (ptySession != null) {
                    scope.launch {
                        ptySession.write("$command\n")
                    }
                }
            }
        )
    }
}

@Composable
private fun TerminalLine(text: String) {
    Text(
        text = text,
        color = if (text.startsWith("[PTY")) {
            Color(0xFFFF6B6B) // Error lines in red
        } else {
            Color(0xFFE0E0E0) // Normal output in light gray
        },
        fontFamily = FontFamily.Monospace,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
    )
}

@Composable
private fun TerminalInput(
    enabled: Boolean,
    onSubmit: (String) -> Unit
) {
    var commandText by remember { mutableStateOf("") }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TerminalInputBackground)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "$",
            color = TerminalGreen,
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 4.dp)
        )

        TextField(
            value = commandText,
            onValueChange = { commandText = it },
            modifier = Modifier.weight(1f),
            enabled = enabled,
            placeholder = {
                Text(
                    "명령어 입력...",
                    color = Color.Gray.copy(alpha = 0.5f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp
                )
            },
            textStyle = TextStyle(
                color = Color.White,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp
            ),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                cursorColor = TerminalGreen,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            ),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(
                onSend = {
                    val cmd = commandText.trim()
                    if (cmd.isNotEmpty()) {
                        onSubmit(cmd)
                        commandText = ""
                    }
                }
            ),
            shape = RoundedCornerShape(4.dp)
        )

        IconButton(
            onClick = {
                val cmd = commandText.trim()
                if (cmd.isNotEmpty()) {
                    onSubmit(cmd)
                    commandText = ""
                }
            },
            enabled = enabled && commandText.isNotBlank()
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "실행",
                tint = if (enabled && commandText.isNotBlank()) {
                    TerminalGreen
                } else {
                    Color.Gray.copy(alpha = 0.3f)
                }
            )
        }
    }
}
