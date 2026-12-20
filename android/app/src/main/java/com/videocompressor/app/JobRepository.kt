package com.videocompressor.app

import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface JobState {
    data object Idle : JobState
    data class Running(val percent: Int, val presetName: String, val sourceName: String) : JobState
    data class Done(
        val outUri: Uri,
        val outBytes: Long,
        val originalBytes: Long,
        val warnings: List<String>,
        val codec: String,
        val encoder: String,
        /** Where the file was saved, in plain words. */
        val location: String,
    ) : JobState

    data class Failed(val message: String) : JobState
    data object Cancelled : JobState
}

/** Everything the service needs, handed over in-process (file descriptors cannot ride in an Intent). */
class PendingJob(
    val input: ParcelFileDescriptor,
    val inputSize: Long,
    val sourceDurationMs: Long,
    val planJson: String,
    val presetId: String,
    val presetName: String,
    val sourceName: String,
)

/** Process-wide job state shared by the UI and [CompressService]. */
object JobRepository {
    private val _state = MutableStateFlow<JobState>(JobState.Idle)
    val state: StateFlow<JobState> = _state.asStateFlow()

    @Volatile
    private var pending: PendingJob? = null

    fun set(s: JobState) {
        _state.value = s
    }

    @Synchronized
    fun offer(job: PendingJob) {
        pending?.input?.close()
        pending = job
    }

    @Synchronized
    fun take(): PendingJob? = pending.also { pending = null }
}
