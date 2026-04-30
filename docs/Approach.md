# AlemnoMarkerScanner — Approach

## 1. Marker choice

**Marker 1** was used — a square with a thick black border and a single
small black anchor square in one inner corner. It is dramatically
simpler to detect than alternatives:

- One square contour vs. multiple keypoints — a single 4-vertex
  polygon approximation reaches reliable detection without expensive
  feature matching.
- Single rotational anchor — the corner holding the anchor uniquely
  encodes orientation in 90° steps, so the rotation correction is one
  table lookup once the corner is identified.
- Strong validation handles — the four corners can be checked
  independently; a "wrong" marker (oversized, centered, missing
  anchor) fails by counting the number of corners that satisfy the
  geometric constraints.

## 2. Detection algorithm

The pipeline is implemented in [`MarkerPipeline.java`](../android/app/src/main/java/com/alemnomarkerscanner/MarkerPipeline.java)
and exposed to React Native through [`MarkerDetectorModule.java`](../android/app/src/main/java/com/alemnomarkerscanner/MarkerDetectorModule.java).
The whole algorithm is pure Java — no OpenCV dependency.

### Step 1 — Preprocess

Grayscale → separable 5×5 Gaussian blur (σ ≈ 1.5) → binary mask.

The spec recommended adaptive thresholding (block 11, C 2). On the
provided test images this produced **thin edge ribbons only**: the
thick uniform black marker border has a near-constant local mean, so
`v < mean − C` is false in the interior of the border. The fix: union
the adaptive output with an **Otsu** global threshold. The Otsu pass
captures the thick border as a single solid ring; the adaptive pass
keeps fine detail (thin pig outlines, anchor squares, etc.). 3×3
morphological closing × 2 (`dilate ∘ erode`) plugs hairline gaps.

### Step 2 — Contour discovery

- **4-connected component labeling** (iterative flood-fill with a
  growable queue, no recursion) gives every connected blob with
  bounding box and pixel area.
- Reject blobs whose area is < 1500 px on the working image (720 px
  longest side) or > 90% of the frame, or whose bbox aspect is outside
  [0.75, 1.33].
- **Boundary trace** = pixels with at least one background neighbour.
- **Andrew monotone-chain convex hull** of the boundary points.
- **Ramer-Douglas-Peucker** simplification with ε = 0.02 × perimeter.
  Hull is a closed loop, so the implementation splits at the
  furthest-apart antipodal pair, runs RDP on each arc, and re-unions
  the kept vertices.
- Keep the candidate only if the simplification leaves exactly **4
  convex vertices**.

### Step 3 — Perspective correction

- Order the 4 vertices as TL/TR/BR/BL using the (x+y) sum and (x−y)
  diff trick.
- Solve the 8-DOF homography by Gaussian elimination with partial
  pivoting (the 8×9 augmented system is small enough that no library
  is needed).
- Inverse-warp the source into a 420×420 canonical square via
  bilinear sampling.

### Step 4 — Border darkness check

In the warped canonical, ≥ 55% of pixels in the outer 10% must be
darker than 100. We use a fraction-of-dark-pixels metric instead of a
mean: it is robust to anti-aliased border edges and to slight quad
mis-alignment.

### Step 5 — Anchor validation

Inside the inner area, four corner zones (each 40% × 40% of the inner
side) are inspected.

For each zone we threshold at 100, label connected blobs, and accept
the zone as containing an anchor when **all** of the following hold for
some blob:

- bbox width and height are 30–70% of the zone side (rejects both
  pen-tip outlines and oversized squares);
- aspect ratio is in [0.65, 1.55];
- the blob does not touch any edge of the zone (rejects squares that
  overlap the marker border or extend across the inner area);
- pixel density inside the bbox is > 60% (rejects open shapes /
  outlines / drawing fragments).

A valid Marker 1 has **exactly one** corner zone matching. Centered
anchor squares (TestImage5) match no zone; oversized squares
(TestImage4, 6, 7) touch at least one zone edge and fail the
"non-touching" check.

### Step 6 — Orientation correction & resize

The matching corner index → rotation:

| Anchor in   | Apply         |
|-------------|---------------|
| Top-left    | 0°            |
| Top-right   | 90° CCW       |
| Bottom-right| 180°          |
| Bottom-left | 90° CW        |

The 420 × 420 image is rotated, then bilinear-resized to the required
300 × 300 PNG and written to the app cache.

## 3. False-positive prevention

The four checks act as orthogonal sieves:

| Wrong marker style                      | Caught by                   |
|-----------------------------------------|-----------------------------|
| Non-quadrilateral / non-convex shape    | RDP + convexity (Step 2)    |
| Square but no thick black border        | Border darkness (Step 3)    |
| Centered black square (TestImage5)      | Zero corner zones match     |
| Oversized square touching the border    | "Non-touching" rule fails   |
| Multiple inner squares / busy decoration| > 1 corner zone matches     |
| Thin-stroke shape that happens to fit   | Density > 60% fails         |

This was verified on the provided test set: **3/3 correct images
detected, 4/4 incorrect images rejected** (see `marker_test_runner`).

## 4. Performance

- Processing happens on a dedicated single-thread `ExecutorService` in
  the native module; the JS thread, the camera thread and the React
  Native bridge are never blocked.
- Photos are taken on a 600 ms cadence with `Camera.takePhoto`. The
  capture loop is single-flight (`inFlight` ref) — if a frame is still
  being processed the next tick is skipped.
- Inside the pipeline, the input image is downscaled so the longest
  side is ≤ 720 px before the heavy work begins. Adaptive threshold
  uses an integral image (constant per-pixel cost). Connected
  components, hull and RDP all operate on small candidate sets after
  the area/aspect filters, not the full frame.
- Empirically the JVM run on the test images takes 30–200 ms per
  image; on Android with ART-optimised code the budget is comparable.

## 5. Tech stack rationale

- **React Native CLI** (not Expo) — the assignment requires a native
  module, which Expo's managed workflow does not allow without
  ejecting.
- **react-native-vision-camera v4** — first-class photo support,
  format selection by resolution, no deprecated camera2 boilerplate.
- **Custom native module instead of `react-native-opencv3`** — that
  package has not been updated for RN 0.7x and pulls a ~50 MB OpenCV
  SDK. The custom Java pipeline is ~1 KLoC, has zero external
  dependencies, and is straightforward to test on a plain JVM.
- **Pure-Java pipeline** — `MarkerPipeline.java` has no Android
  imports, so the same code that runs on the device runs in
  `marker_test_runner` against `BufferedImage` for offline validation.
- **react-navigation native-stack** — minimal navigation surface; just
  Scanner → Results → Viewer.
- **react-native-fs** — only used for tiny file-path utilities; the
  native module writes the marker PNG directly via `Bitmap.compress`.

## 6. Limitations & possible improvements

- **Dual threshold cost**. Otsu + adaptive doubles the threshold work.
  A learned switch ("use Otsu when the histogram is bimodal, else
  adaptive") would save 5–15 ms.
- **Capture cadence**. 600 ms between photos is conservative; a
  worklet-based frame processor could detect at 15+ FPS but requires
  full `react-native-worklets-core` integration including their JNI
  setup.
- **Stability of the corner ordering**. For marker tilts > 30° the
  sum/diff trick can mis-order corners. A small refinement step
  (re-order using the longest edge + dominant orientation) would help.
- **Real-world lighting**. Strong shadows that cross the marker can
  break the thresholding step. A CLAHE-style local equalization pre-pass
  would improve robustness without expensive ML inference.
- **No release / signed APK**. The build pipeline only produces the
  debug APK; a release build with ABI splits and ProGuard enabled
  would shrink the artifact from ~130 MB to ~20 MB per ABI.
