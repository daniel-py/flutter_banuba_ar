/// Flutter plugin for the Banuba augmented reality SDK.
///
/// Provides camera capture, AR effect loading, and processed frame output.
///
/// ```dart
/// import 'package:flutter_banuba_ar/flutter_banuba_ar.dart';
///
/// final banuba = BanubaARController();
/// await banuba.initialize(token: 'YOUR_TOKEN');
/// await banuba.startCapture();
/// await banuba.loadEffect('my_effect');
/// ```
library flutter_banuba_ar;

export 'src/banuba_controller.dart';
export 'src/banuba_frame.dart';
