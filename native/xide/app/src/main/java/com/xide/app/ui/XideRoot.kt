package com.xide.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xide.app.data.Screen
import com.xide.app.data.TemplateId
import com.xide.app.ui.theme.Accent
import com.xide.app.ui.theme.AccentFg
import com.xide.app.ui.theme.Bg
import com.xide.app.ui.theme.Border
import com.xide.app.ui.theme.Danger
import com.xide.app.ui.theme.Elevated
import com.xide.app.ui.theme.Fg
import com.xide.app.ui.theme.Muted
import com.xide.app.ui.theme.Ok
import com.xide.app.ui.theme.Subtle
import com.xide.app.ui.theme.Surface
import com.xide.app.ui.theme.Warn
import com.xide.app.vm.XideViewModel

@Composable
fun XideRoot(vm: XideViewModel) {
    val screen by vm.screen.collectAsState()
    val currentId by vm.currentId.collectAsState()
    val project = vm.current()
    val job by vm.job.collectAsState()
    val toolchain by vm.toolchain.collectAsState()
    val inWorkspace = project != null && screen != Screen.Home && screen != Screen.Projects && screen != Screen.Settings

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .statusBarsPadding()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (inWorkspace || screen == Screen.Settings || screen == Screen.Projects) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            when {
                                screen == Screen.Settings || screen == Screen.Projects -> vm.go(if (project != null) Screen.Editor else Screen.Home)
                                else -> vm.closeProject()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("‹", color = Fg, fontSize = 22.sp)
                }
            } else {
                Text("xIDE", color = Fg, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    when {
                        screen == Screen.Settings -> "SDK"
                        inWorkspace -> project?.name ?: "Project"
                        else -> "Projects"
                    },
                    color = Fg,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    when {
                        screen == Screen.Settings -> "v9.07"
                        inWorkspace -> screen.name
                        toolchain.ready -> "SDK ready"
                        else -> "SDK not installed"
                    },
                    color = if (!inWorkspace && !toolchain.ready) Warn else Subtle,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
            if (screen != Screen.Settings) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { vm.go(Screen.Settings) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("⚙", color = Muted, fontSize = 16.sp)
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (screen) {
                Screen.Home, Screen.Projects -> HomeScreen(vm)
                Screen.Editor -> EditorScreen(vm)
                Screen.Design -> DesignScreen(vm)
                Screen.Terminal -> TerminalScreen(vm)
                Screen.Build -> BuildScreen(vm)
                Screen.Settings -> SettingsScreen(vm)
            }
        }

        if (inWorkspace) {
            val tone = when (job.phase) {
                "failed" -> Danger
                "success" -> Ok
                "running" -> Warn
                else -> Muted
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Surface)
                    .clickable { if (job.phase != "idle") vm.go(Screen.Build) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when (job.phase) {
                        "running" -> job.title.ifBlank { "Working" }
                        "success" -> "APK ready"
                        "failed" -> "Build failed"
                        else -> "Not built"
                    },
                    color = tone,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                if (job.phase == "success" && job.apkPath != null) {
                    Text(
                        "Install",
                        color = AccentFg,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Accent)
                            .clickable { vm.installApk() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                } else {
                    Text(
                        if (job.phase == "running") "Log" else "Assemble",
                        color = if (job.phase == "running") Fg else AccentFg,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (job.phase == "running") Elevated else Accent)
                            .clickable { if (job.phase == "running") vm.go(Screen.Build) else vm.assemble() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Bg)
                    .navigationBarsPadding()
                    .height(52.dp),
            ) {
                DockTab("Code", screen == Screen.Editor, Modifier.weight(1f)) { vm.go(Screen.Editor) }
                DockTab("Design", screen == Screen.Design, Modifier.weight(1f)) { vm.go(Screen.Design) }
                DockTab("Term", screen == Screen.Terminal, Modifier.weight(1f)) { vm.go(Screen.Terminal) }
                DockTab("Build", screen == Screen.Build, Modifier.weight(1f)) { vm.go(Screen.Build) }
            }
        }
    }
}

@Composable
private fun DockTab(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .width(18.dp)
                .height(2.dp)
                .background(if (active) Accent else Bg),
        )
        Spacer(Modifier.height(6.dp))
        Text(label, color = if (active) Fg else Muted, fontSize = 12.sp, fontWeight = if (active) FontWeight.Medium else FontWeight.Normal)
    }
}

@Composable
private fun HomeScreen(vm: XideViewModel) {
    val projects by vm.projects.collectAsState()
    val toolchain by vm.toolchain.collectAsState()
    val name by vm.draftName.collectAsState()
    val template by vm.draftTemplate.collectAsState()
    val job by vm.job.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!toolchain.ready) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Elevated)
                    .clickable { vm.downloadSdk() }
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(if (job.phase == "running") "Downloading SDK" else "SDK needed to build", color = Fg, fontSize = 14.sp)
                    Text("One download, about 3 GB. Editing works without it.", color = Subtle, fontSize = 12.sp)
                }
                Text(if (job.phase == "running") "…" else "Get", color = Accent, fontSize = 14.sp)
            }
        }
        Text("NEW", style = MaterialTheme.typography.labelSmall)
        Card {
            Field(name, "Project name") { vm.setDraftName(it) }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                TemplateId.entries.forEach { t ->
                    Chip(t.label, t == template) { vm.setDraftTemplate(t) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(template.hint, color = Subtle, fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            PrimaryBtn("Create") { vm.create() }
        }
        Text(if (projects.isEmpty()) "NOTHING HERE YET" else "ON THIS PHONE", style = MaterialTheme.typography.labelSmall)
        if (projects.isEmpty()) {
            Text("Create a project above. It opens in the editor.", color = Muted, fontSize = 14.sp)
        }
        projects.forEach { p ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Surface)
                    .border(1.dp, Border, RoundedCornerShape(10.dp))
                    .clickable { vm.open(p.id); vm.go(Screen.Editor) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, color = Fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text(p.template.label, color = Subtle, fontSize = 12.sp)
                }
                Text("Open", color = Accent, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun EditorScreen(vm: XideViewModel) {
    val files by vm.files.collectAsState()
    val active by vm.activeFile.collectAsState()
    val content by vm.content.collectAsState()
    val dirty by vm.dirty.collectAsState()
    val project = vm.current()
    var newPath by remember { mutableStateOf("") }
    var showNew by remember { mutableStateOf(false) }

    if (project == null) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.Center) {
            Text("Open a project first.", color = Muted)
            Spacer(Modifier.height(12.dp))
            PrimaryBtn("Projects") { vm.go(Screen.Home) }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            files.forEach { path ->
                val short = path.substringAfterLast('/')
                Chip(short, path == active) { vm.openFile(path) }
            }
            Chip("+", showNew) { showNew = !showNew }
        }
        if (showNew) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    Field(newPath, placeholder = "src/Hello.kt") { newPath = it }
                }
                PrimaryBtn("Add") {
                    if (newPath.isNotBlank()) {
                        vm.addFile(newPath)
                        newPath = ""
                        showNew = false
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                active ?: "No file",
                color = Subtle,
                fontSize = 11.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (dirty) "Save" else "Saved",
                color = if (dirty) AccentFg else Subtle,
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (dirty) Accent else Elevated)
                    .clickable { vm.save() }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Surface)
                .padding(10.dp),
        ) {
            val scroll = rememberScrollState()
            BasicTextField(
                value = content,
                onValueChange = { vm.setContent(it) },
                textStyle = TextStyle(
                    color = Fg,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                cursorBrush = SolidColor(Accent),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll),
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BuildScreen(vm: XideViewModel) {
    val logs by vm.logs.collectAsState()
    val job by vm.job.collectAsState()
    val toolchain by vm.toolchain.collectAsState()
    val listState = rememberLazyListState()
    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) listState.animateScrollToItem(logs.lastIndex)
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("BUILD", style = MaterialTheme.typography.labelSmall)
        Text(
            when (job.phase) {
                "running" -> job.title.ifBlank { "Working…" }
                "success" -> "APK ready"
                "failed" -> "Assemble failed"
                else -> "Assemble"
            },
            style = MaterialTheme.typography.headlineMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            job.detail.ifBlank {
                if (toolchain.ready) "Gradle assembleDebug on this phone."
                else "Download SDK in Settings before assembling."
            },
            color = Muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryBtn("Assemble") { vm.assemble() }
            if (job.apkPath != null && job.phase == "success") {
                PrimaryBtn("Install APK") { vm.installApk() }
            }
            GhostBtn("Download SDK") { vm.downloadSdk() }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Surface)
                .border(1.dp, Border, RoundedCornerShape(8.dp)),
        ) {
            if (logs.isEmpty()) {
                Text("No log yet.", color = Subtle, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(logs.size) { i ->
                        Text(
                            logs[i],
                            color = Muted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(vm: XideViewModel) {
    val toolchain by vm.toolchain.collectAsState()
    val job by vm.job.collectAsState()
    val logs by vm.logs.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("SETTINGS", style = MaterialTheme.typography.labelSmall)
        Text("SDK on this phone", style = MaterialTheme.typography.headlineMedium)
        Card {
            Text("DOWNLOAD SDK", style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "Not bundled. Same idea as AIDE: you choose Download, then JDK 11, Gradle 7.6.4, build-tools, and android-33 land in app storage. About 3 GB. ARM64 phones only. First assemble also needs Wi-Fi for Maven.",
                color = Muted,
                fontSize = 14.sp,
                lineHeight = 22.sp,
            )
            Spacer(Modifier.height(10.dp))
            Text("CPU ${toolchain.abi}", color = Subtle, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                if (toolchain.ready) "Ready · ${toolchain.labels.joinToString(" · ")}"
                else if (toolchain.blocked != null) toolchain.blocked!!
                else "Missing: ${listOf("JDK" to toolchain.jdk, "Gradle" to toolchain.gradle, "aapt2" to toolchain.aapt2, "android.jar" to toolchain.androidJar).filter { !it.second }.joinToString(" · ") { it.first }}",
                color = if (toolchain.ready) Ok else if (toolchain.blocked != null) Danger else Muted,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(12.dp))
            PrimaryBtn(
                if (job.phase == "running") "Working…" else if (toolchain.ready) "Re-check SDK" else "Download SDK",
            ) { vm.downloadSdk() }
        }
        if (vm.current() != null) {
            GhostBtn("Delete this project") { vm.deleteCurrent() }
        }
        Card {
            Text("WHAT THIS APP IS", style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "xIDE native is not a website wrapper. Assemble runs Gradle on this phone. The website preview still exists for editing in a browser; it cannot assemble on the phone.",
                color = Muted,
                fontSize = 14.sp,
                lineHeight = 22.sp,
            )
        }
        if (logs.isNotEmpty()) {
            Card {
                Text("LOG", style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.height(8.dp))
                logs.takeLast(40).forEach { line ->
                    Text(line, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Surface)
            .border(1.dp, Border, RoundedCornerShape(10.dp))
            .padding(16.dp),
        content = { content() },
    )
}

@Composable
private fun PrimaryBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Accent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = AccentFg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun GhostBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, Border, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Fg, fontSize = 14.sp)
    }
}

@Composable
private fun Chip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Accent else Elevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (active) AccentFg else Fg, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun Field(value: String, placeholder: String = "", onChange: (String) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Bg)
            .border(1.dp, Border, RoundedCornerShape(6.dp))
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty() && placeholder.isNotEmpty()) {
            Text(placeholder, color = Subtle, fontSize = 14.sp)
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = Fg, fontSize = 14.sp),
            cursorBrush = SolidColor(Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
