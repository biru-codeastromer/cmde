# AlemnoMarkerScanner

Android React Native app that detects and extracts a custom **Marker 1**
from a live camera feed, captures 20 valid markers and shows them in a
gallery.

The detection runs entirely in a custom Java native module (no OpenCV
dependency) so the build is self-contained and reliable. The pipeline is
also extracted into a pure-Java class (`MarkerPipeline`) so it can be
unit-tested on a plain JVM against any image set without booting Android.

## Marker 1 — what gets detected

Marker 1 (per the assignment spec, 140-unit grid):

| Element        | Size           | Position                                        |
|----------------|----------------|-------------------------------------------------|
| Outer border   | 15 units thick | All 4 sides, solid black                        |
| Inner area     | 110 × 110      | White (or any drawing — see test images)        |
| Anchor square  | 20 × 20        | Inside the inner area, offset 20 from inner TL  |

The anchor square in exactly **one corner** of the inner area is what
makes the marker rotationally asymmetric and lets us recover orientation.

Reference renders live in [`reference_images/`](reference_images/):

- `marker1_reference.png` (clean 500×500)
- `marker1_0deg.png`, `marker1_90deg.png`, `marker1_180deg.png`, `marker1_270deg.png`

## Architecture

```
AlemnoMarkerScanner/
├── android/app/src/main/java/com/alemnomarkerscanner/
│   ├── MarkerDetectorModule.java   - RN bridge: detectAndExtract(path)
│   ├── MarkerDetectorPackage.java  - Registers the module with RN
│   └── MarkerPipeline.java         - Pure-Java detection pipeline
├── src/
│   ├── App.tsx                     - Stack navigator
│   ├── modules/MarkerDetector.ts   - TS wrapper for the native module
│   ├── screens/ScannerScreen.tsx   - Camera + capture loop
│   ├── screens/ResultsScreen.tsx   - 4-column 20-image grid
│   ├── screens/ViewerScreen.tsx    - Full-screen marker preview
│   └── utils/imageUtils.ts         - URI helpers, dummy marker
├── reference_images/               - Marker 1 reference PNGs
├── docs/Approach.md                - Algorithm write-up (also exported as PDF)
└── README.md
```

### Detection pipeline (6 steps, see `MarkerPipeline.java`)

1. **Preprocess** — grayscale, 5×5 Gaussian blur, **Otsu** ∪ adaptive
   threshold (so thick uniform borders are captured cleanly), 3×3
   morphological closing × 2.
2. **Contour discovery** — 4-connected component labeling, reject by
   area, aspect, or convexity. Boundary trace + Andrew monotone-chain
   convex hull + Ramer-Douglas-Peucker (ε = 0.02 · perim) reduces the
   shape to a polygon. Keep only quadrilaterals.
3. **Border check** — perspective-warp the quad to a 420×420 canonical,
   require ≥ 55% of the outer 10% to be dark (< 100).
4. **Anchor check** — examine the 4 inner corners. Exactly one must
   contain a square-ish dark blob whose width is 30–70% of the corner
   zone, aspect ratio 0.65–1.55, fill density > 60%, and that does not
   touch the zone edge (rejecting oversized centered/border-touching
   squares).
5. **Orientation correction** — the corner that holds the anchor
   determines the rotation needed to bring the marker upright (TL → 0°,
   TR → 90° CCW, BR → 180°, BL → 90° CW).
6. **Resize & save** — bilinear resize the corrected 420×420 to exactly
   300 × 300, save as PNG into the app cache and return the path.

### Why no OpenCV?

`react-native-opencv3` is unmaintained and breaks on RN 0.7x; building
the OpenCV Android SDK would also balloon the APK size. The pure-Java
implementation is small (~1 KLoC), fast enough on real hardware
(~50–200 ms per frame at 720 px working size) and trivially testable on
a plain JVM.

## Prerequisites

| Tool          | Version                       |
|---------------|-------------------------------|
| Node          | ≥ 18 (developed on v22.12.0)  |
| JDK           | 17                            |
| Android SDK   | platform-android-34, build-tools 34.0.0 |
| Android NDK   | 25.1.8937393                  |

The repo has `android/local.properties` pointing at
`/home/ubuntu/android-sdk` for convenience — change it to your own SDK
location, or set `ANDROID_HOME` and delete the file.

## Run in development

```bash
cd AlemnoMarkerScanner
npm install --legacy-peer-deps
npx react-native start &        # Metro
npx react-native run-android    # in another terminal, with a device/emulator attached
```

## Build a debug APK

```bash
cd AlemnoMarkerScanner
npm install --legacy-peer-deps  # only the first time
cd android
./gradlew assembleDebug
```

The APK lands at `android/app/build/outputs/apk/debug/app-debug.apk`.
The build is multi-ABI (arm64-v8a, armeabi-v7a, x86, x86_64); a
release/single-ABI build will be considerably smaller.

## Run the JVM detection tests

The detection logic is fully testable without Android. The
`marker_test_runner` harness loads each provided test image, runs the
pure-Java pipeline and reports pass/fail.

```bash
# After unpacking the assignment images into:
#   ~/marker_test_images/Alemeno Frontend Assignment Marker Images/Marker1-TestImages/
#       Correct Marker Images/*.jpg
#       Incorrect Marker Images/*.jpg

cp android/app/src/main/java/com/alemnomarkerscanner/MarkerPipeline.java /tmp/runner/src/com/alemnomarkerscanner/
javac -d /tmp/runner/out /tmp/runner/src/com/alemnomarkerscanner/*.java
java -cp /tmp/runner/out com.alemnomarkerscanner.TestRunner
```

Expected output on the supplied test set:

```
Correct images detected:    3 / 3
Incorrect images rejected:  4 / 4
```

## Camera & capture details

- Back camera, photo mode, format chosen with
  `useCameraFormat(device, [{photoResolution: {width: 2560, height: 2560}}])`
  (the closest ≥2000 ≤3000 square format the device supports).
- A `setInterval` triggers `Camera.takePhoto({...})` every 600 ms while
  the screen is mounted; the photo path is handed to the native module.
- On a successful detection: brief green flash overlay, 40 ms haptic
  buzz, increment counter. After 20 detections the app navigates to the
  results screen automatically.
- A "Skip (Dev)" button populates the gallery with 20 placeholder white
  images for UI-only testing without printed markers.

## Troubleshooting

- **"Native module not linked" warning at startup** — make sure
  `MarkerDetectorPackage()` is added in `MainApplication.kt`'s
  `getPackages()`.
- **Camera shows but no detections** — point at a printed Marker 1 (the
  reference renders live in `reference_images/`); make sure the entire
  marker is inside the on-screen reticle, well lit and roughly centered.
- **Permission denied** — uninstall + reinstall, or grant Camera in
  system settings.
