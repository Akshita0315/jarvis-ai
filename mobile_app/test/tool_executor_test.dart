import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_device/jarvis_device.dart';
import 'package:jarvis_mobile/router/command_matcher.dart';
import 'package:jarvis_mobile/router/command_router.dart';
import 'package:jarvis_mobile/router/fast_path.dart';
import 'package:jarvis_mobile/router/reply.dart';
import 'package:jarvis_mobile/smart/backend_client.dart';
import 'package:jarvis_mobile/smart/connection.dart';
import 'package:jarvis_mobile/smart/smart_path.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';
import 'package:jarvis_mobile/tools/tool_executor.dart';
import 'package:jarvis_mobile/voice.dart';

import 'fake_device.dart';

/// The rules themselves are tested in Kotlin, where they are enforced.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late CommandMatcher matcher;
  late FakeDevice device;
  late CommandRouter router;

  // Loads the bundled assets, so this also proves the app can find them.
  setUpAll(() async {
    matcher = await CommandMatcher.load(await ToolCatalog.load());
  });

  setUp(() {
    device = FakeDevice();
    final executor = ToolExecutor(device);
    final connections = ConnectionStore(device);
    router = CommandRouter(
      executor,
      FastPath(matcher, executor),
      SmartPath(device, executor, connections, BackendClient(connections)),
    );
  });

  test('a command is proposed in its own session, with its words', () async {
    device.data = {'stream': 'media', 'level': 50};
    final reply = await router.handle('set volume to 50');

    expect(device.words, ['set volume to 50']);
    final (session, tool, args) = device.proposals.single;
    expect((session, tool), ('session 1', 'set_volume'));
    expect(args, {'stream': 'media', 'level': 50});
    expect(reply, (text: 'Media volume 50 percent.', ok: true));
  });

  test('refusals, failures and dry runs are never reported as done', () async {
    device.message = 'Because.';
    for (final (status, ok) in [
      (PolicyStatus.refused, false),
      (PolicyStatus.failed, false),
      (PolicyStatus.dryRun, true),
    ]) {
      device.status = status;
      expect(await router.handle('torch on'), (text: 'Because.', ok: ok));
    }
  });

  test('stop reaches the engine although no phrase matches it', () async {
    final reply = await router.handle('jarvis stop');
    expect(reply.ok, isFalse);
    expect(reply.text, contains('stopped'));
    expect(await router.handle('torch on'), reply);
    expect(device.proposals, isEmpty);
  });

  test('unmatched phrases need the PC', () async {
    final reply = await router.handle("message mom I'm late");
    expect(reply, (text: notConnected, ok: false));
    expect(device.proposals, isEmpty);
  });

  test(
    'a spoken command stays in the session that native code began',
    () async {
      final spoken = SpokenCommands(device, router);
      device.data = {'on': true};
      expect(await spoken.handle('heard', 'torch on'), 'Flashlight on.');
      expect(device.proposals.single.$1, 'heard');
      expect(await spoken.handle('heard', 'write a poem'), notConnected);
      // Beginning a session here would turn it into a typed command.
      expect(device.words, isEmpty);
    },
  );

  test('results become short spoken replies', () {
    for (final (tool, data, reply) in <(String, Map<String, Object?>, String)>[
      ('set_flashlight', {'on': true}, 'Flashlight on.'),
      ('set_volume', {'stream': 'media', 'level': 0}, 'Media muted.'),
      ('set_do_not_disturb', {'on': true}, 'Do Not Disturb on.'),
      ('media_control', {'action': 'next'}, 'Done.'),
      ('open_app', {'opened': 'Maps'}, 'Opening Maps.'),
      (
        'open_settings_panel',
        {'panel': 'wifi'},
        'Here are the Wi-Fi settings.',
      ),
      (
        'get_device_status',
        {'battery_percent': 64, 'charging': true},
        'Battery is at 64 percent and charging.',
      ),
      (
        'set_alarm',
        {
          'hour': 6,
          'minute': 0,
          'days': ['mon', 'tue'],
        },
        'Alarm set for 6:00 AM, every Monday, Tuesday.',
      ),
      ('set_timer', {'seconds': 3900}, 'Timer set for 1 hour 5 minutes.'),
      ('open_url', {'url': 'https://example.com/a'}, 'Opening example.com.'),
      ('navigate_to', {'destination': 'Agra'}, 'Directions to Agra.'),
      (
        'get_time',
        {'time': '2026-12-22T15:05'},
        'It is 3:05 PM on Tuesday, 22 December.',
      ),
      ('place_call', {'to': 'Mom'}, 'Calling Mom.'),
      (
        'list_notifications',
        {
          'notifications': [
            {'kind': 'text', 'from': 'Asha', 'app': 'WhatsApp', 'text': 'Hi!'},
            {'kind': 'code', 'from': 'VM-AMAZON', 'app': 'Messages'},
          ],
          'more': 0,
          'not_read': 1,
        },
        'You have 2 notifications. Asha in WhatsApp: Hi! You got a verification '
            'code from VM-AMAZON. 1 other is from apps or senders I do not read.',
      ),
      (
        'list_notifications',
        {'notifications': <Object?>[], 'more': 0, 'not_read': 0},
        'You have no new notifications.',
      ),
      (
        'get_now_playing',
        {'playing': true, 'title': 'Song', 'artist': 'Singer', 'app': 'Music'},
        'Song by Singer, in Music.',
      ),
      ('get_now_playing', {'playing': false}, 'Nothing is playing.'),
      ('dismiss_notifications', {'count': 3}, '3 notifications dismissed.'),
    ]) {
      expect(describe(tool, data), reply);
    }
  });
}
