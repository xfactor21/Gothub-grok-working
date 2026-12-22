package com.xide.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xide.app.data.JobState
import com.xide.app.ui.theme.Accent
import com.xide.app.ui.theme.Border
import com.xide.app.ui.theme.Danger
import com.xide.app.ui.theme.Elevated
import com.xide.app.ui.theme.Fg
import com.xide.app.ui.theme.Muted
import com.xide.app.ui.theme.Ok
import com.xide.app.ui.theme.Subtle
import com.xide.app.ui.theme.Surface
import com.xide.app.ui.theme.Warn
import kotlinx.coroutines.delay

/**
 * Copyable terminal / build-log transcript (xIDE 9.08).
 *
 * - Long-press to select any text in the log.
 * - "Copy all" puts the whole transcript on the clipboard.
 * - "Share" sends the whole transcript through the Android share sheet.
 * - A status bar pinned to the bottom shows an animated spinner + dots while
 *   a task is running, and a clear finished / failed state afterwards.
 */
@Composable
fun LogTranscript(
    logs: List<String>,
    job: JobState,
    shellRunning: Boolean,
    modifier: Modifier = Modifier,
    emptyText: String = "No log yet.",
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) listState.animateScrollToItem(logs.lastIndex)
    }

    Column(modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        ) {
            Text(
                "Long-press log text to select it",
                color = Subtle,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f),
            )
            TranscriptButton(if (copied) "Copied" else "Copy all", enabled = logs.isNotEmpty()) {
                clipboard.setText(AnnotatedString(logs.joinToString("\n")))
                copied = true
            }
            TranscriptButton("Share", enabled = logs.isNotEmpty()) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "xIDE log")
                    putExtra(Intent.EXTRA_TEXT, logs.joinToString("\n"))
                }
                context.startActivity(Intent.createChooser(send, "Share xIDE log"))
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Surface)
                .border(1.dp, Border, RoundedCornerShape(10.dp)),
        ) {
            if (logs.isEmpty()) {
                Text(
                    emptyText,
                    color = Ok,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(12.dp),
                )
            } else {
                SelectionContainer {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(10.dp)) {
                        items(logs.size) { i ->
                            Text(
                                logs[i],
                                color = Fg,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
        }

        JobStatusBar(job = job, shellRunning = shellRunning)
    }
}

@Composable
private fun TranscriptButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Elevated)
            .border(1.dp, Border, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) Fg else Subtle, fontSize = 12.sp)
    }
}

/**
 * Bottom-of-terminal status: animated spinner + cycling dots while anything
 * is running; a plain finished / failed line once it ends, so "still working"
 * is never ambiguous with "done".
 */
@Composable
fun JobStatusBar(job: JobState, shellRunning: Boolean) {
    val running = shellRunning || job.phase == "running"
    var dots by remember { mutableIntStateOf(0) }
    LaunchedEffect(running) {
        if (running) {
            while (true) {
                delay(400)
                dots = (dots + 1) % 4
            }
        } else {
            dots = 0
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Surface)
            .border(1.dp, Border, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        when {
            running -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = Accent,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
                val label = when {
                    shellRunning && job.phase != "running" -> "Shell command running"
                    job.title.isNotBlank() -> job.title
                    else -> "Working"
                }
                Text(
                    label + ".".repeat(dots),
                    color = Warn,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                )
            }
            job.phase == "success" -> {
                Text("✓ Finished", color = Ok, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                if (job.detail.isNotBlank()) {
                    Text(
                        "  ·  ${job.detail}",
                        color = Muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            job.phase == "failed" -> {
                Text("✕ Failed", color = Danger, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                val detail = job.detail.ifBlank { job.title }
                if (detail.isNotBlank()) {
                    Text(
                        "  ·  $detail",
                        color = Muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            else -> {
                Text("● Idle", color = Subtle, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                Text(
                    "  ·  nothing running",
                    color = Muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
