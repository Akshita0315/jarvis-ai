import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_device/jarvis_device.dart';
import 'package:jarvis_mobile/learning_page.dart';
import 'package:material_ui/material_ui.dart';

import 'fake_device.dart';

void main() {
  LearnedThing thing(String id, String kind, String title) =>
      LearnedThing(id: id, kind: kind, title: title, detail: 'Used 2 times');

  testWidgets('lists what was learned, and deletes one or all', (tester) async {
    final device = FakeDevice()
      ..things.addAll([
        thing('p1', 'Preferences', 'Music: Spotify'),
        thing('m1', 'Macros', 'price ... on Groww'),
        thing('m2', 'Phrases', 'make lamp shine'),
      ]);
    await tester.pumpWidget(MaterialApp(home: LearningPage(device: device)));
    await tester.pumpAndSettle();
    for (final text in ['Preferences', 'Macros', 'price ... on Groww']) {
      expect(find.text(text), findsOneWidget);
    }

    await tester.tap(find.byTooltip('Delete').at(1));
    await tester.pumpAndSettle();
    expect(find.text('price ... on Groww'), findsNothing);
    expect(device.things.map((one) => one.id), ['p1', 'm2']);

    await tester.scrollUntilVisible(find.text('Reset learning'), 200);
    await tester.tap(find.text('Reset learning'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();
    expect(device.things, hasLength(2));
    await tester.tap(find.text('Reset learning'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Reset'));
    await tester.pumpAndSettle();
    expect(device.things, isEmpty);
    expect(find.text('Nothing learned yet'), findsOneWidget);

    await tester.tap(find.byType(Switch));
    await tester.pumpAndSettle();
    expect(device.learns, isFalse);
  });
}
