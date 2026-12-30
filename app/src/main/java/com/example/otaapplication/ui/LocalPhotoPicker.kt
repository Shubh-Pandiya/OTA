package com.example.otaapplication.ui

import android.content.res.Configuration
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.photopicker.EmbeddedPhotoPickerClient
import android.widget.photopicker.EmbeddedPhotoPickerFeatureInfo
import android.widget.photopicker.EmbeddedPhotoPickerProviderFactory
import android.widget.photopicker.EmbeddedPhotoPickerSession
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val EMBEDDED_SERVICE = "com.android.photopicker.core.embedded.EmbeddedService.BIND"

@Composable
internal fun rememberLocalPhotoPicker(onPhoto: (Uri?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val onPick by rememberUpdatedState(onPhoto)
    var showPicker by remember { mutableStateOf(false) }
    val standard = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { onPick(it) }
    val standardPicker = { standard.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    if (showPicker) {
        var selected by remember { mutableStateOf<Uri?>(null) }
        fun finish() {
            selected?.let { onPick(it); showPicker = false }
        }
        val features = remember {
            EmbeddedPhotoPickerFeatureInfo.Builder()
                .setMimeTypes(listOf("image/*"))
                .setMaxSelectionLimit(1)
                .setThemeNightMode(Configuration.UI_MODE_NIGHT_NO)
                .build()
        }
        Dialog(onDismissRequest = { showPicker = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column {
                    Text("Choose a photo", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                    AndroidView(
                        factory = { viewContext ->
                            PickerSurface(viewContext, features,
                                onGranted = { selected = it.lastOrNull() },
                                onRevoked = { revoked -> if (selected?.let { it in revoked } == true) selected = null },
                                onComplete = ::finish,
                                onError = {
                                    if (showPicker) {
                                        Log.w("LocalPhotoPicker", "Embedded picker unavailable; opening the system picker", it)
                                        showPicker = false
                                        standardPicker()
                                    }
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { showPicker = false }) { Text("Cancel") }
                        Button(onClick = ::finish, enabled = selected != null) { Text("Use photo") }
                    }
                }
            }
        }
    }
    return {
        if (SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 15 &&
            context.packageManager.resolveService(Intent(EMBEDDED_SERVICE), 0) != null
        ) showPicker = true
        else standardPicker()
    }
}

private class PickerSurface(
    context: Context,
    private val features: EmbeddedPhotoPickerFeatureInfo,
    private val onGranted: (List<Uri>) -> Unit,
    private val onRevoked: (List<Uri>) -> Unit,
    private val onComplete: () -> Unit,
    private val onError: (Throwable) -> Unit
) : SurfaceView(context), SurfaceHolder.Callback {
    private var generation = 0
    private var opening = false
    private var session: EmbeddedPhotoPickerSession? = null

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    @Suppress("DEPRECATION") // The Android 16 picker provider accepts the host's binder token.
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        session?.let { it.notifyResized(width, height); return }
        if (opening || width <= 0 || height <= 0) return
        val token = hostToken ?: return
        val displayId = display?.displayId ?: return
        val request = ++generation
        opening = true
        try {
            EmbeddedPhotoPickerProviderFactory.create(context).openSession(token, displayId, width, height,
                features, context.mainExecutor, object : EmbeddedPhotoPickerClient {
                    override fun onSessionOpened(opened: EmbeddedPhotoPickerSession) {
                        if (request != generation) {
                            opened.close()
                            return
                        }
                        opening = false
                        session = opened
                        setChildSurfacePackage(opened.surfacePackage)
                        opened.notifyResized(this@PickerSurface.width, this@PickerSurface.height)
                        opened.notifyPhotoPickerExpanded(true)
                        opened.notifyVisibilityChanged(windowVisibility == VISIBLE)
                    }

                    override fun onSessionError(cause: Throwable) {
                        if (request == generation) onError(cause)
                    }

                    override fun onUriPermissionGranted(uris: List<Uri>) { if (request == generation) onGranted(uris) }
                    override fun onUriPermissionRevoked(uris: List<Uri>) { if (request == generation) onRevoked(uris) }
                    override fun onSelectionComplete() { if (request == generation) onComplete() }
                }
            )
        } catch (e: IllegalStateException) {
            onError(e)
        } catch (e: SecurityException) {
            onError(e)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        session?.notifyVisibilityChanged(visibility == VISIBLE)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        session?.notifyConfigurationChanged(newConfig)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        generation++
        opening = false
        session?.close()
        session = null
    }
}
