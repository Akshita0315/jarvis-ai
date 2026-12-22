import 'package:jarvis_device/jarvis_device.dart';

import 'tool_executor.dart';

/// Catalog tools backed by the native plugin.
Map<String, ToolHandler> deviceTools(JarvisDeviceApi device) => {
  'set_flashlight': (args) async {
    final on = args['on']! as bool;
    await device.setFlashlight(on);
    return {'on': on};
  },
  'get_device_status': (_) async {
    final status = await device.getDeviceStatus();
    return {
      'battery_percent': status.batteryPercent,
      'charging': status.charging,
      'has_flashlight': status.hasFlashlight,
      'flashlight_on': status.flashlightOn,
      'model': status.model,
      'android_version': status.androidVersion,
    };
  },
};
