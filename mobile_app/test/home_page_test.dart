import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_mobile/home_page.dart';
import 'package:jarvis_mobile/setup_item.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';
import 'package:jarvis_mobile/tools/tool_executor.dart';
import 'package:material_ui/material_ui.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late ToolCatalog catalog;
  setUpAll(() async => catalog = await ToolCatalog.load());

  testWidgets('shows status, switches the torch and asks for permission', (
    tester,
  ) async {
    var torch = false;
    var microphone = false;
    final executor = ToolExecutor(catalog, {
      'set_flashlight': (args) async => {'on': torch = args['on']! as bool},
      'get_device_status': (_) async => {
        'battery_percent': 80,
        'charging': false,
        'has_flashlight': true,
        'flashlight_on': torch,
        'model': 'Test Phone',
        'android_version': '15',
      },
    });
    await tester.pumpWidget(
      MaterialApp(
        home: HomePage(
          executor: executor,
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

    await tester.tap(find.text('Allow'));
    await tester.pumpAndSettle();
    expect(find.text('Allow'), findsNothing);
    expect(find.bySemanticsLabel(RegExp('Allowed')), findsOneWidget);
  });
}
