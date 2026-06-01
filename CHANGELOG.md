## 0.1.2

* Fix: `CameraDevice` constructor type mismatch on Android. Cast `Activity` to `LifecycleOwner`.

## 0.1.1

* Fix: Banuba Maven repository now injects into root project so consuming apps can resolve `com.banuba.sdk` dependencies without manual repo setup

## 0.1.0

* Initial release
* Camera capture via Banuba CameraDevice (Android & iOS)
* AR effect loading/switching by name
* Processed frame output via EventChannel stream
* Front/back camera switching
* Hidden SurfaceView pipeline for headless rendering (Android)
* PixelBuffer output for efficient frame delivery (iOS)
