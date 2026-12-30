package com.varuna.rustify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.AVFoundation.requestAccessForMediaType
import platform.CoreGraphics.CGRectZero
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue

/** The picture fills whatever room it is given. */
@OptIn(ExperimentalForeignApi::class)
private class Finder(session: AVCaptureSession) : UIView(frame = cValue { CGRectZero }) {
    private val picture = AVCaptureVideoPreviewLayer(session = session).apply { videoGravity = AVLayerVideoGravityResizeAspectFill }

    init {
        layer.addSublayer(picture)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        picture.setFrame(bounds)
    }
}

private class Seen(val onText: (String) -> Unit) : NSObject(), AVCaptureMetadataOutputObjectsDelegateProtocol {
    override fun captureOutput(output: AVCaptureOutput, didOutputMetadataObjects: List<*>, fromConnection: AVCaptureConnection) {
        didOutputMetadataObjects.firstNotNullOfOrNull { (it as? AVMetadataMachineReadableCodeObject)?.stringValue }?.let(onText)
    }
}

/** The camera, with the system's own reader of codes. */
@OptIn(ExperimentalForeignApi::class)
@Composable
internal fun IosCodeCamera(onText: (String) -> Unit, onRefused: () -> Unit, modifier: Modifier) {
    val said by rememberUpdatedState(onText)
    val refused by rememberUpdatedState(onRefused)
    val session = remember { AVCaptureSession() }
    val seen = remember { Seen { said(it) } }
    var allowed by remember { mutableStateOf(false) }
    LaunchedEffect(session) {
        val answer = CompletableDeferred<Boolean>()
        AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { answer.complete(it) }
        val lens = if (answer.await()) AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) else null
        val input = lens?.let { AVCaptureDeviceInput.deviceInputWithDevice(it, null) }
        val codes = AVCaptureMetadataOutput()
        if (input == null || !session.canAddInput(input) || !session.canAddOutput(codes)) return@LaunchedEffect refused()
        session.addInput(input)
        session.addOutput(codes)
        codes.setMetadataObjectsDelegate(seen, dispatch_get_main_queue())
        codes.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
        allowed = true
        try {
            withContext(Dispatchers.IO) { session.startRunning() }
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { session.stopRunning() }
        }
    }
    if (allowed) UIKitView(factory = { Finder(session) }, modifier = modifier)
}
