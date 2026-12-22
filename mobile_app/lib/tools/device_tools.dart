import 'package:flutter/services.dart';
import 'package:jarvis_device/jarvis_device.dart';

import 'app_finder.dart';
import 'tool_executor.dart';

const _days = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];

/// Catalog tools backed by the native plugin.
Map<String, ToolHandler> deviceTools(
  JarvisDeviceApi device, {
  required Future<void> Function(String text, DateTime at) remind,
}) => {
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
  'set_volume': (args) async {
    final stream = VolumeStream.values.byName(args['stream']! as String);
    final level = await _target(args, () => device.getVolume(stream));
    return {
      'stream': stream.name,
      'level': await device.setVolume(stream, level),
    };
  },
  'set_brightness': (args) async => {
    'level': await device.setBrightness(
      await _target(args, device.getBrightness),
    ),
  },
  'set_do_not_disturb': (args) async {
    final on = args['on']! as bool;
    await device.setDoNotDisturb(on);
    return {'on': on};
  },
  'media_control': (args) async {
    final action = MediaAction.values.byName(args['action']! as String);
    await device.mediaControl(action);
    return {'action': action.name};
  },
  'open_app': (args) async {
    final name = args['name']! as String;
    final app = findApp(name, await device.getInstalledApps());
    if (app == null) {
      throw PlatformException(
        code: 'app_not_found',
        message: 'I could not find an app called $name.',
      );
    }
    await device.openApp(app.packageName);
    return {'opened': app.label};
  },
  'open_settings_panel': (args) async {
    final panel = SettingsPanel.values.byName(args['panel']! as String);
    await device.openSettingsPanel(panel);
    return {'panel': panel.name};
  },
  'set_alarm': (args) async {
    final days = (args['days'] as List? ?? const []).cast<String>();
    await device.setAlarm(
      args['hour']! as int,
      args['minute']! as int,
      args['label'] as String?,
      [for (final day in days) _days.indexOf(day) + 1],
    );
    return args;
  },
  'set_timer': (args) async {
    await device.setTimer(args['seconds']! as int, args['label'] as String?);
    return args;
  },
  'set_reminder': (args) async {
    final at = DateTime.parse(args['at']! as String);
    if (!at.isAfter(DateTime.now())) {
      throw PlatformException(
        code: 'in_the_past',
        message: 'That time has already passed.',
      );
    }
    await remind(args['text']! as String, at);
    return args;
  },
  'web_search': (args) async {
    await device.openUrl(
      Uri.https('www.google.com', '/search', {
        'q': args['query']! as String,
      }).toString(),
    );
    return args;
  },
  'open_url': (args) async {
    await device.openUrl(args['url']! as String);
    return args;
  },
  'navigate_to': (args) async {
    await device.openUrl(
      Uri.https('www.google.com', '/maps/dir/', {
        'api': '1',
        'destination': args['destination']! as String,
        'travelmode': ?args['mode'] as String?,
        'dir_action': 'navigate',
      }).toString(),
    );
    return args;
  },
};

/// The percentage asked for by `level` or `change`; exactly one must be given.
Future<int> _target(
  Map<String, Object?> args,
  Future<int> Function() current,
) async {
  final level = args['level'] as int?;
  final change = args['change'] as int?;
  if ((level == null) == (change == null)) {
    throw PlatformException(
      code: 'invalid_arguments',
      message: 'Give either level or change.',
    );
  }
  return level ?? (await current() + change!).clamp(0, 100);
}
