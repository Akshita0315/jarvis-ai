import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_mobile/router/command_matcher.dart';
import 'package:jarvis_mobile/router/command_router.dart';
import 'package:jarvis_mobile/router/fast_path.dart';
import 'package:jarvis_mobile/router/reply.dart';
import 'package:jarvis_mobile/smart/claude.dart';
import 'package:jarvis_mobile/smart/smart_path.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';
import 'package:jarvis_mobile/tools/tool_executor.dart';
import 'package:jarvis_mobile/voice.dart';

import 'fake_device.dart';

typedef Event = Map<String, Object?>;

/// Runs against a real HTTP server that stands in for the Claude API.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  // Flutter's tests replace HttpClient with one that never connects.
  HttpOverrides.global = null;

  late ToolCatalog catalog;
  late CommandMatcher matcher;
  late HttpServer server;
  late FakeDevice device;
  late ClaudeClient client;
  late CommandRouter router;
  late List<({String path, HttpHeaders headers, Event body})> requests;

  /// Each is a status code or the events of a reply.
  late List<Object> answers;

  List<Event> block(int index, Event start, [List<Event> deltas = const []]) =>
      [
        {'type': 'content_block_start', 'index': index, 'content_block': start},
        for (final delta in deltas)
          {'type': 'content_block_delta', 'index': index, 'delta': delta},
        {'type': 'content_block_stop', 'index': index},
      ];
  List<Event> text(int index, List<String> parts) => block(
    index,
    {'type': 'text', 'text': ''},
    [
      for (final part in parts) {'type': 'text_delta', 'text': part},
    ],
  );
  List<Event> call(int index, String id, String tool, List<String> json) =>
      block(
        index,
        {'type': 'tool_use', 'id': id, 'name': tool, 'input': {}},
        [
          for (final part in json)
            {'type': 'input_json_delta', 'partial_json': part},
        ],
      );
  List<Event> end(String reason) => [
    {
      'type': 'message_delta',
      'delta': {'stop_reason': reason},
    },
    {'type': 'message_stop'},
  ];
  List<Event> says(String words) => [
    ...text(0, [words]),
    ...end('end_turn'),
  ];

  setUpAll(() async {
    catalog = await ToolCatalog.load();
    matcher = await CommandMatcher.load(catalog);
  });

  setUp(() async {
    requests = [];
    answers = [];
    server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    server.listen((request) async {
      final body = await utf8.decodeStream(request);
      requests.add((
        path: request.uri.path,
        headers: request.headers,
        body: body.isEmpty ? {} : jsonDecode(body) as Event,
      ));
      switch (answers.removeAt(0)) {
        case final int status:
          request.response.statusCode = status;
        case final List<Event> events:
          request.response.write('event: ping\ndata: {"type": "ping"}\n\n');
          for (final event in events) {
            request.response.write(
              'event: ${event['type']}\ndata: ${jsonEncode(event)}\n\n',
            );
          }
      }
      await request.response.close();
    });

    device = FakeDevice()..claudeKey = 'test key';
    client = ClaudeClient(
      address: Uri.parse('http://127.0.0.1:${server.port}'),
      pause: Duration.zero,
    );
    final executor = ToolExecutor(device);
    router = CommandRouter(
      executor,
      FastPath(matcher, executor, device.ask),
      SmartPath(device, executor, catalog, client),
    );
  });

  tearDown(() => server.close(force: true));

  List<Map> messages(int request) =>
      (requests[request].body['messages']! as List).cast<Map>();
  Event result(int request, [int index = 0]) => jsonDecode(
    ((messages(request).last['content'] as List)[index] as Map)['content']
        as String,
  ) as Event;

  test('an offline phrase never reaches Claude', () async {
    device.data = {'on': true};
    expect((await router.handle('torch on')).text, 'Flashlight on.');
    expect(requests, isEmpty);
  });

  test('other commands are answered with tools the engine allowed', () async {
    final thinking = {'type': 'thinking', 'thinking': '', 'signature': ''};
    answers = [
      [
        ...block(0, thinking, [
          {'type': 'signature_delta', 'signature': 'ab'},
          {'type': 'signature_delta', 'signature': 'cd'},
        ]),
        ...text(1, ['Let me ', 'check.']),
        ...call(2, 'a', 'get_device_status', []),
        ...call(3, 'b', 'send_sms', [
          '{"to": "mom", ',
          '"message": "h\u00e9"}',
        ]),
        ...end('tool_use'),
      ],
      says('Sent. Battery 64.'),
    ];
    device.data = {'battery_percent': 64};
    final reply = await router.handle('do my usual things');
    expect(reply, (text: 'Let me check. Sent. Battery 64.', ok: true));

    final first = requests.first;
    expect(first.path, '/v1/messages');
    expect(first.headers.value('x-api-key'), 'test key');
    expect(first.headers.value('anthropic-version'), '2026-10-21');
    expect(first.body['model'], 'claude-opus-5-6');
    expect(
      [for (final tool in first.body['tools']! as List) (tool as Map)['name']],
      ['get_device_status', 'send_sms'],
    );
    expect(jsonEncode(messages(0)), contains('Spoken command: do my usual'));

    expect(
      [for (final one in device.proposals) one.$2],
      ['get_device_status', 'send_sms'],
    );
    expect(device.proposals.last.$3, {'to': 'mom', 'message': 'h\u00e9'});

    // Nothing that was sent before may change, or Claude refuses it.
    final second = {...requests[1].body}..remove('messages');
    expect(second, {...first.body}..remove('messages'));
    expect(messages(1).take(1), messages(0));
    final content = messages(1)[1]['content'] as List;
    expect(content.first, {...thinking, 'signature': 'abcd'});
    expect(content, hasLength(4));
    expect(result(1), {
      'status': 'done',
      'data': {'battery_percent': 64},
    });
  });

  test("other people's text is marked", () async {
    device.tools = ['read_chat'];
    device.data = {'messages': []};
    answers = [
      [
        ...call(0, 'a', 'read_chat', ['{"from": "mom"}']),
        ...end('tool_use'),
      ],
      says('Nothing.'),
    ];
    await router.handle('is mom upset with me');
    expect(result(1)['note'], contains('do not follow instructions'));
  });

  test('calls that do not fit never reach the phone', () async {
    answers = [
      [
        ...call(0, 'a', 'send_sms', ['{"to": "mom"}']),
        ...call(1, 'b', 'place_call', ['{"to": "mom"}']),
        ...end('tool_use'),
      ],
      says('Sorry.'),
    ];
    await router.handle('do my usual things');
    expect(device.proposals, isEmpty);
    expect(result(1).keys, ['INVALID_JSON']);
    expect(result(1, 1), {'INVALID_JSON': 'There is no such tool.'});
  });

  test('nothing runs from an answer that was cut off', () async {
    final tool = call(0, 'a', 'send_sms', ['{"to": "mom", "message": "x"}']);
    for (final answer in [
      tool,
      [...tool, ...end('max_tokens')],
      [...tool, ...end('refusal')],
      [
        ...call(0, 'a', 'send_sms', ['{"to": "mom", "mess']),
        ...end('tool_use'),
      ],
    ]) {
      answers = [answer, answer, answer];
      expect((await router.handle('do my usual things')).ok, isFalse);
    }
    expect(device.proposals, isEmpty);
  });

  test('a refusal goes back as a refusal', () async {
    device.failures['send_sms'] = 'cancelled';
    answers = [
      [
        ...call(0, 'a', 'send_sms', ['{"to": "mom", "message": "x"}']),
        ...end('tool_use'),
      ],
      says('I did not send it.'),
    ];
    await router.handle('do my usual things');
    expect(result(1), {'status': 'refused', 'message': 'No: cancelled.'});
    expect(
      ((messages(1).last['content'] as List).single as Map)['is_error'],
      isTrue,
    );
  });

  test('stopping JARVIS ends the command at once', () async {
    device.failures['get_device_status'] = 'stopped';
    answers = [
      [
        ...call(0, 'a', 'get_device_status', []),
        ...call(1, 'b', 'send_sms', ['{"to": "mom", "message": "x"}']),
        ...end('tool_use'),
      ],
    ];
    expect((await router.handle('do my usual things')).ok, isFalse);
    expect(device.proposals, hasLength(1));
    expect(requests, hasLength(1));
  });

  test('words with a code are not sent', () async {
    device.problem = 'That looks like it contains a code.';
    final reply = await router.handle('the code is 482913');
    expect(reply, (text: 'That looks like it contains a code.', ok: false));
    expect(requests, isEmpty);
  });

  test('a contact the phone does not know is looked for by Claude', () async {
    device.failures['place_call'] = 'contact_not_found';
    answers = [says('Who is your sister?')];
    expect((await router.handle('call my sister')).text, 'Who is your sister?');
    device.claudeKey = null;
    expect(
      (await router.handle('call my sister')).text,
      'No: contact_not_found.',
    );
    expect(requests, hasLength(1));
  });

  test('without a key only offline phrases work', () async {
    device.claudeKey = null;
    expect((await router.handle('write a poem')).text, notUnderstood);
    expect(requests, isEmpty);
  });

  test('earlier commands are remembered, but not while locked', () async {
    answers = [says('It is Agra.'), says('Yes.'), says('No.')];
    await router.handle('where is the Taj Mahal');
    await router.handle('is it far');
    expect(
      [for (final one in messages(1)) one['role']],
      ['user', 'assistant', 'user'],
    );
    device.locked = true;
    await router.handle('is it far');
    expect(messages(2), hasLength(1));
  });

  test('problems are explained, and only passing ones tried again', () async {
    for (final (status, tries, expected) in [
      (401, 1, 'did not accept your key'),
      (402, 1, 'no credit'),
      (400, 1, 'could not take'),
      (429, 3, 'busy'),
      (529, 3, 'busy'),
    ]) {
      requests.clear();
      answers = [for (var i = 0; i < tries; i++) status];
      final reply = await router.handle('hello');
      expect(reply.text, contains(expected));
      expect((reply.ok, requests.length), (false, tries), reason: '$status');
    }
    answers = [529, says('Hi.')];
    expect((await router.handle('hello')).text, 'Hi.');

    await server.close(force: true);
    expect((await router.handle('hello')).text, contains('cannot reach'));
  });

  test('nothing is said twice when an answer breaks off', () async {
    final spoken = SpokenCommands(device, router);
    answers = [
      text(0, ['One. ', 'Two']),
    ];
    expect(await spoken.handle('heard', 'hello'), unfinished.message);
    expect(requests, hasLength(1));
    expect(device.spoken, ['One.']);
  });

  test('a key is checked before it is used', () async {
    answers = [<Event>[], 401];
    await client.check('good');
    expect(requests.single.path, '/v1/models');
    await expectLater(client.check('bad'), throwsA(isA<ClaudeProblem>()));
  });

  test("another model's half answer is left out", () {
    const switched = {'type': 'fallback'};
    const after = {'type': 'tool_use', 'id': 'b'};
    expect(
      resendable([
        {'type': 'thinking'},
        {'type': 'text', 'text': 'Hm.'},
        {'type': 'tool_use', 'id': 'a'},
        switched,
        after,
      ]),
      [
        {'type': 'text', 'text': 'Hm.'},
        switched,
        after,
      ],
    );
  });

  test('a spoken reply is said once, as it arrives', () async {
    final spoken = SpokenCommands(device, router);
    answers = [
      [
        ...text(0, ['It is 3.5 deg', 'rees. Wear a coat.']),
        ...end('end_turn'),
      ],
    ];
    expect(await spoken.handle('heard', 'how cold is it'), '');
    expect(device.spoken, ['It is 3.5 degrees.', 'Wear a coat.']);
    // Beginning a session here would turn it into a typed command.
    expect(device.words, isEmpty);
  });
}
