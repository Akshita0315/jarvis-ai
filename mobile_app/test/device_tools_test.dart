import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_device/jarvis_device.dart';
import 'package:jarvis_mobile/router/command_matcher.dart';
import 'package:jarvis_mobile/router/fast_path.dart';
import 'package:jarvis_mobile/tools/app_finder.dart';
import 'package:jarvis_mobile/tools/device_tools.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';
import 'package:jarvis_mobile/tools/tool_executor.dart';

/// Records what would have happened on a phone.
class FakeDevice extends Fake implements JarvisDeviceApi {
  final calls = <String>[];
  int volume = 50;
  int brightness = 50;

  @override
  Future<void> setFlashlight(bool on) async => calls.add('torch $on');
  @override
  Future<DeviceStatus> getDeviceStatus() async => DeviceStatus(
    batteryPercent: 64,
    charging: true,
    hasFlashlight: true,
    flashlightOn: false,
    model: 'Test',
    androidVersion: '15',
  );
  @override
  Future<int> getVolume(VolumeStream stream) async => volume;
  @override
  Future<int> setVolume(VolumeStream stream, int percent) async {
    calls.add('${stream.name} $percent');
    return volume = percent;
  }

  @override
  Future<int> getBrightness() async => brightness;
  @override
  Future<int> setBrightness(int percent) async => brightness = percent;
  @override
  Future<void> setDoNotDisturb(bool on) async => calls.add('dnd $on');
  @override
  Future<void> mediaControl(MediaAction action) async => calls.add(action.name);
  @override
  Future<List<InstalledApp>> getInstalledApps() async => apps;
  @override
  Future<void> openApp(String packageName) async => calls.add(packageName);
  @override
  Future<void> openSettingsPanel(SettingsPanel panel) async =>
      calls.add(panel.name);
  @override
  Future<void> openUrl(String url) async => calls.add(url);
  @override
  Future<void> setAlarm(
    int hour,
    int minute,
    String? label,
    List<int> days,
  ) async => calls.add('alarm $hour:$minute $days');
  @override
  Future<void> setTimer(int seconds, String? label) async =>
      calls.add('timer $seconds');
}

final apps = [
  for (final (label, package) in [
    ('WhatsApp Business', 'whatsapp.business'),
    ('WhatsApp', 'whatsapp'),
    ('Maps', 'maps'),
    ('YouTube Music', 'youtube.music'),
    ('YouTube', 'youtube'),
    ('Amazon Shopping', 'amazon'),
    ('X', 'x'),
  ])
    InstalledApp(label: label, packageName: package),
];

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late ToolCatalog catalog;
  late CommandMatcher matcher;
  late FakeDevice device;
  late List<(String, DateTime)> reminders;
  late ToolExecutor executor;

  setUpAll(() async {
    catalog = await ToolCatalog.load();
    matcher = await CommandMatcher.load(catalog);
  });

  setUp(() {
    device = FakeDevice();
    reminders = [];
    executor = ToolExecutor(
      catalog,
      deviceTools(
        device,
        remind: (text, at) async => reminders.add((text, at)),
      ),
    );
  });

  Future<Reply?> say(String text) => FastPath(matcher, executor).handle(text);

  test('every milestone (a) and (b) tool the grammar uses has a handler', () {
    final available = {for (final tool in executor.available) tool.name};
    expect(available, containsAll(matcher.tools));
  });

  test('commands reach the phone and get a spoken reply', () async {
    for (final (command, call, reply) in [
      ('turn on the torch', 'torch true', 'Flashlight on.'),
      ('volume up', 'media 65', 'Media volume 65 percent.'),
      ('mute', 'media 0', 'Media muted.'),
      ('turn on dnd', 'dnd true', 'Do Not Disturb on.'),
      ('next song', 'next', 'Done.'),
      ('open google maps', 'maps', 'Opening Maps.'),
      ('turn off wifi', 'wifi', 'Here are the Wi-Fi settings.'),
      (
        'set an alarm for 6 am every weekday',
        'alarm 6:0 [1, 2, 3, 4, 5]',
        'Alarm set for 6:00 AM, every Monday, Tuesday, Wednesday, Thursday, Friday.',
      ),
      (
        'timer for 1 hour and 5 minutes',
        'timer 3900',
        'Timer set for 1 hour 5 minutes.',
      ),
      (
        'search for salt & pepper',
        'https://www.google.com/search?q=salt+%26+pepper',
        'Searching for salt & pepper.',
      ),
      (
        'navigate to India Gate',
        'https://www.google.com/maps/dir/?api=1&destination=India+Gate&dir_action=navigate',
        'Directions to India Gate.',
      ),
    ]) {
      device.calls.clear();
      expect(await say(command), (text: reply, ok: true), reason: command);
      expect(device.calls, [call], reason: command);
    }
    expect(
      (await say('battery'))!.text,
      'Battery is at 64 percent and charging.',
    );
  });

  test('relative changes stay within 0 to 100', () async {
    device.brightness = 95;
    expect((await say('brighter'))!.text, 'Brightness 100 percent.');
    device.brightness = 5;
    expect((await say('dim the screen'))!.text, 'Brightness 0 percent.');
  });

  test('level and change cannot be combined or both left out', () async {
    for (final args in [
      <String, Object?>{},
      {'level': 1, 'change': 1},
    ]) {
      final result = await executor.run('set_brightness', args);
      expect((result as ToolFailure).code, 'invalid_arguments');
    }
  });

  test('reminders are scheduled, but never in the past', () async {
    final reply = await say('remind me in 2 hours to stretch');
    expect(reply!.ok, isTrue);
    expect(reminders.single.$1, 'stretch');

    final past = await executor.run('set_reminder', {
      'text': 'x',
      'at': '2020-01-01T10:00',
    });
    expect((past as ToolFailure).code, 'in_the_past');
    expect(reminders, hasLength(1));
  });

  test('unmatched phrases are left for the smart path', () async {
    expect(await say("message mom I'm late"), isNull);
    expect(device.calls, isEmpty);
  });

  test('finds apps by spoken name', () {
    for (final (spoken, package) in [
      ('whatsapp', 'whatsapp'),
      ('whats app', 'whatsapp'),
      ('youtube', 'youtube'),
      ('youtube music', 'youtube.music'),
      ('amazon', 'amazon'),
      ('google maps', 'maps'),
      ('x', 'x'),
    ]) {
      expect(findApp(spoken, apps)?.packageName, package, reason: spoken);
    }
    expect(findApp('netflix', apps), isNull);
    expect(findApp('?', apps), isNull);
  });
}
