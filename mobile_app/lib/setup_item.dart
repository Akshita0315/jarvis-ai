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
    'Ask you before sending or calling while another app is open',
    Permission.systemAlertWindow,
  ),
  SetupItem.permission(
    'Unrestricted battery',
    'Keep listening when the screen is off',
    Permission.ignoreBatteryOptimizations,
  ),
  SetupItem.permission(
    'Contacts',
    'Find who to call or message',
    Permission.contacts,
  ),
  SetupItem.permission(
    'Phone',
    'Call someone after you say yes',
    Permission.phone,
  ),
  SetupItem.permission(
    'SMS',
    'Send a text after you say yes. JARVIS cannot read your SMS',
    Permission.sms,
  ),
  SetupItem.permission(
    'Calendar',
    'Read your events, and add or change one after you say yes',
    Permission.calendarFullAccess,
  ),
  SetupItem.permission(
    'Do Not Disturb access',
    'Turn Do Not Disturb on and off, and silence the ringer',
    Permission.accessNotificationPolicy,
  ),
  SetupItem(
    'Modify system settings',
    'Change the screen brightness',
    () => device.hasAccess(SpecialAccess.brightness),
    () => device.openAccessSettings(SpecialAccess.brightness),
  ),
  SetupItem(
    'Screen control',
    'Send and read WhatsApp messages, and use apps you chose in Safety',
    () => device.hasAccess(SpecialAccess.screen),
    () => device.openAccessSettings(SpecialAccess.screen),
  ),
  SetupItem(
    'Notification access',
    'Read and answer new messages from apps you chose in Safety',
    () => device.hasAccess(SpecialAccess.notifications),
    () => device.openAccessSettings(SpecialAccess.notifications),
  ),
  SetupItem.permission(
    'Photos',
    'Find pictures by name, and share your newest one after you say yes. Allow all',
    Permission.photos,
  ),
];
