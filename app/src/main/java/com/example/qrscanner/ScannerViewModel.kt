package com.example.qrscanner

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Another app's request for a scan result. */
data class ScanRequest(val appName: String, val allowQr: Boolean, val allowProducts: Boolean) {
    fun accepts(code: DetectedCode): Boolean = if (code.kind == CodeKind.QR) allowQr else allowProducts
}

/** Holds the current scan in memory. Nothing is ever written to storage. */
class ScannerViewModel(application: Application) : AndroidViewModel(application) {

    var results by mutableStateOf<List<DetectedCode>>(emptyList())
        private set
    var selected by mutableStateOf<DetectedCode?>(null)
        private set
    var loadingImage by mutableStateOf(false)
        private set
    var showAlreadyScannedHint by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    @Volatile
    var request: ScanRequest? = null

    val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val cameraDecoder by lazy { Decoder() }
    private val collector = FrameCollector()
    private var incomingImageHandled = false
    private var vibrationPending = false

    @Volatile
    private var scanning = true

    /** Called on [analysisExecutor] for every camera frame. */
    fun analyze(image: ImageProxy) {
        val codes = try {
            if (!scanning) return
            cameraDecoder.read(image)
        } catch (e: RuntimeException) {
            return // Skip a bad frame.
        } finally {
            image.close()
        }

        val complete = collector.onFrame(accepted(codes), SystemClock.elapsedRealtime())
        if (complete == null) {
            showAlreadyScannedHint = collector.isIgnoringCodes
        } else {
            scanning = false
            showAlreadyScannedHint = false
            viewModelScope.launch {
                // An image opened in the meantime takes priority.
                if (!loadingImage && results.isEmpty()) showResults(complete)
            }
        }
    }

    /** Scans an image sent by another app, once, even if the screen is rotated. */
    fun openIncomingImage(uri: Uri?) {
        if (incomingImageHandled) return
        incomingImageHandled = true
        if (uri == null) message = "Couldn't read that image" else openImage(uri)
    }

    fun openImage(uri: Uri) {
        scanning = false
        loadingImage = true
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.Default) {
                runCatching { Decoder().read(getApplication<Application>(), uri) }
            }
            loadingImage = false
            val codes = accepted(outcome.getOrDefault(emptyList()))
            if (codes.isNotEmpty()) {
                showResults(codes)
            } else {
                message = if (outcome.isFailure) "Couldn't read that image" else "No code found in that image"
                resumeScanning(ignore = emptyList())
            }
        }
    }

    fun select(code: DetectedCode?) {
        selected = code
    }

    fun dismissResults() {
        val shown = results
        results = emptyList()
        selected = null
        resumeScanning(ignore = shown)
    }

    /** True once per new result, so that rotating the screen doesn't vibrate again. */
    fun takeVibration(): Boolean {
        val pending = vibrationPending
        vibrationPending = false
        return pending
    }

    private fun accepted(codes: List<DetectedCode>): List<DetectedCode> {
        val current = request ?: return codes
        return codes.filter { current.accepts(it) }
    }

    private fun showResults(codes: List<DetectedCode>) {
        vibrationPending = true
        selected = codes.singleOrNull()
        results = codes
    }

    private fun resumeScanning(ignore: List<DetectedCode>) {
        analysisExecutor.execute {
            collector.restart(ignore, SystemClock.elapsedRealtime())
            scanning = true
        }
    }

    override fun onCleared() {
        analysisExecutor.shutdown()
    }
}
