package com.videocompressor.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.videocompressor.app.ui.Actions
import com.videocompressor.app.ui.VideoCompressorApp
import com.videocompressor.app.ui.VideoCompressorTheme
import kotlinx.coroutines.launch

/** ACTION_OPEN_DOCUMENT asking for read *and* write access, so "delete original" can work. */
private class OpenVideoDocument : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit) =
        Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()
    private val snackbar = SnackbarHostState()

    private val pickGallery = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(vm::onPicked)
    }
    private val pickFile = registerForActivityResult(OpenVideoDocument()) { uri ->
        uri?.let(vm::onPicked)
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Compression works either way; without permission only the notification is hidden.
        vm.start()
    }
    private val deleteConfirm = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        vm.message(if (r.resultCode == RESULT_OK) "Original deleted." else "Original kept.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.messages.collect { snackbar.showSnackbar(it) }
            }
        }

        val actions = Actions(
            pickGallery = { pickGallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            pickFile = { pickFile.launch(Unit) },
            start = ::startCompression,
            cancel = { NativeBridge.nativeCancel() },
            share = ::share,
            play = ::play,
            deleteOriginal = ::deleteOriginal,
        )
        setContent {
            val mode by vm.themeMode.collectAsStateWithLifecycle()
            VideoCompressorTheme(mode) {
                VideoCompressorApp(vm, actions, remember { snackbar })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleShareIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND && i.type?.startsWith("video/") == true) {
            val uri = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableExtra(Intent.EXTRA_STREAM)
            uri?.let(vm::onPicked)
        }
    }

    private fun startCompression() {
        val needsAsk = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences(CompressService.PREFS, MODE_PRIVATE).getBoolean("asked_notif", false)
        if (needsAsk) {
            getSharedPreferences(CompressService.PREFS, MODE_PRIVATE).edit().putBoolean("asked_notif", true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.start()
        }
    }

    private fun share(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Share compressed video"))
    }

    private fun play(uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(view) }.onFailure { vm.message("No video player found.") }
    }

    private fun deleteOriginal() {
        val original = vm.ui.value.loaded?.uri ?: return
        when (val r = Storage.deleteOriginal(this, original)) {
            Storage.DeleteOutcome.Deleted -> vm.message("Original deleted.")
            is Storage.DeleteOutcome.NeedsConfirm ->
                deleteConfirm.launch(IntentSenderRequest.Builder(r.sender).build())
            Storage.DeleteOutcome.Failed ->
                vm.message("Android does not let this app delete that file. Please delete the original from your gallery or Files app.")
        }
    }
}
