import {NativeModules} from 'react-native';

export type DetectionResult = {
  detected: boolean;
  path?: string;
  rotationApplied?: number;
  reason?: string;
  durationMs?: number;
};

type NativeMarkerDetector = {
  detectAndExtract(imagePath: string): Promise<DetectionResult>;
};

const {MarkerDetector: Native} = NativeModules as {
  MarkerDetector?: NativeMarkerDetector;
};

if (!Native) {
  // Helpful error message instead of a confusing "undefined.detectAndExtract".
  // eslint-disable-next-line no-console
  console.warn(
    '[MarkerDetector] Native module not linked. The Android build must include MarkerDetectorPackage.',
  );
}

export const MarkerDetector = {
  /**
   * Run the detection pipeline on an image at `imagePath` and, if a Marker 1
   * is found, return the absolute path of the saved 300x300 PNG along with
   * the rotation correction (in degrees) that was applied.
   */
  async detectAndExtract(imagePath: string): Promise<DetectionResult> {
    if (!Native) return {detected: false, reason: 'native_module_missing'};
    return Native.detectAndExtract(imagePath);
  },
};
