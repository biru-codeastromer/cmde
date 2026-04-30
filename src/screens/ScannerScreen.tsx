import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {
  ActivityIndicator,
  Platform,
  StyleSheet,
  Text,
  TouchableOpacity,
  Vibration,
  View,
} from 'react-native';
import {
  Camera,
  useCameraDevice,
  useCameraFormat,
  useCameraPermission,
} from 'react-native-vision-camera';
import type {NativeStackScreenProps} from '@react-navigation/native-stack';

import {MarkerDetector} from '../modules/MarkerDetector';
import {DUMMY_WHITE_PNG_URI} from '../utils/imageUtils';
import type {RootStackParamList} from '../App';

type Props = NativeStackScreenProps<RootStackParamList, 'Scanner'>;

const TARGET_COUNT = 20;
const TARGET_RES = 2560;
const CAPTURE_INTERVAL_MS = 600;

export default function ScannerScreen({navigation}: Props) {
  const {hasPermission, requestPermission} = useCameraPermission();
  const device = useCameraDevice('back');
  const camera = useRef<Camera>(null);

  const [markers, setMarkers] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [flash, setFlash] = useState(false);
  const [statusMsg, setStatusMsg] = useState('Initialising camera...');

  const cancelled = useRef(false);
  const inFlight = useRef(false);

  // Pick a camera format close to TARGET_RES x TARGET_RES.
  const format = useCameraFormat(device, [
    {photoResolution: {width: TARGET_RES, height: TARGET_RES}},
  ]);

  useEffect(() => {
    cancelled.current = false;
    return () => {
      cancelled.current = true;
    };
  }, []);

  useEffect(() => {
    if (!hasPermission) {
      requestPermission();
    }
  }, [hasPermission, requestPermission]);

  const finish = useCallback(
    (collected: string[]) => {
      navigation.replace('Results', {markers: collected});
    },
    [navigation],
  );

  const captureLoop = useCallback(async () => {
    if (!camera.current) return;
    if (inFlight.current) return;
    inFlight.current = true;
    try {
      const photo = await camera.current.takePhoto({
        flash: 'off',
        enableShutterSound: false,
      });
      const path = photo.path;
      const result = await MarkerDetector.detectAndExtract(path);
      if (cancelled.current) return;
      if (result.detected && result.path) {
        setMarkers(prev => {
          if (prev.length >= TARGET_COUNT) return prev;
          const next = [...prev, result.path!];
          if (next.length >= TARGET_COUNT) {
            setTimeout(() => finish(next), 50);
          }
          return next;
        });
        Vibration.vibrate(40);
        setFlash(true);
        setTimeout(() => setFlash(false), 120);
      } else {
        setStatusMsg(
          result.reason ? `Looking... (${result.reason})` : 'Looking...',
        );
      }
    } catch (err) {
      // eslint-disable-next-line no-console
      console.warn('[Scanner] capture failed', err);
    } finally {
      inFlight.current = false;
    }
  }, [finish]);

  useEffect(() => {
    if (!hasPermission || !device) return;
    const handle = setInterval(() => {
      captureLoop();
    }, CAPTURE_INTERVAL_MS);
    return () => clearInterval(handle);
  }, [captureLoop, device, hasPermission]);

  const onSkip = useCallback(() => {
    const dummies = Array.from({length: TARGET_COUNT}, () => DUMMY_WHITE_PNG_URI);
    finish(dummies);
  }, [finish]);

  const reticle = useMemo(
    () => (
      <View pointerEvents="none" style={styles.reticleWrap}>
        <View style={styles.reticle} />
      </View>
    ),
    [],
  );

  if (!hasPermission) {
    return (
      <View style={styles.center}>
        <Text style={styles.bannerText}>Camera permission required.</Text>
        <TouchableOpacity onPress={requestPermission} style={styles.button}>
          <Text style={styles.buttonText}>Grant Permission</Text>
        </TouchableOpacity>
        <TouchableOpacity onPress={onSkip} style={[styles.button, styles.skipBtn]}>
          <Text style={styles.buttonText}>Skip (Dev Mode)</Text>
        </TouchableOpacity>
      </View>
    );
  }
  if (!device) {
    return (
      <View style={styles.center}>
        <ActivityIndicator color="#fff" />
        <Text style={styles.bannerText}>No back camera available.</Text>
        <TouchableOpacity onPress={onSkip} style={[styles.button, styles.skipBtn]}>
          <Text style={styles.buttonText}>Skip (Dev Mode)</Text>
        </TouchableOpacity>
      </View>
    );
  }

  return (
    <View style={styles.root}>
      <Camera
        ref={camera}
        style={StyleSheet.absoluteFill}
        device={device}
        format={format}
        photo
        isActive={true}
        photoQualityBalance="speed"
      />
      {reticle}
      <View pointerEvents="none" style={styles.statusBar}>
        <Text style={styles.statusText}>
          {`Scanning... (${markers.length}/${TARGET_COUNT} captured)`}
        </Text>
        {!!statusMsg && markers.length === 0 ? (
          <Text style={styles.subText}>{statusMsg}</Text>
        ) : null}
      </View>
      {flash ? (
        <View pointerEvents="none" style={styles.flashOverlay} />
      ) : null}
      <TouchableOpacity onPress={onSkip} style={styles.skipFloating}>
        <Text style={styles.skipFloatingText}>Skip (Dev)</Text>
      </TouchableOpacity>
      {Platform.OS !== 'android' ? (
        <View style={styles.center}>
          <Text style={styles.bannerText}>Android-only build.</Text>
        </View>
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  root: {flex: 1, backgroundColor: '#000'},
  center: {
    flex: 1,
    backgroundColor: '#000',
    alignItems: 'center',
    justifyContent: 'center',
    padding: 24,
  },
  reticleWrap: {
    ...StyleSheet.absoluteFillObject,
    alignItems: 'center',
    justifyContent: 'center',
  },
  reticle: {
    width: 280,
    height: 280,
    borderWidth: 3,
    borderColor: 'rgba(255,255,255,0.85)',
    borderRadius: 6,
  },
  statusBar: {
    position: 'absolute',
    top: 32,
    left: 0,
    right: 0,
    alignItems: 'center',
  },
  statusText: {
    color: '#fff',
    fontSize: 18,
    fontWeight: '600',
    backgroundColor: 'rgba(0,0,0,0.55)',
    paddingHorizontal: 14,
    paddingVertical: 6,
    borderRadius: 8,
  },
  subText: {
    color: '#ddd',
    fontSize: 12,
    marginTop: 6,
    backgroundColor: 'rgba(0,0,0,0.5)',
    paddingHorizontal: 8,
    paddingVertical: 3,
    borderRadius: 5,
  },
  flashOverlay: {
    ...StyleSheet.absoluteFillObject,
    backgroundColor: 'rgba(0, 200, 0, 0.35)',
  },
  bannerText: {color: '#fff', fontSize: 16, marginVertical: 12, textAlign: 'center'},
  button: {
    backgroundColor: '#1976d2',
    paddingHorizontal: 18,
    paddingVertical: 12,
    borderRadius: 8,
    marginTop: 12,
  },
  buttonText: {color: '#fff', fontSize: 16, fontWeight: '600'},
  skipBtn: {backgroundColor: '#444'},
  skipFloating: {
    position: 'absolute',
    bottom: 32,
    right: 16,
    backgroundColor: 'rgba(0,0,0,0.7)',
    paddingHorizontal: 12,
    paddingVertical: 8,
    borderRadius: 8,
  },
  skipFloatingText: {color: '#fff', fontWeight: '600'},
});
