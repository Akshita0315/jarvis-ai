import 'package:flutter/services.dart';
import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:timezone/timezone.dart' as tz;

/// Shows a notification at a set time, even if the app is closed.
class Reminders {
  final _notifications = FlutterLocalNotificationsPlugin();

  Future<void> _ready() => _notifications.initialize(
    settings: const InitializationSettings(
      android: AndroidInitializationSettings('@mipmap/ic_launcher'),
    ),
  );

  late final Future<void> _initialized = _ready();

  Future<void> schedule(String text, DateTime at) async {
    await _initialized;
    final allowed = await _notifications
        .resolvePlatformSpecificImplementation<
          AndroidFlutterLocalNotificationsPlugin
        >()
        ?.areNotificationsEnabled();
    if (allowed == false) {
      throw PlatformException(
        code: 'needs_permission',
        message: 'Allow notifications in JARVIS setup first.',
      );
    }
    await _notifications.zonedSchedule(
      id: DateTime.now().millisecondsSinceEpoch.remainder(1 << 31),
      title: 'Reminder',
      body: text,
      scheduledDate: tz.TZDateTime.from(at, tz.UTC),
      notificationDetails: const NotificationDetails(
        android: AndroidNotificationDetails(
          'reminders',
          'Reminders',
          importance: Importance.max,
          priority: Priority.high,
          category: AndroidNotificationCategory.reminder,
        ),
      ),
      androidScheduleMode: AndroidScheduleMode.exactAllowWhileIdle,
    );
  }
}
