package com.example.otaapplication.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.util.Range
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraInfoUnavailableException
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun rememberCameraPermission(onGranted: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val grant by rememberUpdatedState(onGranted)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) grant() else Toast.makeText(context, "Camera permission is needed to take a photo. You can still choose one from Gallery.", Toast.LENGTH_LONG).show()
    }
    return {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) grant()
        else permission.launch(Manifest.permission.CAMERA)
    }
}

@Composable
internal fun BillCamera(onDismiss: () -> Unit, title: String = "Bill camera", onCaptured: (File) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val previewView = remember(context) { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    var session by remember { mutableStateOf<BillCameraSession?>(null) }
    var streaming by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var takingPhoto by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(true) }
    var night by remember { mutableStateOf(false) }
    var boost by remember { mutableStateOf(false) }
    val captured by rememberUpdatedState(onCaptured)
    fun cannotOpen(cause: Throwable) {
        Log.e("BillCamera", "Unable to open the camera", cause)
        failure = "Could not open the camera. Choose a picture from Gallery instead."
    }

    DisposableEffect(owner, previewView) {
        active = true
        val observer = Observer<PreviewView.StreamState> { streaming = it == PreviewView.StreamState.STREAMING }
        previewView.previewStreamState.observe(owner, observer)
        onDispose {
            active = false
            previewView.previewStreamState.removeObserver(observer)
            session?.let { it.provider.unbind(it.preview, it.capture) }
        }
    }
    LaunchedEffect(owner, previewView) {
        try {
            val provider = ProcessCameraProvider.getInstance(context).getOn(context.mainExecutor)
            val back = CameraSelector.DEFAULT_BACK_CAMERA
            val nightSelector = try {
                val extensions = withTimeoutOrNull(1500) {
                    ExtensionsManager.getInstanceAsync(context, provider).getOn(context.mainExecutor)
                }
                if (extensions == null) Log.w("BillCamera", "Camera extensions did not initialize in time")
                extensions?.takeIf { it.isExtensionAvailable(back, ExtensionMode.NIGHT) }
                    ?.getExtensionEnabledCameraSelector(back, ExtensionMode.NIGHT)
            } catch (e: ExecutionException) {
                Log.w("BillCamera", "Camera extensions not available", e)
                null
            } catch (e: RuntimeException) {
                if (e is CancellationException) throw e
                Log.w("BillCamera", "Camera extensions not available", e)
                null
            }
            fun bind(selector: CameraSelector, useNight: Boolean): Camera {
                val rotation = view.display?.rotation ?: Surface.ROTATION_0
                val preview = Preview.Builder().setTargetRotation(rotation)
                    .apply { if (!useNight) setTargetFrameRate(Range(15, 30)) }
                    .build().apply { setSurfaceProvider(previewView.surfaceProvider) }
                val capture = ImageCapture.Builder().setTargetRotation(rotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                try {
                    return provider.bindToLifecycle(owner, selector, preview, capture).also {
                        session = BillCameraSession(provider, preview, capture)
                    }
                } catch (e: RuntimeException) {
                    provider.unbind(preview, capture)
                    throw e
                }
            }
            val nightCamera = nightSelector?.let { selector ->
                try {
                    bind(selector, useNight = true).also { night = true }
                } catch (e: RuntimeException) {
                    if (e is CancellationException) throw e
                    Log.w("BillCamera", "Night capture not available with these use cases", e)
                    null
                }
            }
            val camera = if (nightCamera != null && withTimeoutOrNull(4000) { snapshotFlow { streaming }.first { it } } == true) {
                nightCamera
            } else {
                if (nightCamera != null) {
                    Log.w("BillCamera", "Night mode did not start preview; switching to the standard camera")
                    session?.let { provider.unbind(it.preview, it.capture) }
                    session = null
                    night = false
                }
                bind(back, useNight = false)
            }
            if (!night && camera.cameraInfo.isLowLightBoostSupported) {
                try {
                    camera.cameraControl.enableLowLightBoostAsync(true).getOn(context.mainExecutor)
                    boost = true
                } catch (e: ExecutionException) {
                    Log.w("BillCamera", "Low-light preview not available with these use cases", e)
                } catch (e: RuntimeException) {
                    if (e is CancellationException) throw e
                    Log.w("BillCamera", "Low-light preview not available with these use cases", e)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExecutionException) {
            cannotOpen(e)
        } catch (e: CameraInfoUnavailableException) {
            cannotOpen(e)
        } catch (e: IllegalArgumentException) {
            cannotOpen(e)
        } catch (e: IllegalStateException) {
            cannotOpen(e)
        } catch (e: SecurityException) {
            cannotOpen(e)
        }
    }

    Dialog(
        onDismissRequest = { if (!takingPhoto) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column {
                Text(if (night) "$title · Night mode" else title, Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                if (boost) Text("Low-light preview enabled", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (failure != null) Text(failure.orEmpty(), Modifier.padding(16.dp))
                    else AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                }
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onDismiss, enabled = !takingPhoto) { Text("Cancel") }
                    Button(enabled = streaming && session != null && !takingPhoto && failure == null, onClick = {
                        val capture = session?.capture ?: return@Button
                        val output = try {
                            File.createTempFile("bill-capture-", ".jpg", context.cacheDir)
                        } catch (e: IOException) {
                            Log.e("BillCamera", "Unable to create the capture file", e)
                            failure = "Could not save the photo. Check the phone's storage."
                            return@Button
                        }
                        takingPhoto = true
                        capture.targetRotation = previewView.display?.rotation ?: view.display?.rotation ?: Surface.ROTATION_0
                        capture.takePicture(ImageCapture.OutputFileOptions.Builder(output).build(), context.mainExecutor,
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                                    if (active) captured(output) else output.delete()
                                }
                                override fun onError(error: ImageCaptureException) {
                                    output.delete()
                                    Log.e("BillCamera", "Could not capture the photo", error)
                                    if (active) {
                                        takingPhoto = false
                                        Toast.makeText(context, "Could not capture the photo. Try again.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )
                    }) {
                        Text(if (takingPhoto) "Capturing..." else "Take photo")
                    }
                }
            }
        }
    }
}

private data class BillCameraSession(val provider: ProcessCameraProvider, val preview: Preview, val capture: ImageCapture)

private suspend fun <T> ListenableFuture<T>.getOn(executor: Executor): T = suspendCancellableCoroutine { continuation ->
    addListener({
        if (continuation.isActive) {
            try {
                continuation.resume(get())
            } catch (e: ExecutionException) {
                continuation.resumeWithException(e)
            } catch (e: CancellationException) {
                continuation.cancel(e)
            }
        }
    }, executor)
}
