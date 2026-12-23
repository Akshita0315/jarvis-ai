import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_mobile/router/command_matcher.dart';
import 'package:jarvis_mobile/router/fast_path.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';
import 'package:jarvis_mobile/tools/tool_executor.dart';
import 'package:jarvis_mobile/tools/weather.dart';

import 'fake_device.dart';

/// Sending and reading messages with offline phrases only.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late CommandMatcher matcher;
  late FakeDevice device;
  late FastPath fastPath;
  late Set<String> contacts;
  late Set<String> similar;

  const nothingNew = {'notifications': <Object?>[], 'more': 0, 'not_read': 0};

  setUpAll(() async {
    matcher = await CommandMatcher.load(await ToolCatalog.load());
  });

  setUp(() {
    contacts = {'mom', 'asha', 'asha rao'};
    similar = {};
    device = FakeDevice()
      ..answer = (tool, args) => switch (tool) {
        'find_contact' => {
          'contacts': [
            if ({
              ...contacts,
              ...similar,
            }.contains('${args['name']}'.toLowerCase()))
              {},
          ],
          'only_similar': similar.contains('${args['name']}'.toLowerCase()),
        },
        'send_chat_message' => {'to': args['to'], 'sent': true},
        'list_notifications' => nothingNew,
        'read_chat' => {
          'with': 'Mom',
          'messages': [
            {'from': 'them', 'kind': 'text', 'text': 'Call me'},
          ],
        },
        _ => {'to': args['to'] ?? args['from']},
      };
    fastPath = FastPath(
      matcher,
      ToolExecutor(device, weather: (place) async => {'error': 'For $place'}),
      device.ask,
    );
  });

  Future<String> say(String words) async =>
      (await fastPath.run('s', words))!.text;
  List<Object?> last() => [device.proposals.last.$2, device.proposals.last.$3];

  test('the longest name in the contacts is who the message is for', () async {
    expect(await say("message Asha Rao I'm late"), 'Sent to Asha Rao.');
    expect(last(), [
      'send_chat_message',
      {'to': 'Asha Rao', 'message': "I'm late"},
    ]);
    similar = {'rasgulle', 'ras gullu', 'asha rain'};
    for (final (words, name) in [
      ('message rasgulle hello there', 'rasgulle'),
      ('message Ras Gullu hello there', 'Ras Gullu'),
      // One that is right wins over a longer one that only sounds alike.
      ('message Asha rain hello there', 'Asha'),
    ]) {
      await say(words);
      expect((last()[1]! as Map)['to'], name);
    }
    await say('tell mom dinner is ready');
    expect(last().last, {'to': 'mom', 'message': 'dinner is ready'});
    // Unknown names go on to the phone, which says that it cannot find them.
    await say('text Zed hello there');
    expect(last(), [
      'send_sms',
      {'to': 'Zed', 'message': 'hello there'},
    ]);
    expect(device.questions, isEmpty);
  });

  test('what is missing is asked for', () async {
    device.answers.addAll(['To mom.', "Say that I'm late"]);
    expect(await say('send a WhatsApp message'), 'Sent to mom.');
    expect(device.questions, ['Who is it for?', 'What should I say to mom?']);
    expect(last().last, {'to': 'mom', 'message': "I'm late"});

    device.questions.clear();
    device.answers.add('hello');
    await say('message Asha Rao');
    expect(device.questions, ['What should I say to Asha Rao?']);
    expect(last().last, {'to': 'Asha Rao', 'message': 'hello'});

    device.questions.clear();
    device.answers.add('are you there');
    await say('send a follow up message saying');
    expect(device.questions, ['What should I say?']);
    expect(last().last, {'to': 'Asha Rao', 'message': 'are you there'});
  });

  test('no answer or a no sends nothing', () async {
    for (final answer in [null, 'never mind', 'cancel']) {
      device.answers.add(answer);
      final reply = await fastPath.run('s', 'message mom');
      expect(reply!.ok, isFalse);
    }
    expect(device.proposals, isEmpty);
  });

  test('older messages are read in the chat when nothing is new', () async {
    expect(
      await say('read the messages from mom'),
      'The last messages with Mom. Mom: Call me.',
    );
    expect(
      [for (final one in device.proposals) one.$2],
      ['list_notifications', 'read_chat'],
    );
    device.failures['read_chat'] = 'locked';
    expect(
      await say('what did mom say'),
      'There are no new messages from mom. No: locked.',
    );
    expect(await say('read my WhatsApp messages'), contains('chat with'));
  });

  test('a reply without a notification becomes a new message', () async {
    device.failures['reply_to_notification'] = 'no_message';
    expect(await say('reply to mom saying yes'), 'Sent to mom.');
    expect(last(), [
      'send_chat_message',
      {'to': 'mom', 'message': 'yes'},
    ]);
    device.failures['reply_to_notification'] = 'cancelled';
    expect(await say('reply to mom saying yes'), 'No: cancelled.');
    expect(last().first, 'reply_to_notification');
  });

  test('the weather is looked up only after the engine allowed it', () async {
    expect(await say("what's the weather in Agra"), 'For Agra');
    device.failures['get_weather'] = 'stopped';
    expect(await say("what's the weather in Agra"), 'No: stopped.');
  });

  test("Open-Meteo's answer is reduced to what matters", () {
    final weather = readWeather(
      {'name': 'Agra', 'country': 'India'},
      {
        'current': {
          'temperature_2m': 18.1,
          'apparent_temperature': 17,
          'weather_code': 0,
        },
        'daily': {
          'time': ['2026-12-22'],
          'weather_code': [45],
          'temperature_2m_max': [21.5],
          'temperature_2m_min': [8],
          'precipitation_probability_max': [null],
        },
      },
    );
    expect(
      describe('get_weather', weather),
      'In Agra, India it is 18 degrees, clear. Today fog, 8 to 22 degrees, '
      'with a 0 percent chance of rain.',
    );
  });

  test('what a search of the phone found', () async {
    Object? found;
    device.answer = (tool, args) => found! as Map<String, Object?>;
    found = {
      'query': 'asha',
      'apps': <Object?>[],
      'contacts': ['Asha Rao'],
      'pictures': ['a.jpg', 'b.jpg', 'c.jpg', 'd.jpg'],
    };
    expect(
      await say('search my phone for asha'),
      'Contact: Asha Rao. Pictures: a.jpg, b.jpg, c.jpg and 1 more.',
    );
    expect(last(), [
      'search_phone',
      {'query': 'asha'},
    ]);
    found = {'query': 'asha', 'contacts': null};
    final nothing = await say('find asha on my phone');
    expect(
      nothing,
      startsWith('I found no app, contact or picture called asha.'),
    );
  });
}
