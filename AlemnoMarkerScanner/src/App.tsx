import React from 'react';
import {NavigationContainer} from '@react-navigation/native';
import {createNativeStackNavigator} from '@react-navigation/native-stack';

import ScannerScreen from './screens/ScannerScreen';
import ResultsScreen from './screens/ResultsScreen';
import ViewerScreen from './screens/ViewerScreen';

export type RootStackParamList = {
  Scanner: undefined;
  Results: {markers: string[]};
  Viewer: {uri: string};
};

const Stack = createNativeStackNavigator<RootStackParamList>();

export default function App() {
  return (
    <NavigationContainer>
      <Stack.Navigator
        initialRouteName="Scanner"
        screenOptions={{
          headerStyle: {backgroundColor: '#101010'},
          headerTintColor: '#fff',
          headerTitleStyle: {fontWeight: '700'},
        }}
      >
        <Stack.Screen
          name="Scanner"
          component={ScannerScreen}
          options={{title: 'Marker Scanner'}}
        />
        <Stack.Screen
          name="Results"
          component={ResultsScreen}
          options={{title: 'Captured Markers'}}
        />
        <Stack.Screen
          name="Viewer"
          component={ViewerScreen}
          options={{title: 'Marker', headerTransparent: true, headerTitle: ''}}
        />
      </Stack.Navigator>
    </NavigationContainer>
  );
}
