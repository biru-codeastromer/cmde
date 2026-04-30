import React from 'react';
import {Image, StyleSheet, TouchableOpacity, View} from 'react-native';
import type {NativeStackScreenProps} from '@react-navigation/native-stack';
import type {RootStackParamList} from '../App';

type Props = NativeStackScreenProps<RootStackParamList, 'Viewer'>;

export default function ViewerScreen({navigation, route}: Props) {
  const {uri} = route.params;
  return (
    <TouchableOpacity
      activeOpacity={1}
      onPress={() => navigation.goBack()}
      style={styles.root}
    >
      <View style={styles.imgWrap}>
        <Image source={{uri}} style={styles.img} resizeMode="contain" />
      </View>
    </TouchableOpacity>
  );
}

const styles = StyleSheet.create({
  root: {flex: 1, backgroundColor: '#000'},
  imgWrap: {flex: 1, alignItems: 'center', justifyContent: 'center'},
  img: {width: '100%', height: '100%'},
});
