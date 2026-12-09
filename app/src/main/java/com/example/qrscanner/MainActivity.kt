package com.example.qrscanner

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.IntentCompat

class MainActivity : ComponentActivity() {

    private val viewModel: ScannerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The camera screen is always dark, so the status bar icons are always light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        val request = scanRequest()
        if (request != null && !request.allowQr && !request.allowProducts) {
            Toast.makeText(this, "QR Scanner can't read the type of code that app needs", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        viewModel.request = request

        val hasIncomingImage = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_VIEW
        if (hasIncomingImage) viewModel.openIncomingImage(incomingImage())

        setContent {
            AppTheme {
                ScannerScreen(
                    activity = this@MainActivity,
                    viewModel = viewModel,
                    request = request,
                    askForCamera = !hasIncomingImage,
                )
            }
        }
    }

    private fun incomingImage(): Uri? {
        val uri = if (intent.action == Intent.ACTION_SEND) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.data
        }
        return uri?.takeIf { it.scheme == "content" }
    }

    /** Reads a ZXing-style scan request. Null when the app was opened normally. */
    private fun scanRequest(): ScanRequest? {
        if (intent.action != "com.google.zxing.client.android.SCAN") return null
        val caller = callingPackage ?: return null // The caller isn't waiting for a result.
        val appName = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(caller, 0)).toString()
        }.getOrDefault(caller)

        val formats = intent.getStringExtra("SCAN_FORMATS").orEmpty()
            .split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        if (formats.isNotEmpty()) {
            return ScanRequest(
                appName = appName,
                allowQr = "QR_CODE" in formats,
                allowProducts = formats.any { it in PRODUCT_FORMATS },
            )
        }
        return when (intent.getStringExtra("SCAN_MODE")) {
            "QR_CODE_MODE" -> ScanRequest(appName, allowQr = true, allowProducts = false)
            "PRODUCT_MODE", "ONE_D_MODE" -> ScanRequest(appName, allowQr = false, allowProducts = true)
            "DATA_MATRIX_MODE", "AZTEC_MODE", "PDF417_MODE" ->
                ScanRequest(appName, allowQr = false, allowProducts = false)
            else -> ScanRequest(appName, allowQr = true, allowProducts = true)
        }
    }

    private companion object {
        val PRODUCT_FORMATS = setOf("EAN_13", "EAN_8", "UPC_A", "UPC_E")
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}
