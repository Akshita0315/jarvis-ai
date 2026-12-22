import 'package:pigeon/pigeon.dart';

// The whole Dart <-> Kotlin interface. After editing, run from this package:
//   dart run pigeon --input pigeon/device_api.dart
@ConfigurePigeon(
  PigeonOptions(
    dartPackageName: 'jarvis_device',
    dartOut: 'lib/src/device_api.g.dart',
    kotlinOut:
        'android/src/main/kotlin/com/jarvis/jarvis_device/DeviceApi.g.kt',
    kotlinOptions: KotlinOptions(package: 'com.jarvis.jarvis_device'),
  ),
)
class DeviceStatus {
  DeviceStatus({
    required this.batteryPercent,
    required this.charging,
    required this.hasFlashlight,
    required this.flashlightOn,
    required this.model,
    required this.androidVersion,
  });

  /// Null when the phone does not report a level.
  int? batteryPercent;
  bool charging;
  bool hasFlashlight;
  bool flashlightOn;
  String model;
  String androidVersion;
}

@HostApi()
abstract class JarvisDeviceApi {
  void setFlashlight(bool on);
  DeviceStatus getDeviceStatus();
}
