import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_mobile/home_page.dart';
import 'package:jarvis_mobile/router/command_matcher.dart';
import 'package:jarvis_mobile/router/fast_path.dart';
import 'package:jarvis_mobile/setup_item.dart';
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
    await tester.pumpWidget(
      MaterialApp(
        home: HomePage(
          device: device,
          executor: executor,
          fastPath: FastPath(matcher, executor),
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

    await tester.tap(find.byType(Switch));
    await tester.pumpAndSettle();
    expect(torch, isTrue);
    expect(tester.widget<Switch>(find.byType(Switch)).value, isTrue);

    await tester.enterText(find.byType(TextField), 'torch off');
    await tester.tap(find.byTooltip('Run'));
    await tester.pumpAndSettle();
    expect(torch, isFalse);
    expect(find.text('Flashlight off.'), findsOneWidget);
    expect(tester.widget<Switch>(find.byType(Switch)).value, isFalse);

    await tester.enterText(find.byType(TextField), 'write a poem');
    await tester.tap(find.byTooltip('Run'));
    await tester.pumpAndSettle();
    expect(find.text('I cannot do that offline yet.'), findsOneWidget);

    await tester.ensureVisible(find.text('Allow'));
    await tester.tap(find.text('Allow'));
    await tester.pumpAndSettle();
    expect(find.text('Allow'), findsNothing);
    expect(find.bySemanticsLabel(RegExp('Allowed')), findsOneWidget);

    await tester.ensureVisible(find.text('JARVIS is on'));
    await tester.tap(find.text('JARVIS is on'));
    expect(device.safetyOpened, isTrue);

    await tester.tap(find.text('Stop'));
    await tester.pumpAndSettle();
    expect(device.stopped, isTrue);
    expect(find.text('JARVIS is stopped'), findsOneWidget);
    expect(find.text('Stop'), findsNothing);
    expect(tester.widget<Switch>(find.byType(Switch)).onChanged, isNull);
  });
}
