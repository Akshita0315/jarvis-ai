import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';
import 'package:jarvis_mobile/tools/tool_executor.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late ToolCatalog catalog;

  // Loads the bundled asset, so this also proves the app can find it.
  setUpAll(() async => catalog = await ToolCatalog.load());

  ToolExecutor executorFor(String name, ToolHandler handler) =>
      ToolExecutor(catalog, {name: handler});

  test('runs a tool with valid arguments', () async {
    Map<String, Object?>? received;
    final executor = executorFor('set_flashlight', (args) async {
      received = args;
      return {'on': true};
    });

    final result = await executor.run('set_flashlight', {'on': true});

    expect(result, isA<ToolSuccess>());
    expect(received, {'on': true});
  });

  test('never runs a tool with bad arguments', () async {
    final executor = executorFor(
      'set_flashlight',
      (_) async => fail('must not run'),
    );

    for (final args in <Map<String, Object?>>[
      {},
      {'on': 'yes'},
      {'on': true, 'extra': 1},
    ]) {
      final result = await executor.run('set_flashlight', args);
      expect(
        (result as ToolFailure).code,
        'invalid_arguments',
        reason: '$args',
      );
    }
  });

  test('sensitive tools wait for confirmation', () async {
    var sent = 0;
    final executor = executorFor('send_sms', (_) async {
      sent++;
      return {};
    });
    final args = {'number': '555', 'message': 'Running late'};

    expect(await executor.run('send_sms', args), isA<ToolNeedsConfirmation>());
    expect(sent, 0);

    expect(
      await executor.run('send_sms', args, confirmed: true),
      isA<ToolSuccess>(),
    );
    expect(sent, 1);
  });

  test('screen taps are treated as sensitive', () async {
    final executor = executorFor(
      'tap_element',
      (_) async => fail('must not run'),
    );
    expect(
      await executor.run('tap_element', {'element_id': '1'}),
      isA<ToolNeedsConfirmation>(),
    );
  });

  test('tools without a handler are unavailable', () async {
    final executor = executorFor('set_flashlight', (_) async => {});

    expect(executor.available.map((tool) => tool.name), ['set_flashlight']);
    final result = await executor.run('get_device_status', {});
    expect((result as ToolFailure).code, 'unknown_tool');
  });

  test('native errors become failures', () async {
    final executor = executorFor(
      'set_flashlight',
      (_) async =>
          throw PlatformException(code: 'no_flashlight', message: 'No'),
    );
    final result = await executor.run('set_flashlight', {'on': true});
    expect((result as ToolFailure).code, 'no_flashlight');
  });

  test('rejects handlers for Windows-only or unknown tools', () {
    expect(
      () => executorFor('delete_file', (_) async => {}),
      throwsArgumentError,
    );
    expect(() => executorFor('nope', (_) async => {}), throwsArgumentError);
  });
}
