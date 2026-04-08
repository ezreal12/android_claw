package com.example.qwenagent

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.qwenagent.ui.ChatScreen
import com.example.qwenagent.ui.MainViewModel

/**
 * 앱 진입점.
 *
 * Jetpack Compose를 사용하여 ChatScreen을 표시한다.
 * 다크 모드는 시스템 설정을 따른다.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 스크린샷 캡처 허용 (디버그용)
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)

        setContent {
            QwenAgentTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    val viewModel: MainViewModel = viewModel()
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        ChatScreen(viewModel = viewModel)
                    }
                }
            }
        }
    }
}

/**
 * 앱 테마. 시스템 설정에 따라 라이트/다크 모드를 자동 전환한다.
 */
@Composable
private fun QwenAgentTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
