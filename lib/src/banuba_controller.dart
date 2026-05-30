import 'dart:async';
import 'package:flutter/services.dart';
import 'banuba_frame.dart';

/// Controller for the Banuba augmented reality engine.
///
/// Provides camera capture, AR effect loading/unloading, camera switching,
/// and a stream of AR-processed frames via [frameStream].
///
/// Usage:
/// ```dart
/// final banuba = BanubaARController();
/// await banuba.initialize(token: 'YOUR_CLIENT_TOKEN');
/// await banuba.startCapture();
/// banuba.frameStream.listen((frame) {
///   // Use frame.data, frame.width, frame.height
/// });
/// await banuba.loadEffect('my_effect');
/// ```
class BanubaARController {
  static const _channel = MethodChannel('flutter_banuba_ar');
  static const _frameChannel = EventChannel('flutter_banuba_ar/frames');

  StreamSubscription? _frameSub;
  final _frameController = StreamController<BanubaFrame>.broadcast();
  bool _initialized = false;

  /// Stream of AR-processed frames.
  ///
  /// Frames are RGBA on Android and BGRA on iOS. Use [BanubaFrame.format]
  /// to determine the pixel format.
  Stream<BanubaFrame> get frameStream => _frameController.stream;

  /// Whether the Banuba SDK has been initialized.
  bool get isInitialized => _initialized;

  /// Initialize the Banuba engine with your client token.
  ///
  /// Must be called before any other method. Returns `true` if successful.
  /// Get your client token from https://www.banuba.com/
  Future<bool> initialize({required String token}) async {
    final result = await _channel.invokeMethod<bool>(
      'initializeBanuba',
      {'token': token},
    );
    _initialized = result ?? false;
    return _initialized;
  }

  /// Start camera capture and begin receiving processed frames via [frameStream].
  ///
  /// The camera opens in front-facing mode by default. Use [switchCamera]
  /// to toggle between front and back.
  Future<void> startCapture() async {
    _frameSub?.cancel();
    _frameSub = _frameChannel.receiveBroadcastStream().listen(
      (event) {
        if (event is Map) {
          _frameController.add(BanubaFrame.fromMap(event));
        }
      },
      onError: (e) => _frameController.addError(e),
    );
    await _channel.invokeMethod('startCapture');
  }

  /// Stop camera capture and frame delivery.
  Future<void> stopCapture() async {
    _frameSub?.cancel();
    _frameSub = null;
    await _channel.invokeMethod('stopCapture');
  }

  /// Load a Banuba AR effect by name.
  ///
  /// [effectName] is the name of the effect folder inside your
  /// `effects/` directory, e.g. `'TrollGrandma'`.
  ///
  /// Pass `null` or `'None'` to clear the current effect.
  Future<void> loadEffect(String? effectName) async {
    await _channel.invokeMethod('loadEffect', {
      'effectName': effectName ?? 'None',
    });
  }

  /// Clear the current AR effect.
  Future<void> clearEffect() => loadEffect(null);

  /// Switch between front and back camera.
  Future<void> switchCamera() async {
    await _channel.invokeMethod('switchCamera');
  }

  /// Fully release all Banuba resources.
  ///
  /// After calling this, the controller cannot be used again without
  /// calling [initialize] first.
  Future<void> dispose() async {
    _frameSub?.cancel();
    _frameSub = null;
    await _frameController.close();
    try {
      await _channel.invokeMethod('destroyBanuba');
    } catch (_) {}
    _initialized = false;
  }
}
