package com.example.qrscanner

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Size
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
fun ScannerScreen(
    activity: Activity,
    viewModel: ScannerViewModel,
    request: ScanRequest?,
    askForCamera: Boolean,
) {
    var hasCamera by remember { mutableStateOf(cameraAllowed(activity)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasCamera = it
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.openImage(uri)
    }
    val wifiLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && result.resultCode == Activity.RESULT_OK) {
            val status = result.data
                ?.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST)
                ?.firstOrNull()
            viewModel.message = when (status) {
                Settings.ADD_WIFI_RESULT_ALREADY_EXISTS -> "This network is already saved"
                Settings.ADD_WIFI_RESULT_ADD_OR_UPDATE_FAILED -> "Couldn't save the network"
                else -> "Network saved"
            }
        }
    }
    val actions = remember(activity) { Actions(activity, launchWifiPanel = { wifiLauncher.launch(it) }) }

    LaunchedEffect(Unit) {
        if (askForCamera && !hasCamera && !asked) {
            asked = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    // Picks up a change made in the system settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hasCamera = cameraAllowed(activity) }

    val message = viewModel.message
    LaunchedEffect(message) {
        if (message != null) {
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
            viewModel.message = null
        }
    }

    val view = LocalView.current
    LaunchedEffect(viewModel.results) {
        if (viewModel.results.isNotEmpty() && viewModel.takeVibration()) {
            val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
            view.performHapticFeedback(effect)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        var torchOn by remember { mutableStateOf(false) }
        var controller by remember { mutableStateOf<LifecycleCameraController?>(null) }

        if (hasCamera) {
            CameraPreview(
                viewModel = viewModel,
                onController = { controller = it },
                onTorchChanged = { torchOn = it },
            )
        } else {
            CameraPermissionPrompt(
                onAllow = {
                    // After a final "don't allow", Android only lets you change it in settings.
                    if (!asked || activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                        asked = true
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    } else {
                        val appPage = Uri.fromParts("package", activity.packageName, null)
                        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appPage))
                    }
                },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Column(
            modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (request != null) Banner("${request.appName} wants to scan a code")
            if (viewModel.showAlreadyScannedHint) Banner("Already scanned. Point away and back to scan it again.")
        }

        if (viewModel.loadingImage) CircularProgressIndicator(Modifier.align(Alignment.Center))

        Row(
            modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FilledTonalButton(
                onClick = { imagePicker.launch(arrayOf("image/*")) },
                enabled = !viewModel.loadingImage,
            ) { Text("Open image") }
            if (hasCamera) {
                FilledTonalButton(onClick = { controller?.enableTorch(!torchOn) }) {
                    Text(if (torchOn) "Light off" else "Light on")
                }
            }
        }
    }

    if (viewModel.results.isNotEmpty()) {
        ResultSheet(
            results = viewModel.results,
            selected = viewModel.selected,
            request = request,
            actions = actions,
            onSelect = { viewModel.select(it) },
            onDismiss = { viewModel.dismissResults() },
        )
    }
}

private fun cameraAllowed(activity: Activity): Boolean =
    ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
private fun CameraPreview(
    viewModel: ScannerViewModel,
    onController: (LifecycleCameraController?) -> Unit,
    onTorchChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraController = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            // The default is 640x480, which is too coarse for small or distant codes.
            imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                )
                .build()
            setImageAnalysisAnalyzer(viewModel.analysisExecutor, ImageAnalysis.Analyzer { viewModel.analyze(it) })
        }
    }

    DisposableEffect(lifecycleOwner) {
        val torchObserver = Observer<Int> { onTorchChanged(it == TorchState.ON) }
        cameraController.bindToLifecycle(lifecycleOwner)
        cameraController.torchState.observe(lifecycleOwner, torchObserver)
        onController(cameraController)
        onDispose {
            onController(null)
            cameraController.torchState.removeObserver(torchObserver)
            cameraController.unbind()
        }
    }

    // The controller adds pinch to zoom and tap to focus.
    AndroidView(
        factory = { viewContext ->
            PreviewView(viewContext).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                controller = cameraController
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun CameraPermissionPrompt(onAllow: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Allow camera access to scan codes. You can still open an image without it.",
            color = Color.White,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onAllow) { Text("Allow camera") }
    }
}

@Composable
private fun Banner(text: String) {
    Text(
        text = text,
        color = Color.White,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
