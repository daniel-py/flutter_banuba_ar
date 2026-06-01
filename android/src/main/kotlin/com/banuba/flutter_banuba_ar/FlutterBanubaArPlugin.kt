package com.banuba.flutter_banuba_ar

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.app.Activity
import android.content.Context
import androidx.lifecycle.LifecycleOwner
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import com.banuba.sdk.manager.BanubaSdkManager
import com.banuba.sdk.player.Player
import com.banuba.sdk.input.CameraDevice
import com.banuba.sdk.input.CameraDeviceConfigurator
import com.banuba.sdk.input.CameraInput
import com.banuba.sdk.output.FrameOutput
import com.banuba.sdk.output.SurfaceOutput
import com.banuba.sdk.frame.FramePixelBuffer

/**
 * FlutterBanubaArPlugin — Flutter plugin that wraps the Banuba AR SDK.
 *
 * Provides camera capture via Banuba's CameraDevice, AR effect loading,
 * and processed frame output via EventChannel. Frames are delivered as
 * RGBA byte arrays suitable for direct consumption or forwarding to a
 * live-streaming SDK.
 */
class FlutterBanubaArPlugin : FlutterPlugin, MethodChannel.MethodCallHandler,
    EventChannel.StreamHandler, ActivityAware {

    companion object {
        private const val TAG = "FlutterBanubaAR"
        private const val METHOD_CHANNEL = "flutter_banuba_ar"
        private const val FRAME_CHANNEL = "flutter_banuba_ar/frames"
    }

    // Flutter bindings
    private var methodChannel: MethodChannel? = null
    private var eventChannel: EventChannel? = null
    private var frameEventSink: EventChannel.EventSink? = null
    private var applicationContext: Context? = null
    private var activity: Activity? = null

    // Banuba SDK
    private var banubaPlayer: Player? = null
    private var cameraDevice: CameraDevice? = null
    private var cameraInput: CameraInput? = null
    private var frameOutput: FrameOutput? = null
    private var surfaceOutput: SurfaceOutput? = null
    private var dummySurfaceView: SurfaceView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isSdkInitialized = false
    private var isCapturing = false
    private var isPipelineReady = false
    private var currentLens = CameraDeviceConfigurator.LensSelector.FRONT
    private var nativeFrameCount = 0

    // ──────────────────────────────────────────────────────────────────────
    //  FlutterPlugin lifecycle
    // ──────────────────────────────────────────────────────────────────────

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        applicationContext = binding.applicationContext

        methodChannel = MethodChannel(binding.binaryMessenger, METHOD_CHANNEL)
        methodChannel?.setMethodCallHandler(this)

        eventChannel = EventChannel(binding.binaryMessenger, FRAME_CHANNEL)
        eventChannel?.setStreamHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        methodChannel?.setMethodCallHandler(null)
        methodChannel = null
        eventChannel?.setStreamHandler(null)
        eventChannel = null
        cleanup()
    }

    // ──────────────────────────────────────────────────────────────────────
    //  ActivityAware — needed for SurfaceView and CameraDevice
    // ──────────────────────────────────────────────────────────────────────

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivity() {
        activity = null
    }

    // ──────────────────────────────────────────────────────────────────────
    //  EventChannel.StreamHandler
    // ──────────────────────────────────────────────────────────────────────

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        Log.d(TAG, "Frame EventChannel: onListen — sink connected")
        frameEventSink = events
    }

    override fun onCancel(arguments: Any?) {
        Log.d(TAG, "Frame EventChannel: onCancel — sink disconnected")
        frameEventSink = null
    }

    // ──────────────────────────────────────────────────────────────────────
    //  MethodChannel dispatch
    // ──────────────────────────────────────────────────────────────────────

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "initializeBanuba" -> {
                val token = call.argument<String>("token")
                if (token == null) {
                    result.error("INVALID_ARG", "Token is required", null)
                    return
                }
                initializeBanuba(token, result)
            }
            "startCapture" -> startCapture(result)
            "stopCapture" -> stopCapture(result)
            "loadEffect" -> {
                val effectName = call.argument<String>("effectName") ?: ""
                loadEffect(effectName, result)
            }
            "switchCamera" -> switchCamera(result)
            "destroyBanuba" -> destroyBanuba(result)
            else -> result.notImplemented()
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Initialize Banuba SDK + create Player/Camera pipeline.
    //  A hidden 1x1 SurfaceView drives the Player's rendering loop.
    // ──────────────────────────────────────────────────────────────────────

    private fun initializeBanuba(token: String, result: MethodChannel.Result) {
        val ctx = applicationContext ?: run {
            result.error("NO_CONTEXT", "Application context is null", null)
            return
        }
        val act = activity ?: run {
            result.error("NO_ACTIVITY", "Activity is null", null)
            return
        }

        try {
            Log.d(TAG, "Initializing BanubaSdkManager...")
            BanubaSdkManager.initialize(ctx, token)
            isSdkInitialized = true

            Log.d(TAG, "Creating Player, CameraDevice, FrameOutput...")
            banubaPlayer = Player()
            cameraDevice = CameraDevice(ctx, act as LifecycleOwner)
            currentLens = CameraDeviceConfigurator.LensSelector.FRONT
            nativeFrameCount = 0

            frameOutput = FrameOutput(FrameOutput.IFramePixelBufferProvider { _, pb ->
                sendFrameToFlutter(pb)
            })

            cameraInput = CameraInput(cameraDevice!!)

            // Create a hidden 1x1 SurfaceView to provide a rendering surface.
            // The Player needs at least one SurfaceOutput to drive its render loop.
            Log.d(TAG, "Creating hidden SurfaceView for render loop...")
            dummySurfaceView = SurfaceView(act).apply {
                layoutParams = ViewGroup.LayoutParams(1, 1)
            }

            val contentView = act.window.decorView.findViewById<ViewGroup>(android.R.id.content)
            contentView.addView(dummySurfaceView)

            dummySurfaceView!!.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    Log.d(TAG, "Hidden surface CREATED — connecting pipeline")
                    try {
                        surfaceOutput = SurfaceOutput(holder)
                        banubaPlayer?.use(cameraInput!!, arrayOf(surfaceOutput!!, frameOutput!!))
                        isPipelineReady = true
                        Log.d(TAG, "Pipeline connected: Camera → Player → [SurfaceOutput + FrameOutput]")

                        // If capture was requested before surface was ready, start now
                        if (isCapturing) {
                            Log.d(TAG, "Capture was pending — starting player now")
                            cameraDevice?.start()
                            banubaPlayer?.play()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to connect pipeline: ${e.message}", e)
                    }
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    Log.d(TAG, "Hidden surface changed: ${width}x$height format=$format")
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    Log.d(TAG, "Hidden surface destroyed")
                    isPipelineReady = false
                }
            })

            Log.d(TAG, "Banuba init complete (waiting for surface callback)")
            result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize Banuba: ${e.message}", e)
            result.error("INIT_FAILED", e.message, e.stackTraceToString())
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Start camera capture + Banuba rendering
    // ──────────────────────────────────────────────────────────────────────

    private fun startCapture(result: MethodChannel.Result) {
        try {
            Log.d(TAG, "startCapture: pipelineReady=$isPipelineReady")
            isCapturing = true

            if (isPipelineReady) {
                cameraDevice?.start()
                banubaPlayer?.play()
                Log.d(TAG, "Capture started immediately")
            } else {
                Log.d(TAG, "Capture deferred — waiting for surface")
            }
            result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start capture: ${e.message}", e)
            result.error("START_FAILED", e.message, null)
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Stop camera capture
    // ──────────────────────────────────────────────────────────────────────

    private fun stopCapture(result: MethodChannel.Result) {
        try {
            Log.d(TAG, "Stopping capture...")
            isCapturing = false
            banubaPlayer?.pause()
            cameraDevice?.stop()
            Log.d(TAG, "Capture stopped")
            result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop capture: ${e.message}", e)
            result.error("STOP_FAILED", e.message, null)
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Load / unload a Banuba AR effect
    // ──────────────────────────────────────────────────────────────────────

    private fun loadEffect(effectName: String, result: MethodChannel.Result) {
        try {
            if (effectName.isEmpty() || effectName == "None") {
                Log.d(TAG, "Unloading effect")
                banubaPlayer?.loadAsync("")
            } else {
                Log.d(TAG, "Loading effect: $effectName")
                banubaPlayer?.loadAsync("effects/$effectName")
            }
            result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load effect: ${e.message}", e)
            result.success(true) // Non-fatal
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Switch front / back camera
    // ──────────────────────────────────────────────────────────────────────

    private fun switchCamera(result: MethodChannel.Result) {
        try {
            currentLens = if (currentLens == CameraDeviceConfigurator.LensSelector.FRONT)
                CameraDeviceConfigurator.LensSelector.BACK
            else
                CameraDeviceConfigurator.LensSelector.FRONT

            cameraDevice?.configurator
                ?.setLens(currentLens)
                ?.commit()

            Log.d(TAG, "Camera switched to $currentLens")
            result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to switch camera: ${e.message}", e)
            result.error("SWITCH_FAILED", e.message, null)
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Destroy Banuba pipeline and release resources
    // ──────────────────────────────────────────────────────────────────────

    private fun destroyBanuba(result: MethodChannel.Result) {
        try {
            Log.d(TAG, "Destroying Banuba pipeline...")
            cleanup()
            Log.d(TAG, "Banuba pipeline destroyed")
            result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to destroy Banuba: ${e.message}", e)
            result.error("DESTROY_FAILED", e.message, null)
        }
    }

    private fun cleanup() {
        isCapturing = false
        isPipelineReady = false
        banubaPlayer?.pause()
        cameraDevice?.stop()

        // Remove hidden SurfaceView
        dummySurfaceView?.let { sv ->
            (sv.parent as? ViewGroup)?.removeView(sv)
        }
        dummySurfaceView = null

        surfaceOutput?.close()
        surfaceOutput = null
        cameraDevice?.close()
        banubaPlayer?.close()
        banubaPlayer = null
        cameraDevice = null
        cameraInput = null
        frameOutput = null
        isSdkInitialized = false
        nativeFrameCount = 0
        frameEventSink = null
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Send a Banuba-processed RGBA frame to Flutter via EventChannel.
    // ──────────────────────────────────────────────────────────────────────

    private fun sendFrameToFlutter(pb: FramePixelBuffer) {
        nativeFrameCount++

        if (!isCapturing) return
        val sink = frameEventSink ?: return

        val buffer = pb.buffer
        val pixelData = ByteArray(buffer.remaining())
        buffer.get(pixelData)

        val width = pb.bytesPerRow / pb.bytesPerPixel
        val height = pb.height

        val frameMap = HashMap<String, Any>()
        frameMap["data"] = pixelData
        frameMap["width"] = width
        frameMap["height"] = height
        frameMap["format"] = "rgba"
        frameMap["timestamp"] = System.currentTimeMillis()

        mainHandler.post {
            try {
                sink.success(frameMap)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to send frame to Flutter: ${e.message}")
            }
        }
    }
}
