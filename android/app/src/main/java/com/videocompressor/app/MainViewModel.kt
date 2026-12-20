package com.videocompressor.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.videocompressor.app.ui.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class Loaded(val uri: Uri, val name: String, val source: SourceInfo, val presets: List<Preset>)

data class UiState(
    val loading: Boolean = false,
    val loaded: Loaded? = null,
    val selectedId: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences(CompressService.PREFS, android.content.Context.MODE_PRIVATE)

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val _theme = MutableStateFlow(
        runCatching { ThemeMode.valueOf(prefs.getString("theme", null) ?: "System") }.getOrDefault(ThemeMode.System),
    )
    val themeMode: StateFlow<ThemeMode> = _theme.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        recoverFromKill()
    }

    fun message(text: String) {
        _messages.tryEmit(text)
    }

    fun cycleTheme() {
        val next = _theme.value.next()
        _theme.value = next
        prefs.edit().putString("theme", next.name).apply()
    }

    /** The previous process died mid-job (killed, crashed, battery saver...). Clean up and say so. */
    private fun recoverFromKill() {
        if (prefs.getBoolean(CompressService.KEY_RUNNING, false) && !CompressService.running) {
            prefs.edit().putBoolean(CompressService.KEY_RUNNING, false).apply()
            getApplication<Application>().cacheDir.listFiles { f -> f.name.startsWith("out_") }?.forEach(File::delete)
            JobRepository.set(JobState.Failed("The last compression was interrupted because the app was closed or stopped by the system. Your original video is untouched. Please start again."))
        }
    }

    fun onPicked(uri: Uri) {
        _ui.update { it.copy(loading = true) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { load(uri) }
            result.onSuccess { l ->
                val recommended = l.presets.firstOrNull { it.recommended } ?: l.presets.first()
                JobRepository.set(JobState.Idle)
                _ui.value = UiState(false, l, recommended.id)
            }.onFailure {
                _ui.update { s -> s.copy(loading = false) }
                message(it.message ?: "This file could not be opened.")
            }
        }
    }

    private fun load(uri: Uri): Result<Loaded> = runCatching {
        val ctx = getApplication<Application>()
        val cr = ctx.contentResolver
        val type = cr.getType(uri)
        if (type != null && !type.startsWith("video/")) error("That does not look like a video file.")
        val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "video.mp4"
        val pfd = cr.openFileDescriptor(uri, "r") ?: error("Could not open the video.")
        val json = pfd.use {
            if (it.statSize <= 0) error("Could not read the size of this file.")
            NativeBridge.nativeProbeAndPlan(it.fd, it.statSize)
        }
        val probe = Parse.probe(json).getOrThrow()
        Loaded(uri, name, probe.source, probe.presets)
    }

    fun select(id: String) = _ui.update { it.copy(selectedId = id) }

    fun resetJob() {
        JobRepository.set(JobState.Idle)
    }

    fun startOver() {
        JobRepository.set(JobState.Idle)
        _ui.value = UiState()
    }

    /** Hands the selected preset to the foreground service. */
    fun start() {
        val l = _ui.value.loaded ?: return
        val p = l.presets.firstOrNull { it.id == _ui.value.selectedId } ?: return
        val ctx = getApplication<Application>()
        // Temp file + final copy both need room.
        val need = p.estBytes * 2 + 64L * 1024 * 1024
        val free = Storage.freeBytes(ctx.cacheDir)
        if (free < need) {
            message("Not enough free storage: about ${formatBytes(need)} needed, ${formatBytes(free)} available.")
            return
        }
        JobRepository.set(JobState.Running(0, p.name, l.name))
        viewModelScope.launch {
            try {
                val pfd = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openFileDescriptor(l.uri, "r") ?: error("Could not open the video.")
                }
                JobRepository.offer(
                    PendingJob(pfd, l.source.fileSize, l.source.durationMs, p.planJson, p.id, p.name, l.name),
                )
                CompressService.start(ctx)
            } catch (e: Exception) {
                JobRepository.set(JobState.Idle)
                message("Could not start: ${e.message}")
            }
        }
    }
}
