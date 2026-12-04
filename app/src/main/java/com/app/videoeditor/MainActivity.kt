package com.app.videoeditor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.app.videoeditor.ui.theme.VideoEditorTheme

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        enableEdgeToEdge()
        val editorVm = vm
        setContent {
            VideoEditorTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    EditorScreen(editorVm)
                }
            }
        }
    }

    private class VideoEditorCrashHandler(
        private val dir: java.io.File,
        private val prev: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                java.io.File(dir, "last_crash.log").writeText(
                    "Time: ${System.currentTimeMillis()}\nThread: ${t.name}\n${e.stackTraceToString()}"
                )
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun installCrashLogger() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is VideoEditorCrashHandler) return
        Thread.setDefaultUncaughtExceptionHandler(VideoEditorCrashHandler(applicationContext.filesDir, prev))
    }

    override fun onStop() {
        super.onStop()
        vm.player.pause()
        vm.pipPlayer.pause()
    }
}
