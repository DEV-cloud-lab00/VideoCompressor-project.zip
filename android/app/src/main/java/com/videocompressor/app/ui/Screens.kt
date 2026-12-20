package com.videocompressor.app.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.videocompressor.app.JobRepository
import com.videocompressor.app.JobState
import com.videocompressor.app.Loaded
import com.videocompressor.app.MainViewModel
import com.videocompressor.app.Preset
import com.videocompressor.app.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class Actions(
    val pickGallery: () -> Unit,
    val pickFile: () -> Unit,
    val start: () -> Unit,
    val cancel: () -> Unit,
    val share: (Uri) -> Unit,
    val play: (Uri) -> Unit,
    val deleteOriginal: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoCompressorApp(vm: MainViewModel, actions: Actions, snackbar: SnackbarHostState) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val job by JobRepository.state.collectAsStateWithLifecycle()
    val theme by vm.themeMode.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Video Compressor", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::cycleTheme) { Text("Theme: ${theme.label}") }
            }
            val screen = when {
                job is JobState.Running -> "running"
                job is JobState.Done -> "done"
                ui.loaded != null -> "ready"
                else -> "home"
            }
            AnimatedContent(screen, label = "screen", modifier = Modifier.weight(1f)) { s ->
                when (s) {
                    "running" -> RunningScreen(job as JobState.Running, actions)
                    "done" -> DoneScreen(job as JobState.Done, vm, actions)
                    "ready" -> ReadyScreen(ui.loaded!!, ui.selectedId, job, vm, actions)
                    else -> HomeScreen(ui.loading, job, actions)
                }
            }
        }
    }
}

// ------------------------------------------------------------------- home ---

@Composable
private fun HomeScreen(loading: Boolean, job: JobState, actions: Actions) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BearMascot(if (job is JobState.Failed) Mood.Sad else Mood.Idle, size = 170.dp)
        Spacer(Modifier.height(16.dp))
        Text("Make videos smaller", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            "Pick a video and I'll shrink it, keeping it looking great. Free, no ads, no account, everything stays on your phone.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (job is JobState.Failed) {
            Spacer(Modifier.height(16.dp))
            Banner(job.message, error = true)
        } else if (job is JobState.Cancelled) {
            Spacer(Modifier.height(16.dp))
            Banner("Compression cancelled. Nothing was saved.", error = false)
        }
        Spacer(Modifier.height(28.dp))
        if (loading) {
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("Reading your video…")
        } else {
            Button(onClick = actions.pickGallery, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(20.dp)) {
                Text("Choose from gallery", fontSize = 17.sp)
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = actions.pickFile, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(20.dp)) {
                Text("Browse files")
            }
        }
    }
}

// ------------------------------------------------------------------ ready ---

@Composable
private fun ReadyScreen(l: Loaded, selectedId: String?, job: JobState, vm: MainViewModel, actions: Actions) {
    val selected = l.presets.firstOrNull { it.id == selectedId } ?: l.presets.first()
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VideoPreview(l.uri, onPlay = { actions.play(l.uri) })
            Text(l.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(
                "${l.source.displayWidth}×${l.source.displayHeight} · ${l.source.durationText} · ${formatBytes(l.source.fileSize)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (job is JobState.Failed) Banner(job.message, error = true)
            if (job is JobState.Cancelled) Banner("Compression cancelled. Nothing was saved.", error = false)

            Text("Choose a preset", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
            l.presets.forEach { p ->
                PresetCard(p, original = l.source.fileSize, selected = p.id == selected.id, onClick = { vm.select(p.id) })
            }
            Text(
                "Sizes are estimates (usually within about ±20%). The compressor re-encodes the picture and keeps your audio untouched.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = vm::startOver) { Text("Pick a different video") }
        }
        Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Button(
                    onClick = actions.start,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Text("Compress · ${selected.name} · ~${formatBytes(selected.estBytes)}", fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun VideoPreview(uri: Uri, onPlay: () -> Unit) {
    val ctx = LocalContext.current
    val thumb by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, uri)
                r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Exception) {
                null
            } finally {
                runCatching { r.release() }
            }
        }
    }
    Box(
        Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onPlay),
        contentAlignment = Alignment.Center,
    ) {
        thumb?.let { Image(it.asImageBitmap(), contentDescription = "Video preview", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Box(Modifier.size(60.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PlayArrow, contentDescription = "Play original", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
        }
    }
}

@Composable
private fun PresetCard(p: Preset, original: Long, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = if (selected) scheme.primaryContainer else scheme.surfaceVariant.copy(alpha = 0.5f)),
        border = if (selected) BorderStroke(2.dp, scheme.primary) else null,
        modifier = Modifier.fillMaxWidth().animateContentSize().selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (p.recommended) {
                            Spacer(Modifier.size(8.dp))
                            Text(
                                "Recommended",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onPrimary,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(scheme.primary).padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(p.tagline, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("~${formatBytes(p.estBytes)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val delta = if (p.savingsPct >= 0) "${p.savingsPct}% smaller" else "${-p.savingsPct}% larger"
                    Text(delta, style = MaterialTheme.typography.labelMedium, color = if (p.savingsPct >= 0) scheme.tertiary else scheme.error)
                }
            }
            Text(
                "${p.resolutionLabel} · ${p.codecLabel} · ${"%.1f".format(p.videoBitrate / 1_000_000.0)} Mbps",
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            if (selected) p.warnings.forEach {
                Text("• $it", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- running ---

@Composable
private fun RunningScreen(j: JobState.Running, actions: Actions) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BearMascot(Mood.Working, size = 170.dp)
        Spacer(Modifier.height(20.dp))
        Text("Compressing…", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("${j.presetName} · ${j.sourceName}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Spacer(Modifier.height(24.dp))
        if (j.percent <= 0) LinearProgressIndicator(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape))
        else LinearProgressIndicator(progress = { j.percent / 100f }, modifier = Modifier.fillMaxWidth().height(10.dp).clip(CircleShape))
        Spacer(Modifier.height(8.dp))
        Text("${j.percent}%", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Keep going in the background: you can leave the app, progress shows in the notification.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        OutlinedButton(onClick = actions.cancel) { Text("Cancel") }
    }
}

// ------------------------------------------------------------------- done ---

@Composable
private fun DoneScreen(d: JobState.Done, vm: MainViewModel, actions: Actions) {
    var confirmDelete by remember { mutableStateOf(false) }
    val saved = if (d.originalBytes > 0) 100 - (d.outBytes * 100 / d.originalBytes).toInt() else 0
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BearMascot(Mood.Happy, size = 150.dp)
        Spacer(Modifier.height(16.dp))
        Text("All done!", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "${formatBytes(d.originalBytes)}  →  ${formatBytes(d.outBytes)}",
            style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
        )
        Text(
            if (saved >= 0) "$saved% smaller" else "${-saved}% larger than the original",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Saved in ${d.location} · ${if (d.codec == "video/hevc") "HEVC" else "H.264"} (${if (d.encoder == "software") "software encoder" else "hardware encoder"})",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        d.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { actions.share(d.outUri) }, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(18.dp)) { Text("Share") }
            FilledTonalButton(onClick = { actions.play(d.outUri) }, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(18.dp)) { Text("Play") }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = { confirmDelete = true },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text("Delete the original video") }
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = vm::startOver) { Text("Compress another video") }
    }
    if (confirmDelete) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the original?") },
            text = { Text("This permanently removes the original video. The compressed copy stays. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; actions.deleteOriginal() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep it") } },
        )
    }
}

@Composable
private fun Banner(text: String, error: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) scheme.onErrorContainer else scheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (error) scheme.errorContainer else scheme.secondaryContainer).padding(14.dp),
    )
}
