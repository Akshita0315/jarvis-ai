import '../tools/tool_executor.dart';
import 'command_matcher.dart';

typedef FastReply = ({String text, bool ok, String? code});

/// Runs a command on the phone, with no network, when a phrase matches.
class FastPath {
  FastPath(this._matcher, this._executor, this._ask);

  final CommandMatcher _matcher;
  final ToolExecutor _executor;

  /// Asks the user aloud. Null when there is no answer.
  final Future<String?> Function(String session, String question) _ask;

  /// The tool that [text] stands for, or null when no phrase matches.
  String? toolFor(String text) => _matcher.match(text)?.tool;

  /// Null when no phrase matches. [FastReply.code] says why it did not work.
  Future<FastReply?> run(String session, String text) async {
    final call = _matcher.match(text);
    if (call == null) return null;

    final args = {...call.args};
    if (call.guessed case final name?) await _findName(session, name, args);
    final asks = {
      ...call.asks,
      if (call.guessed case final name? when args['message'] == '')
        'message': 'What should I say to {$name}?',
    };
    for (final MapEntry(key: name, value: question) in asks.entries) {
      final asked = question.replaceAllMapped(
        RegExp(r'\{(\w+)\}'),
        (slot) => '${args[slot[1]]}',
      );
      final answer = await _ask(session, asked);
      if (answer == null) {
        return _failed('$asked Please say it all in one command.');
      }
      final value = cleanAnswer(name, answer);
      if (value == null) return _failed('Okay, cancelled.');
      args[name] = value;
    }
    return _propose(session, call.tool, args);
  }

  /// Finds where the name ends, by looking for the longest one in the contacts.
  Future<void> _findName(
    String session,
    String argument,
    Map<String, Object?> args,
  ) async {
    final words = '${args[argument]} ${args['message']}'.split(RegExp(r'\s+'));
    int? similar;
    for (var count = words.length.clamp(1, 3); count > 0; count--) {
      final found = await _executor.run(session, 'find_contact', {
        'name': words.take(count).join(' '),
      });
      if (found is! ToolSuccess) return;
      if ((found.data['contacts'] as List?)?.isEmpty ?? true) continue;
      if (found.data['only_similar'] != true) {
        similar = count;
        break;
      }
      // A shorter name that is right wins: "Asha rain" is not Asha Jain.
      similar ??= count;
    }
    if (similar == null) return;
    args[argument] = words.take(similar).join(' ');
    args['message'] = words.skip(similar).join(' ');
  }

  Future<FastReply> _propose(
    String session,
    String tool,
    Map<String, Object?> args,
  ) async {
    final result = await _executor.run(session, tool, args);
    final from = args['from'];
    switch (result) {
      case ToolSuccess(:final data):
        final reply = (text: describe(tool, data), ok: true, code: null);
        if (tool != 'list_notifications' || !_isEmpty(data)) return reply;
        if (from == null) {
          return args['app'] == 'WhatsApp' && data['not_read'] == 0
              ? (
                  text:
                      'You have no new WhatsApp messages. For older ones, say '
                      'read my WhatsApp chat with, and then a name.',
                  ok: true,
                  code: null,
                )
              : reply;
        }
        // WhatsApp takes a notification away once its chat was opened.
        final chat = await _executor.run(session, 'read_chat', {'from': from});
        return switch (chat) {
          ToolSuccess(:final data) => (
            text: describe('read_chat', data),
            ok: true,
            code: null,
          ),
          ToolDryRun(:final message) => (text: message, ok: true, code: null),
          ToolFailure(:final code, :final message) => (
            text: 'There are no new messages from $from. $message',
            ok: false,
            code: code,
          ),
        };
      case ToolDryRun(:final message):
        return (text: message, ok: true, code: null);
      // Nothing to reply to, so a new message is needed. It is confirmed too.
      case ToolFailure(code: 'no_message')
          when tool == 'reply_to_notification' && from != null:
        return _propose(session, 'send_chat_message', {
          'to': from,
          'message': args['message'],
        });
      case ToolFailure(:final code, :final message):
        return (text: message, ok: false, code: code);
    }
  }

  static bool _isEmpty(Map<String, Object?> data) =>
      (data['notifications']! as List).isEmpty && data['more'] == 0;

  static FastReply _failed(String text) =>
      (text: text, ok: false, code: 'no_answer');
}

/// The value in an answer to "Who is it for?" or "What should I say?". Null
/// when the user changed their mind.
String? cleanAnswer(String argument, String answer) {
  final text = answer.trim().replaceFirst(
    RegExp(
      argument == 'message'
          ? r'^(?:say|tell (?:him|her|them)) (?:that )?'
          : r"^(?:(?:it's |it is )?(?:to|for|in|from)|send it to) ",
      caseSensitive: false,
    ),
    '',
  );
  final isOver = RegExp(
    r"^(?:no|cancel(?: it| that)?|never ?mind|nothing|forget it|don't send(?: it)?)[.!]?$",
    caseSensitive: false,
  ).hasMatch(text.replaceAll('\u2019', "'"));
  if (isOver || text.isEmpty) return null;
  // Speech recognition may end a name like a sentence.
  return argument == 'message'
      ? text
      : text.replaceFirst(RegExp(r'[\s.!?,]+$'), '');
}

/// A short sentence for a tool's result, written to be spoken.
String describe(String tool, Map<String, Object?> data) => switch (tool) {
  'set_flashlight' => 'Flashlight ${_onOff(data['on'])}.',
  'get_device_status' => switch (data['battery_percent']) {
    null => 'Your phone does not report its battery level.',
    final percent =>
      'Battery is at $percent percent'
          '${data['charging'] == true ? ' and charging' : ''}.',
  },
  'set_volume' =>
    data['level'] == 0
        ? '${_streams[data['stream']]} muted.'
        : '${_streams[data['stream']]} volume ${data['level']} percent.',
  'set_brightness' => 'Brightness ${data['level']} percent.',
  'set_do_not_disturb' => 'Do Not Disturb ${_onOff(data['on'])}.',
  'open_app' => 'Opening ${data['opened']}.',
  'open_settings_panel' => 'Here are the ${_panels[data['panel']]} settings.',
  'set_alarm' =>
    'Alarm set for ${_time(data['hour']! as int, data['minute']! as int)}'
        '${_repeat(data['days'] as List?)}.',
  'set_timer' => 'Timer set for ${_duration(data['seconds']! as int)}.',
  'set_reminder' => _reminder(data),
  'web_search' => 'Searching for ${data['query']}.',
  'open_url' => 'Opening ${Uri.parse(data['url']! as String).host}.',
  'navigate_to' => 'Directions to ${data['destination']}.',
  'get_time' => _now(DateTime.parse(data['time']! as String)),
  'place_call' =>
    data['only_opened_dialler'] == true
        ? 'The number is ready in your phone app. Press call there.'
        : 'Calling ${data['to']}.',
  'send_sms' => 'Sending your message to ${data['to']}.',
  'scroll' => 'Scrolled ${data['direction']}.',
  'keep_scrolling' => 'Scrolling. Say Hey JARVIS to stop.',
  'stop_scrolling' =>
    data['stopped'] == true ? 'Stopped scrolling.' : 'Nothing was scrolling.',
  'open_feed' =>
    data['scrolling'] == true
        ? 'Scrolling ${data['feed']} on ${data['app']}. Say Hey JARVIS to stop.'
        : 'Opening ${data['feed']} on ${data['app']}.',
  'take_screenshot' => 'Screenshot taken.',
  'list_notifications' => _notifications(data),
  'open_notification' => 'Opening it in ${data['app']}.',
  'reply_to_notification' => 'Sending your reply to ${data['to']}.',
  'dismiss_notifications' =>
    data['count'] == 1
        ? 'Notification dismissed.'
        : '${data['count']} notifications dismissed.',
  'get_now_playing' => _playing(data),
  'share_file' => 'Choose who to share it with.',
  'send_chat_message' =>
    data['sent'] == true
        ? 'Sent to ${data['to']}.'
        : 'It is written in WhatsApp, but not sent. Check who it is for, '
              'then press send there.',
  'read_chat' => _chat(data),
  'save_memory' => 'Okay, I will remember that.',
  'search_memories' => _memories(data),
  'search_phone' => _found(data),
  'get_weather' => _weather(data),
  _ => 'Done.',
};

const _streams = {
  'media': 'Media',
  'ring': 'Ringer',
  'alarm': 'Alarm',
  'call': 'Call',
};

const _panels = {
  'wifi': 'Wi-Fi',
  'bluetooth': 'Bluetooth',
  'internet': 'internet',
  'nfc': 'NFC',
  'volume': 'volume',
  'display': 'display',
  'battery': 'battery',
  'location': 'location',
};

const _dayNames = {
  'mon': 'Monday',
  'tue': 'Tuesday',
  'wed': 'Wednesday',
  'thu': 'Thursday',
  'fri': 'Friday',
  'sat': 'Saturday',
  'sun': 'Sunday',
};

/// The first few aloud; a long list is no use when it is spoken.
String _notifications(Map<String, Object?> data) {
  final all = (data['notifications']! as List).cast<Map<String, Object?>>();
  final count = all.length + (data['more']! as int);
  final notRead = data['not_read']! as int;
  const most = 5;
  return [
    if (count == 0 && notRead == 0) 'You have no new notifications.',
    if (count > 0) 'You have ${_count(count, 'notification')}.',
    for (final one in all.take(most)) _notification(one),
    if (count > most) 'And ${count - most} more.',
    if (notRead > 0)
      '${_count(notRead, count > 0 ? 'other' : 'notification')} '
          '${notRead == 1 ? 'is' : 'are'} from apps or senders I do not read.',
  ].join(' ');
}

String _notification(Map<String, Object?> one) => switch (one['kind']) {
  'code' => 'You got a verification code from ${one['from']}.',
  'private' =>
    '${one['from']} in ${one['app']} sent something that could be a code, '
        'so I will not read it.',
  _ => _sentence(
    '${one['from']} in ${one['app']}'
    '${one['text'] == '' ? '' : ': ${_short(one['text']! as String)}'}',
  ),
};

/// The last few messages of a chat.
String _chat(Map<String, Object?> data) {
  final all = (data['messages']! as List).cast<Map<String, Object?>>();
  final name = data['with'];
  if (all.isEmpty) return 'I cannot see any messages with $name.';
  const most = 5;
  return [
    'The last messages with $name.',
    for (final one in all.skip(all.length > most ? all.length - most : 0))
      _sentence(
        '${one['from'] == 'you' ? 'You' : name}: '
        '${one['kind'] == 'text' ? _short(one['text']! as String) : 'something other than text'}',
      ),
  ].join(' ');
}

String _memories(Map<String, Object?> data) {
  final all = (data['memories']! as List).cast<String>();
  if (all.isEmpty) return 'You have not told me anything about that.';
  return [
    'You told me:',
    for (final one in all.take(5)) _sentence(one),
  ].join(' ');
}

String _found(Map<String, Object?> data) {
  String names(String kind, String key) {
    final all = (data[key] as List?)?.cast<String>() ?? const [];
    if (all.isEmpty) return '';
    final more = all.length > 3 ? ' and ${all.length - 3} more' : '';
    return '${all.length == 1 ? kind : '${kind}s'}: ${all.take(3).join(', ')}$more.';
  }

  final found = [
    names('App', 'apps'),
    names('Contact', 'contacts'),
    names('Picture', 'pictures'),
  ].where((text) => text.isNotEmpty);
  return [
    if (found.isEmpty)
      'I found no app, contact or picture called ${data['query']}. I cannot '
          'search documents.',
    ...found,
  ].join(' ');
}

String _weather(Map<String, Object?> data) {
  if (data['error'] case final String error) return error;
  final now = data['now']! as Map;
  final days = (data['days']! as List).cast<Map<String, Object?>>();
  String day(String name, Map<String, Object?> day) =>
      '$name ${day['sky']}, ${_round(day['low'])} to ${_round(day['high'])} '
      'degrees, with a ${day['rain_percent'] ?? 0} percent chance of rain.';
  return [
    'In ${data['place']} it is ${_round(now['celsius'])} degrees, ${now['sky']}.',
    if (days.isNotEmpty) day('Today', days[0]),
    if (days.length > 1) day('Tomorrow', days[1]),
  ].join(' ');
}

int _round(Object? number) => (number! as num).round();

String _short(String text) =>
    text.length <= 200 ? text : '${text.substring(0, 200)} and so on';

String _sentence(String text) =>
    RegExp(r'[.!?]$').hasMatch(text) ? text : '$text.';

String _playing(Map<String, Object?> data) {
  if (data['playing'] != true) return 'Nothing is playing.';
  final title = data['title'];
  if (title == '') return '${data['app']} is playing.';
  final artist = data['artist'];
  return '$title${artist == '' ? '' : ' by $artist'}, in ${data['app']}.';
}

String _count(int count, String thing) =>
    '$count $thing${count == 1 ? '' : 's'}';

String _onOff(Object? on) => on == true ? 'on' : 'off';

String _time(int hour, int minute) =>
    '${hour % 12 == 0 ? 12 : hour % 12}'
    ':${minute.toString().padLeft(2, '0')} ${hour < 12 ? 'AM' : 'PM'}';

String _now(DateTime now) =>
    'It is ${_time(now.hour, now.minute)} on '
    '${_dayNames.values.elementAt(now.weekday - 1)}, '
    '${now.day} ${_months[now.month - 1]}.';

const _months = [
  'January',
  'February',
  'March',
  'April',
  'May',
  'June',
  'July',
  'August',
  'September',
  'October',
  'November',
  'December',
];

String _repeat(List<Object?>? days) {
  if (days == null || days.isEmpty) return '';
  if (days.length == 7) return ', every day';
  return ', every ${[for (final day in days) _dayNames[day]].join(', ')}';
}

String _duration(int seconds) {
  String part(int count, String unit) =>
      count == 0 ? '' : '$count $unit${count == 1 ? '' : 's'}';
  return [
    part(seconds ~/ 3600, 'hour'),
    part(seconds ~/ 60 % 60, 'minute'),
    part(seconds % 60, 'second'),
  ].where((text) => text.isNotEmpty).join(' ');
}

String _reminder(Map<String, Object?> data) {
  final at = DateTime.parse(data['at']! as String);
  final now = DateTime.now();
  final days = DateTime.utc(
    at.year,
    at.month,
    at.day,
  ).difference(DateTime.utc(now.year, now.month, now.day)).inDays;
  final day = switch (days) {
    0 => 'today',
    1 => 'tomorrow',
    _ => 'on ${at.day}/${at.month}',
  };
  return 'I will remind you to ${data['text']} $day at '
      '${_time(at.hour, at.minute)}.';
}
