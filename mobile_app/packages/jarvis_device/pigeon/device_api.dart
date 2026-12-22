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

// Names match the values in shared/tools.json.
enum VolumeStream { media, ring, alarm, call }

enum SettingsPanel {
  wifi,
  bluetooth,
  internet,
  nfc,
  volume,
  display,
  battery,
  location,
  apps,
}

enum MediaAction { play, pause, toggle, next, previous, stop }

class InstalledApp {
  InstalledApp({required this.label, required this.packageName});

  String label;
  String packageName;
}

@HostApi()
abstract class JarvisDeviceApi {
  void setFlashlight(bool on);
  DeviceStatus getDeviceStatus();

  /// Volumes and brightness are percentages. Setters return the new value.
  int getVolume(VolumeStream stream);
  int setVolume(VolumeStream stream, int percent);
  int getBrightness();
  int setBrightness(int percent);
  bool canSetBrightness();
  void openBrightnessPermission();

  void setDoNotDisturb(bool on);
  void mediaControl(MediaAction action);

  List<InstalledApp> getInstalledApps();
  void openApp(String packageName);
  void openSettingsPanel(SettingsPanel panel);
  void openUrl(String url);

  /// [days] uses 1 for Monday to 7 for Sunday; empty means once.
  void setAlarm(int hour, int minute, String? label, List<int> days);
  void setTimer(int seconds, String? label);
}
