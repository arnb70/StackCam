# StackCam

**StackCam** is an offline-first Android computational camera app for **focus bracketing, native C++ focus stacking, interactive post-capture refocusing, and selective depth-of-field editing**, built with Camera2, OpenCV NDK, and Jetpack Compose.

[![Download Latest APK](https://img.shields.io/badge/Download-Latest%20APK-E0FFC2?style=for-the-badge&logo=android&logoColor=064734&labelColor=064734)](https://github.com/arnb70/StackCam/releases/latest)

![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029--35)-064734?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-064734?style=flat-square)
![NDK](https://img.shields.io/badge/NDK-OpenCV%204.13.0%20C%2B%2B17-064734?style=flat-square)
![Export](https://img.shields.io/badge/Export-HEIF%20%7C%2016--bit%20DNG%20%7C%20Rack%20MP4-064734?style=flat-square)

## Key Features

### Pro Camera2 Capture Engine
- **Fast Focus-Bracket Burst**: Pipelined `captureBurst` focus sweeps with `TEMPLATE_MANUAL` fast ISP mode and asynchronous RAM-buffered encoding so 7-frame bursts finish capturing in under a second.
- **Continuous 0.6x–10x Zoom with Physical Lens Swapping**: Pinch or scrub smoothly across ultrawide (`0.6x`), main (`1x`), and optical telephoto/telemacro (`3x`) lenses up to `10x` digital zoom with anti-thrash hysteresis and zoom-aware tap-to-focus.
- **Zero-Blink Continuous Macro Torch & Flash**: Holds steady LED illumination across the entire focus-stack burst for uniform exposure and white balance on every frame.
- **Manual Exposure & Telemetry**: Tactile ISO and Shutter Speed strips, HDR toggle, live histogram, 120 FPS gimbal-lock-free horizon level line (auto-fading on flat-lay macro shots), and IMU motion tracking.

### Interactive Refocus & Selective-Depth Editor
- **Dual-Thumb Focus Bracketing Bar**: Slide both knurled thumbs to pick either a single sharp plane or any custom depth slice (`startIdx..endIdx`), keeping your chosen subject tack-sharp while leaving foreground and background naturally blurred.
- **Instant Tap-to-Refocus (< 16 ms)**: Pre-cached in-memory preview frames and an O(1) precomputed focus-index map snap focus to any tapped depth immediately.
- **100% Offline Auto Subject**: Bundled on-device ML Kit (`segmentation-selfie` + `object-detection`) measures the subject's optical depth span from the focus map and snaps the Dual-Thumb Bracketing Bar automatically—zero cloud calls, works in Airplane Mode.
- **Live Focus Peaking (`Peak`)**: Real-time sharp-edge overlay in both `Refocus` and `All-in-Focus` tabs (never baked into exports).

### Modern Formats & Smart RAW Storage
- **HEIF (`.heic`) + 16-bit DNG + Rack MP4**:
  - **HEIF** via Jetpack `HeifWriter` (`1.2.0-alpha01`) for compact, high-quality 8/10-bit exports (~40–50% smaller than JPEG).
  - **Refocus & Merged DNG**: Export untouched single-frame Bayer `.dng`s or selective-focus / all-in-focus 16-bit Linear DNGs ready for Adobe Lightroom Mobile and Snapseed.
  - **Rack Focus MP4**: Smooth 30 FPS ping-pong focus-rack videos encoded via `MediaCodec` (`COLOR_FormatSurface`).
- **Smart RAW Storage Management**: Star-lock favorite sessions, one-tap **Compact Session** (keep merged DNG or compact to HEIF/Refocus-only), and configurable RAW cache size/age auto-pruning.

### Tactile Hardware-Camera UI & Haptics
- **Solid-Flat + 3D Tactile Design**: Bounded viewfinder (zero HUD bleed), knurled vernier dual-thumb sliders, dotted frames slider, layered physical shutter button, and dedicated `SettingsScreen`.
- **7 System Day/Night Duotone Palettes**: *Forest & Leaf*, *Cherry & Alabaster*, *Midnight Indigo & Vanilla*, *Plum & Milk*, *Orange & Milk*, *Wine Red & Light Sand*, and *Royal Blue & Light Cream*—automatically following Android System Day/Night mode.
- **X-Axis Linear Motor Haptics (`StackHaptics`)**: Tuned `VibrationEffect.Composition` mechanical detents, end-stop thuds, focus-lock ticks, burst shutter clicks, and horizon-level snaps.

## Tech Stack

| Layer | Technology |
| :--- | :--- |
| **UI & Design System** | Jetpack Compose (Material 3), Custom Canvas Controls, Adaptive Vector Icon |
| **Camera & Sensors** | Android Camera2 API, `TYPE_GAME_ROTATION_VECTOR` IMU + Horizon Level |
| **Native Stacking & RAW** | C++17 (Android NDK / CMake / Ninja), OpenCV 4.13.0, Custom 16-bit Linear DNG Writer |
| **Media Export** | `androidx.heifwriter:heifwriter:1.2.0-alpha01`, `MediaCodec` (`COLOR_FormatSurface`) + `MediaMuxer` |
| **Offline Local AI** | Bundled ML Kit `segmentation-selfie` & `object-detection` (100% on-device) |

## Project Structure

```text
app/src/main/
├── AndroidManifest.xml
├── assets/models/
│   └── README.txt
├── cpp/
│   ├── CMakeLists.txt
│   ├── linear_dng_writer.cpp
│   └── stacking_engine.cpp
├── java/com/arnab/stackcam/
│   ├── MainActivity.kt
│   ├── NativeStacker.kt
│   ├── StackCamApp.kt
│   ├── StackCamViewModel.kt
│   ├── ai/
│   │   ├── AiMergeEngine.kt
│   │   └── RefocusAutoSubject.kt
│   ├── camera/
│   │   ├── CalibrationManager.kt
│   │   ├── Camera2BracketingManager.kt
│   │   ├── FocusPeakingProcessor.kt
│   │   ├── FrameSensorMetadata.kt
│   │   ├── ImuMotionTracker.kt
│   │   ├── SensorProfile.kt
│   │   └── YuvFrameBuffer.kt
│   ├── storage/
│   │   ├── FocusRackVideoExporter.kt
│   │   ├── GallerySaver.kt
│   │   ├── HeifEncoder.kt
│   │   ├── RawStorageManager.kt
│   │   ├── SessionStore.kt
│   │   └── StackPrefs.kt
│   ├── ui/
│   │   ├── CameraPreview.kt
│   │   ├── ProControls.kt
│   │   ├── SessionViewerScreen.kt
│   │   ├── SettingsScreen.kt
│   │   ├── StackCamScreen.kt
│   │   ├── StackHaptics.kt
│   │   └── theme/
│   │       ├── SurfaceStyles.kt
│   │       └── Theme.kt
│   └── util/
│       ├── CrashLogger.kt
│       └── DeviceTier.kt
└── res/
    ├── drawable/
    │   ├── ic_launcher_background.xml
    │   ├── ic_launcher_foreground.xml
    │   └── ic_launcher_monochrome.xml
    ├── mipmap-anydpi-v26/
    │   ├── ic_launcher.xml
    │   └── ic_launcher_round.xml
    ├── values/
    │   ├── strings.xml
    │   └── themes.xml
    └── xml/
        └── file_paths.xml
```

## Building from Source

### Prerequisites
- Android Studio Ladybug+ / JDK 17
- Android SDK 35 (`compileSdk = 35`, `minSdk = 29`)
- Android NDK + CMake `3.22.1` + Ninja (`arm64-v8a`)

### Build & Install
```bash
git clone https://github.com/arnb70/StackCam.git
cd StackCam
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Hardware Reference
Primary development and optical tuning target: **iQOO 12** (Snapdragon 8 Gen 3, 16 GB RAM, OriginOS 7) — `0.6x` 15mm f/2.0 AF ultrawide, `1x` 23mm f/1.68 OIS main, `3x` 70mm f/2.57 OIS telemacro. Compatible with any `arm64-v8a` Android device supporting Camera2 `FULL` / `LEVEL_3` manual focus (`CONTROL_AF_MODE_OFF` + `LENS_FOCUS_DISTANCE`).
