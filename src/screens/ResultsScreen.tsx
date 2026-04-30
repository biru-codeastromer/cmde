import React, {useCallback} from 'react';
import {
  Dimensions,
  FlatList,
  Image,
  StyleSheet,
  Text,
  TouchableOpacity,
  View,
} from 'react-native';
import type {NativeStackScreenProps} from '@react-navigation/native-stack';

import {pathToUri} from '../utils/imageUtils';
import type {RootStackParamList} from '../App';

type Props = NativeStackScreenProps<RootStackParamList, 'Results'>;

const COLS = 4;
const SPACING = 6;

export default function ResultsScreen({navigation, route}: Props) {
  const {markers} = route.params;
  const {width: screenW} = Dimensions.get('window');
  const cellSize = Math.floor((screenW - SPACING * (COLS + 1)) / COLS);

  const onScanAgain = useCallback(() => {
    navigation.replace('Scanner');
  }, [navigation]);

  const onTap = useCallback(
    (uri: string) => {
      navigation.navigate('Viewer', {uri});
    },
    [navigation],
  );

  return (
    <View style={styles.root}>
      <Text style={styles.header}>{markers.length} Captured Markers</Text>
      <FlatList
        data={markers}
        keyExtractor={(item, idx) => `${idx}-${item}`}
        numColumns={COLS}
        contentContainerStyle={{padding: SPACING}}
        renderItem={({item}) => {
          const uri = pathToUri(item);
          return (
            <TouchableOpacity
              activeOpacity={0.7}
              onPress={() => onTap(uri)}
              style={[styles.cell, {width: cellSize, height: cellSize, margin: SPACING / 2}]}
            >
              <Image
                source={{uri}}
                style={styles.cellImg}
                resizeMode="cover"
              />
            </TouchableOpacity>
          );
        }}
      />
      <TouchableOpacity onPress={onScanAgain} style={styles.cta}>
        <Text style={styles.ctaText}>Scan Again</Text>
      </TouchableOpacity>
    </View>
  );
}

const styles = StyleSheet.create({
  root: {flex: 1, backgroundColor: '#101010'},
  header: {
    color: '#fff',
    fontSize: 22,
    fontWeight: '700',
    textAlign: 'center',
    paddingVertical: 18,
  },
  cell: {
    backgroundColor: '#222',
    borderRadius: 4,
    overflow: 'hidden',
  },
  cellImg: {flex: 1, width: '100%', height: '100%'},
  cta: {
    margin: 16,
    backgroundColor: '#1976d2',
    paddingVertical: 14,
    borderRadius: 10,
    alignItems: 'center',
  },
  ctaText: {color: '#fff', fontSize: 17, fontWeight: '700'},
});
