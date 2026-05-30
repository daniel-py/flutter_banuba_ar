import Flutter
import UIKit
import BNBSdkApi
import BNBSdkCore

/// FlutterBanubaArPlugin — Flutter plugin wrapping the Banuba AR SDK.
///
/// Provides camera capture via Banuba's CameraDevice, AR effect loading,
/// and processed frame output via EventChannel. Frames are delivered as
/// BGRA byte arrays suitable for direct consumption or forwarding to a
/// live-streaming SDK.
public class FlutterBanubaArPlugin: NSObject, FlutterPlugin, FlutterStreamHandler {

    // Flutter bindings
    private var methodChannel: FlutterMethodChannel?
    private var eventChannel: FlutterEventChannel?
    var frameEventSink: FlutterEventSink?

    // Banuba SDK
    private var banubaPlayer: Player?
    private var cameraDevice: CameraDevice?
    private var pixelBufferOutput: PixelBuffer?
    private var isCapturing = false
    private var isSdkInitialized = false
    private var nativeFrameCount = 0

    // ──────────────────────────────────────────────────────────────────────
    //  Plugin registration
    // ──────────────────────────────────────────────────────────────────────

    public static func register(with registrar: FlutterPluginRegistrar) {
        let instance = FlutterBanubaArPlugin()

        instance.methodChannel = FlutterMethodChannel(
            name: "flutter_banuba_ar",
            binaryMessenger: registrar.messenger()
        )
        instance.methodChannel?.setMethodCallHandler(instance.handle)

        instance.eventChannel = FlutterEventChannel(
            name: "flutter_banuba_ar/frames",
            binaryMessenger: registrar.messenger()
        )
        instance.eventChannel?.setStreamHandler(instance)

        registrar.addMethodCallDelegate(instance, channel: instance.methodChannel!)
    }

    // ──────────────────────────────────────────────────────────────────────
    //  FlutterStreamHandler
    // ──────────────────────────────────────────────────────────────────────

    public func onListen(withArguments arguments: Any?, eventSink events: @escaping FlutterEventSink) -> FlutterError? {
        NSLog("[FlutterBanubaAR] Frame EventChannel: onListen")
        frameEventSink = events
        return nil
    }

    public func onCancel(withArguments arguments: Any?) -> FlutterError? {
        NSLog("[FlutterBanubaAR] Frame EventChannel: onCancel")
        frameEventSink = nil
        return nil
    }

    // ──────────────────────────────────────────────────────────────────────
    //  MethodChannel dispatch
    // ──────────────────────────────────────────────────────────────────────

    public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
        switch call.method {
        case "initializeBanuba":
            guard let args = call.arguments as? [String: Any],
                  let token = args["token"] as? String else {
                result(FlutterError(code: "INVALID_ARG", message: "Token is required", details: nil))
                return
            }
            initializeBanuba(token: token, result: result)
        case "startCapture":
            startCapture(result: result)
        case "stopCapture":
            stopCapture(result: result)
        case "loadEffect":
            let effectName = (call.arguments as? [String: Any])?["effectName"] as? String ?? ""
            loadEffect(effectName: effectName, result: result)
        case "switchCamera":
            switchCamera(result: result)
        case "destroyBanuba":
            destroyBanuba(result: result)
        default:
            result(FlutterMethodNotImplemented)
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Initialize Banuba SDK + Player/Camera pipeline
    // ──────────────────────────────────────────────────────────────────────

    private func initializeBanuba(token: String, result: @escaping FlutterResult) {
        do {
            NSLog("[FlutterBanubaAR] Initializing BanubaSdkManager...")
            BanubaSdkManager.initialize(
                resourcePath: [Bundle.main.bundlePath + "/effects", Bundle.main.bundlePath],
                clientTokenString: token
            )
            isSdkInitialized = true

            NSLog("[FlutterBanubaAR] Creating Player, CameraDevice, PixelBuffer output...")
            banubaPlayer = Player()
            cameraDevice = CameraDevice(
                cameraMode: .FrontCameraSession,
                captureSessionPreset: .hd1280x720
            )

            // PixelBuffer output delivers processed CVPixelBuffer frames via callback
            pixelBufferOutput = PixelBuffer(onPresent: { [weak self] pixelBuffer in
                guard let self = self, let pb = pixelBuffer else { return }
                self.sendFrameToFlutter(pixelBuffer: pb)
            })

            NSLog("[FlutterBanubaAR] Connecting pipeline: Camera → Player → PixelBuffer")
            let cameraInput = Camera(cameraDevice: cameraDevice!)
            banubaPlayer?.use(input: cameraInput, outputs: [pixelBufferOutput!])

            NSLog("[FlutterBanubaAR] Pipeline initialized successfully")
            result(true)
        } catch {
            NSLog("[FlutterBanubaAR] Failed to initialize: \(error)")
            result(FlutterError(code: "INIT_FAILED", message: error.localizedDescription, details: nil))
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Start/Stop Capture
    // ──────────────────────────────────────────────────────────────────────

    private func startCapture(result: @escaping FlutterResult) {
        NSLog("[FlutterBanubaAR] Starting capture...")
        isCapturing = true
        nativeFrameCount = 0
        cameraDevice?.start()
        banubaPlayer?.play()
        NSLog("[FlutterBanubaAR] Capture started")
        result(true)
    }

    private func stopCapture(result: @escaping FlutterResult) {
        NSLog("[FlutterBanubaAR] Stopping capture...")
        isCapturing = false
        banubaPlayer?.pause()
        cameraDevice?.stop()
        NSLog("[FlutterBanubaAR] Capture stopped")
        result(true)
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Load Effect
    // ──────────────────────────────────────────────────────────────────────

    private func loadEffect(effectName: String, result: @escaping FlutterResult) {
        if effectName.isEmpty || effectName == "None" {
            NSLog("[FlutterBanubaAR] Unloading effect")
            banubaPlayer?.load(effect: "")
        } else {
            NSLog("[FlutterBanubaAR] Loading effect: \(effectName)")
            banubaPlayer?.load(effect: effectName)
        }
        result(true)
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Switch Camera
    // ──────────────────────────────────────────────────────────────────────

    private func switchCamera(result: @escaping FlutterResult) {
        NSLog("[FlutterBanubaAR] Switching camera...")
        cameraDevice?.switchMode()
        NSLog("[FlutterBanubaAR] Camera switched")
        result(true)
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Destroy
    // ──────────────────────────────────────────────────────────────────────

    private func destroyBanuba(result: @escaping FlutterResult) {
        NSLog("[FlutterBanubaAR] Destroying pipeline...")
        isCapturing = false
        banubaPlayer?.stop()
        cameraDevice?.stop()
        banubaPlayer = nil
        cameraDevice = nil
        pixelBufferOutput = nil
        isSdkInitialized = false
        NSLog("[FlutterBanubaAR] Pipeline destroyed")
        result(true)
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Send Frame to Flutter via EventChannel
    // ──────────────────────────────────────────────────────────────────────

    private func sendFrameToFlutter(pixelBuffer: CVPixelBuffer) {
        guard isCapturing, let sink = frameEventSink else { return }

        nativeFrameCount += 1

        CVPixelBufferLockBaseAddress(pixelBuffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pixelBuffer, .readOnly) }

        guard let baseAddress = CVPixelBufferGetBaseAddress(pixelBuffer) else { return }

        let width = CVPixelBufferGetWidth(pixelBuffer)
        let height = CVPixelBufferGetHeight(pixelBuffer)
        let bytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer)
        let totalBytes = bytesPerRow * height

        let data = FlutterStandardTypedData(bytes: Data(bytes: baseAddress, count: totalBytes))

        if nativeFrameCount <= 3 || nativeFrameCount % 200 == 0 {
            NSLog("[FlutterBanubaAR] Frame #\(nativeFrameCount): \(width)x\(height), bytes=\(totalBytes)")
        }

        DispatchQueue.main.async {
            sink([
                "data": data,
                "width": width,
                "height": height,
                "format": "bgra",
                "timestamp": Int64(Date().timeIntervalSince1970 * 1000)
            ])
        }
    }
}
