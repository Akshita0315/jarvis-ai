import 'package:jarvis_device/jarvis_device.dart';
import 'package:permission_handler/permission_handler.dart';

/// Something the user has to allow before part of JARVIS works.
class SetupItem {
  const SetupItem(this.title, this.reason, this.isGranted, this.request);

  SetupItem.permission(this.title, this.reason, Permission permission)
    : isGranted = (() => permission.isGranted),
      request = (() async {
        final status = await permission.request();
        // Android stops showing its prompt after repeated refusals.
        if (status.isPermanentlyDenied) await openAppSettings();
      });

  final String title;
  final String reason;
  final Future<bool> Function() isGranted;
  final Future<void> Function() request;
}

List<SetupItem> setupItems(JarvisDeviceApi device) => [
  SetupItem.permission(
    'Microphone',
    'Hear "Hey JARVIS" and your commands',
    Permission.microphone,
  ),
  SetupItem.permission(
    'Notifications',
    'Show reminders and that JARVIS is listening',
    Permission.notification,
  ),
  SetupItem.permission(
    'Display over other apps',
    'Show JARVIS while you use another app',
    Permission.systemAlertWindow,
  ),
  SetupItem.permission(
    'Unrestricted battery',
    'Keep listening when the screen is off',
    Permission.ignoreBatteryOptimizations,
  ),
  SetupItem.permission(
    'Do Not Disturb access',
    'Turn Do Not Disturb on and off, and silence the ringer',
    Permission.accessNotificationPolicy,
  ),
  SetupItem(
    'Modify system settings',
    'Change the screen brightness',
    device.canSetBrightness,
    device.openBrightnessPermission,
  ),
];
