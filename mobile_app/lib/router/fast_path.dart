import '../tools/tool_executor.dart';
import 'command_matcher.dart';

/// Runs a command on the phone, with no network, when a phrase matches.
class FastPath {
  FastPath(this._matcher, this._executor);

  final CommandMatcher _matcher;
  final ToolExecutor _executor;

  /// Null when no phrase matches. [code] says why it did not work.
  Future<({String text, bool ok, String? code})?> run(
    String session,
    String text,
  ) async {
    final call = _matcher.match(text);
    if (call == null) return null;

    return switch (await _executor.run(session, call.tool, call.args)) {
      ToolSuccess(:final data) => (
        text: describe(call.tool, data),
        ok: true,
        code: null,
      ),
      ToolDryRun(:final message) => (text: message, ok: true, code: null),
      ToolFailure(:final code, :final message) => (
        text: message,
        ok: false,
        code: code,
      ),
    };
  }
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
  'send_chat_message' => 'It is ready in WhatsApp. Press send there.',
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
