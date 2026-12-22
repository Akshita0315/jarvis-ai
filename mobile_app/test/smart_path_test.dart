import 'dart:convert';
import 'dart:io';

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

/// Runs against a real HTTP server that stands in for the PC.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  // Flutter's tests replace HttpClient with one that never connects.
  HttpOverrides.global = null;

  late CommandMatcher matcher;
  late HttpServer server;
  late FakeDevice device;
  late ConnectionStore connections;
  late BackendClient client;
  late CommandRouter router;
  late List<(String path, String? token, Map<String, Object?> body)> requests;
  late List<Object> answers;

  Map<String, Object?> text(String text) => {'type': 'text', 'text': text};
  const done = {'type': 'done'};
  Map<String, Object?> tools(List<(String, String, Object)> calls) => {
    'type': 'tools',
    'command_id': 'c1',
    'calls': [
      for (final (id, tool, arguments) in calls)
        {'id': id, 'tool': tool, 'arguments': arguments},
    ],
  };

  setUpAll(() async {
    matcher = await CommandMatcher.load(await ToolCatalog.load());
  });

  setUp(() async {
    requests = [];
    answers = [];
    server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    server.listen((request) async {
      requests.add((
        request.uri.path,
        request.headers.value('Authorization'),
        jsonDecode(await utf8.decodeStream(request)) as Map<String, Object?>,
      ));
      final answer = answers.removeAt(0);
      if (answer == 'drop') {
        // Breaks off in the middle of the answer.
        request.response.contentLength = 100;
        final socket = await request.response.detachSocket();
        await socket.flush();
        return socket.destroy();
      }
      if (answer is int) {
        request.response.statusCode = answer;
      } else if (answer is String) {
        request.response.write(answer);
      } else {
        for (final line in answer as List) {
          if (line is (String, String)) {
            request.response.headers.set(line.$1, line.$2);
          } else {
            request.response.writeln(jsonEncode(line));
          }
        }
      }
      await request.response.close();
    });

    device = FakeDevice();
    connections = ConnectionStore(device);
    client = BackendClient(connections);
    final executor = ToolExecutor(device);
    router = CommandRouter(
      executor,
      FastPath(matcher, executor),
      SmartPath(device, executor, connections, client),
    );
    await connections.save((
      address: Uri.parse('http://127.0.0.1:${server.port}'),
      token: 'first',
      keepHistory: true,
    ));
  });

  tearDown(() => server.close(force: true));

  test('an offline phrase never reaches the PC', () async {
    device.data = {'on': true};
    expect((await router.handle('torch on')).text, 'Flashlight on.');
    expect(requests, isEmpty);
  });

  test('other commands are answered with tools the engine allowed', () async {
    answers = [
      [
        text('Let me check.'),
        tools([
          ('a', 'get_device_status', {}),
          ('b', 'send_sms', {'to': 'mom', 'message': 'hi'}),
        ]),
      ],
      [text('Sent. '), text('Battery 64.'), done],
    ];
    device.data = {'battery_percent': 64};
    final reply = await router.handle('tell mom hi and check my battery');
    expect(reply, (text: 'Let me check. Sent. Battery 64.', ok: true));

    final (path, token, body) = requests.first;
    expect((path, token), ('/phone/commands', 'Bearer first'));
    expect(body['words'], 'tell mom hi and check my battery');
    expect(body['tools'], ['send_sms']);
    expect(body['locked'], false);
    expect(body['keep_history'], true);

    expect(
      [for (final (session, tool, _) in device.proposals) (session, tool)],
      [('session 1', 'get_device_status'), ('session 1', 'send_sms')],
    );
    expect(device.proposals.last.$3, {'to': 'mom', 'message': 'hi'});
    expect(requests.last.$1, '/phone/commands/c1/results');
    expect((requests.last.$3['results']! as List).first, {
      'id': 'a',
      'status': 'done',
      'data': {'battery_percent': 64},
    });
  });

  test('a refusal goes back as a refusal', () async {
    device
      ..status = PolicyStatus.refused
      ..message = 'Okay, cancelled.';
    answers = [
      [
        tools([('a', 'send_sms', {})]),
      ],
      [text('I did not send it.'), done],
    ];
    await router.handle('tell mom hi');
    expect(requests.last.$3['results'], [
      {'id': 'a', 'status': 'refused', 'message': 'Okay, cancelled.'},
    ]);
  });

  test('stopping JARVIS ends the command at once', () async {
    device
      ..status = PolicyStatus.refused
      ..code = 'stopped'
      ..message = 'JARVIS is stopped.';
    answers = [
      [
        tools([
          ('a', 'set_flashlight', {'on': true}),
          ('b', 'send_sms', {}),
        ]),
      ],
    ];
    expect((await router.handle('do things')).ok, isFalse);
    expect(device.proposals, hasLength(1));
    expect(requests, hasLength(1));
  });

  test('words with a code are not sent', () async {
    device.problem = 'That looks like it contains a code.';
    final reply = await router.handle('tell mom the OTP is 482913');
    expect(reply, (text: 'That looks like it contains a code.', ok: false));
    expect(requests, isEmpty);
  });

  test('a contact the phone does not know is looked for by Claude', () async {
    device
      ..status = PolicyStatus.refused
      ..code = 'contact_not_found'
      ..message = 'I could not find my sister in your contacts.';
    answers = [
      [text('Who is your sister?'), done],
    ];
    expect((await router.handle('call my sister')).text, 'Who is your sister?');
    await connections.save(null);
    expect(
      (await router.handle('call my sister')).text,
      'I could not find my sister in your contacts.',
    );
    expect(requests, hasLength(1));
  });

  test('without a PC only offline phrases work', () async {
    await connections.save(null);
    expect((await router.handle('write a poem')).text, notConnected);
  });

  test('a new token replaces the old one, but not a newer one', () async {
    answers = [
      [('X-Jarvis-Token', 'second'), text('Hi.'), done],
      [text('Hi.'), done],
    ];
    await router.handle('hello');
    await router.handle('hello again');
    expect([for (final r in requests) r.$2], ['Bearer first', 'Bearer second']);
    await connections.replaceToken('first', 'late');
    expect((await connections.read())!.token, 'second');
  });

  test('problems with the PC are explained', () async {
    for (final (answer, expected) in <(Object, String)>[
      (401, 'no longer knows this phone'),
      (500, 'could not answer'),
      ('not json', 'do not understand'),
      ([text('Half a')], 'stopped in the middle'),
      (
        [
          {'type': 'error', 'message': 'I cannot reach Claude right now.'},
        ],
        'cannot reach Claude',
      ),
    ]) {
      answers = [answer];
      final reply = await router.handle('hello');
      expect(reply.ok, isFalse);
      expect(reply.text, contains(expected));
    }
    answers = ['drop'];
    expect((await router.handle('hello')).text, 'I cannot reach your PC.');
    await server.close(force: true);
    expect((await router.handle('hello')).text, 'I cannot reach your PC.');
  });

  test('pairing trades the code for a token', () async {
    final address = Uri.parse('http://127.0.0.1:${server.port}');
    await connections.save(null);
    answers = [
      403,
      [
        {'token': 'new'},
      ],
    ];
    await expectLater(
      client.pair(address, 'WRONG'),
      throwsA(isA<BackendProblem>()),
    );
    expect(await connections.read(), isNull);
    await client.pair(address, 'ABCD-EFGH');
    expect((await connections.read())!.token, 'new');
    expect(requests.last.$2, isNull);
  });

  test('only https addresses are accepted', () {
    expect('${parseAddress(' my-pc.a.ts.net ')}', 'https://my-pc.a.ts.net');
    expect(
      '${parseAddress('https://my-pc.a.ts.net:8443/x?y=1')}',
      'https://my-pc.a.ts.net:8443',
    );
    for (final bad in ['http://my-pc', 'ftp://my-pc', '', 'https://a@b.c']) {
      expect(parseAddress(bad), isNull, reason: bad);
    }
  });

  test('a spoken reply is said once, as it arrives', () async {
    final spoken = SpokenCommands(device, router);
    answers = [
      [text('It is 3.5 deg'), text('rees. Wear a coat.'), done],
      [
        text('One. '),
        const {'type': 'error', 'message': 'Sorry.'},
      ],
    ];
    expect(await spoken.handle('heard', 'how cold is it'), '');
    expect(device.spoken, ['It is 3.5 degrees.', 'Wear a coat.']);
    expect(await spoken.handle('heard', 'hello'), 'Sorry.');
    // Beginning a session here would turn it into a typed command.
    expect(device.words, isEmpty);
  });
}
