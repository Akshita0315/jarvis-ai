import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_mobile/home_page.dart';
import 'package:jarvis_mobile/router/command_matcher.dart';
import 'package:jarvis_mobile/router/command_router.dart';
import 'package:jarvis_mobile/router/fast_path.dart';
import 'package:jarvis_mobile/router/reply.dart';
import 'package:jarvis_mobile/setup_item.dart';
import 'package:jarvis_mobile/smart/backend_client.dart';
import 'package:jarvis_mobile/smart/connection.dart';
import 'package:jarvis_mobile/smart/smart_path.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';
import 'package:jarvis_mobile/tools/tool_executor.dart';
import 'package:material_ui/material_ui.dart';

import 'fake_device.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late CommandMatcher matcher;
  setUpAll(() async {
    matcher = await CommandMatcher.load(await ToolCatalog.load());
  });

  testWidgets('shows status, switches the torch and asks for permission', (
    tester,
  ) async {
    // Tall enough to show the whole page at once.
    tester.view.physicalSize = const Size(1200, 4000);
    addTearDown(tester.view.resetPhysicalSize);
    final torchSwitch = find.descendant(
      of: find.widgetWithText(SwitchListTile, 'Flashlight'),
      matching: find.byType(Switch),
    );
    final listenSwitch = find.widgetWithText(
      SwitchListTile,
      'Listen for "Hey JARVIS"',
    );
    var torch = false;
    var microphone = false;
    final device = FakeDevice()
      ..answer = (tool, args) => switch (tool) {
        'set_flashlight' => {'on': torch = args['on']! as bool},
        _ => {
          'battery_percent': 80,
          'charging': false,
          'has_flashlight': true,
          'flashlight_on': torch,
          'model': 'Test Phone',
          'android_version': '15',
        },
      };
    final executor = ToolExecutor(device);
    final connections = ConnectionStore(device);
    final client = BackendClient(connections);
    await tester.pumpWidget(
      MaterialApp(
        home: HomePage(
          device: device,
          executor: executor,
          router: CommandRouter(
            executor,
            FastPath(matcher, executor),
            SmartPath(device, executor, connections, client),
          ),
          connections: connections,
          client: client,
          setup: [
            SetupItem(
              'Microphone',
              'Hear you',
              () async => microphone,
              () async => microphone = true,
            ),
          ],
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('Battery 80%'), findsOneWidget);

    device.microphoneProblem = 'Allow the microphone first.';
    await tester.tap(listenSwitch);
    await tester.pumpAndSettle();
    expect(find.text('Allow the microphone first.'), findsOneWidget);
    expect(device.listening, isFalse);

    device.microphoneProblem = null;
    await tester.tap(listenSwitch);
    await tester.pumpAndSettle();
    expect(device.listening, isTrue);
    expect(tester.widget<SwitchListTile>(listenSwitch).value, isTrue);

    await tester.tap(torchSwitch);
    await tester.pumpAndSettle();
    expect(torch, isTrue);
    expect(tester.widget<Switch>(torchSwitch).value, isTrue);

    await tester.enterText(find.byType(TextField), 'torch off');
    await tester.tap(find.byTooltip('Run'));
    await tester.pumpAndSettle();
    expect(torch, isFalse);
    expect(find.text('Flashlight off.'), findsOneWidget);
    expect(tester.widget<Switch>(torchSwitch).value, isFalse);

    await tester.enterText(find.byType(TextField), 'write a poem');
    await tester.tap(find.byTooltip('Run'));
    await tester.pumpAndSettle();
    expect(find.text(notConnected), findsOneWidget);

    await tester.tap(find.text('Allow'));
    await tester.pumpAndSettle();
    expect(find.text('Allow'), findsNothing);
    expect(find.bySemanticsLabel(RegExp('Allowed')), findsOneWidget);

    await tester.tap(find.text('PC and Claude'));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.widgetWithText(TextField, 'Address'),
      'http://my-pc',
    );
    await tester.tap(find.text('Connect'));
    await tester.pumpAndSettle();
    expect(find.textContaining('https'), findsOneWidget);
    await connections.save((
      address: Uri.parse('https://my-pc.a.ts.net'),
      token: 'token',
      keepHistory: true,
    ));
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(find.text('Connected'), findsOneWidget);
    await tester.tap(find.text('PC and Claude'));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(Switch));
    await tester.pumpAndSettle();
    expect((await connections.read())!.keepHistory, isFalse);
    await tester.tap(find.text('Disconnect'));
    await tester.pumpAndSettle();
    expect(device.connection, isNull);
    await tester.pageBack();
    await tester.pumpAndSettle();

    await tester.tap(find.text('JARVIS is on'));
    expect(device.safetyOpened, isTrue);

    await tester.tap(find.text('Stop'));
    await tester.pumpAndSettle();
    expect(device.stopped, isTrue);
    expect(find.text('JARVIS is stopped'), findsOneWidget);
    expect(find.text('Stop'), findsNothing);
    expect(tester.widget<Switch>(torchSwitch).onChanged, isNull);
    expect(tester.widget<SwitchListTile>(listenSwitch).onChanged, isNull);
    expect(tester.widget<SwitchListTile>(listenSwitch).value, isFalse);
  });
}
