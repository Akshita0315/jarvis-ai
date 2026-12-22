/// Turns spoken numbers, times and dates into tool arguments.
library;

const _units = {
  'zero': 0,
  'one': 1,
  'two': 2,
  'three': 3,
  'four': 4,
  'five': 5,
  'six': 6,
  'seven': 7,
  'eight': 8,
  'nine': 9,
  'ten': 10,
  'eleven': 11,
  'twelve': 12,
  'thirteen': 13,
  'fourteen': 14,
  'fifteen': 15,
  'sixteen': 16,
  'seventeen': 17,
  'eighteen': 18,
  'nineteen': 19,
};
const _tens = {
  'twenty': 20,
  'thirty': 30,
  'forty': 40,
  'fifty': 50,
  'sixty': 60,
  'seventy': 70,
  'eighty': 80,
  'ninety': 90,
};

final _word = [..._tens.keys, ..._units.keys.toList().reversed].join('|');
final _words =
    '(?:(?:${_tens.keys.join('|')})(?:[ -](?:one|two|three|four|five|six|seven|eight|nine))?|(?:a |one )?hundred|$_word)';

/// Patterns use a single space for any run of spaces.
final numberPattern = '(?:\\d{1,3}|$_words)';

int? parseNumber(String text) {
  final digits = int.tryParse(text);
  if (digits != null) return digits;
  if (text.endsWith('hundred')) return 100;
  var total = 0;
  for (final word in text.split(RegExp('[ -]'))) {
    final value = _units[word] ?? _tens[word];
    if (value == null) return null;
    total += value;
  }
  return total;
}

// ---------------------------------------------------------------- durations

const _unitSeconds = {'s': 1, 'm': 60, 'h': 3600};
final _durationPart =
    '(?:$numberPattern|an?)[ -](?:seconds?|secs?|minutes?|mins?|hours?|hrs?)';
final durationPattern =
    '(?:half an hour|an hour and a half|$_durationPart(?:(?: and)? $_durationPart)*)';

int? parseDuration(String text) {
  if (text == 'half an hour') return 1800;
  if (text == 'an hour and a half') return 5400;
  var seconds = 0;
  final part = RegExp('($numberPattern|an?)[ -]([smh])[a-z]*');
  for (final match in part.allMatches(text)) {
    final count = match[1]!.startsWith(RegExp(r'an?$'))
        ? 1
        : parseNumber(match[1]!);
    if (count == null) return null;
    seconds += count * _unitSeconds[match[2]]!;
  }
  return seconds;
}

// -------------------------------------------------------------------- times

final _half =
    r"(?:a\.?m\.?|p\.?m\.?|in the (?:morning|afternoon|evening)|at night)";
final _clock =
    "(?:noon|midnight|(?:half past|quarter past|quarter to) $numberPattern"
    "|\\d{1,2}[:.]\\d{2}|\\d{3,4}|$numberPattern(?: (?:o'clock|(?:oh )?$numberPattern))?)";
final timePattern = '(?:$_clock(?: ?$_half)?)';

/// A time of day. [halfKnown] is false for "7", which could be either half.
typedef SpokenTime = ({int hour, int minute, bool halfKnown});

SpokenTime? parseTime(String text) {
  if (text == 'noon') return (hour: 12, minute: 0, halfKnown: true);
  if (text == 'midnight') return (hour: 0, minute: 0, halfKnown: true);

  String? half;
  final suffix = RegExp(' ?($_half)\$').firstMatch(text);
  if (suffix != null) {
    half = suffix[1]!.replaceAll('.', '');
    text = text.substring(0, suffix.start);
  }

  int? hour, minute = 0;
  if (RegExp(r'^(half past|quarter past|quarter to) (.+)$').firstMatch(text)
      case final match?) {
    hour = parseNumber(match[2]!);
    if (hour == null || hour < 1 || hour > 12) return null;
    minute = {'half past': 30, 'quarter past': 15, 'quarter to': 45}[match[1]];
    if (match[1] == 'quarter to') hour = hour == 1 ? 12 : hour - 1;
  } else if (RegExp(r'^(\d{1,2})[:.]?(\d{2})$').firstMatch(text)
      case final match? when text.length > 2) {
    hour = int.parse(match[1]!);
    minute = int.parse(match[2]!);
    // "07:30" and "19:30" are 24-hour times.
    if (match[1]!.startsWith('0') && half == null) {
      return hour <= 23 && minute <= 59
          ? (hour: hour, minute: minute, halfKnown: true)
          : null;
    }
  } else {
    final words = text.replaceFirst(" o'clock", '').replaceFirst(' oh ', ' ');
    hour = parseNumber(words);
    // "seven thirty": the first word is the hour, the rest are minutes.
    final space = words.indexOf(' ');
    if (space > 0) {
      hour = parseNumber(words.substring(0, space));
      minute = parseNumber(words.substring(space + 1));
    }
  }
  if (hour == null || minute == null || hour > 23 || minute > 59) return null;

  if (half == null) {
    return (hour: hour, minute: minute, halfKnown: hour == 0 || hour > 12);
  }
  if (hour > 12) return (hour: hour, minute: minute, halfKnown: true);
  if (hour == 0) return null;
  final pm = switch (half) {
    'am' || 'in the morning' => false,
    // "2 at night" is early morning; "10 at night" is evening.
    'at night' => hour >= 6 && hour < 12,
    _ => true,
  };
  return (hour: hour % 12 + (pm ? 12 : 0), minute: minute, halfKnown: true);
}

DateTime _on(DateTime day, SpokenTime time) =>
    DateTime(day.year, day.month, day.day, time.hour, time.minute);

/// "7" with no other hint: whichever 7 o'clock comes next.
DateTime _next(SpokenTime time, DateTime now) {
  final hours = time.halfKnown
      ? [time.hour]
      : [time.hour % 12, time.hour % 12 + 12];
  final tomorrow = DateTime(now.year, now.month, now.day + 1);
  return [
    for (final day in [now, tomorrow])
      for (final hour in hours)
        _on(day, (hour: hour, minute: time.minute, halfKnown: true)),
  ].firstWhere((at) => at.isAfter(now));
}

/// "7" on another day: 7 to 11 is morning (from [earliest]), the rest afternoon.
SpokenTime _daytime(SpokenTime time, {int earliest = 7}) {
  if (time.halfKnown) return time;
  final hour = time.hour % 12;
  return (
    hour: hour >= earliest ? hour : hour + 12,
    minute: time.minute,
    halfKnown: true,
  );
}

// ------------------------------------------------------------------- alarms

const _dayNames = {
  'mon': 'monday',
  'tue': 'tuesday',
  'wed': 'wednesday',
  'thu': 'thursday',
  'fri': 'friday',
  'sat': 'saturday',
  'sun': 'sunday',
};
final _repeat =
    '(?:every ?day|daily|(?:on |every )?weekdays?|(?:on |every )?weekends?'
    '|every (?:${_dayNames.values.join('|')}))';
final alarmPattern =
    '(?:(?:(?:tomorrow|$_repeat) (?:at )?)?$timePattern'
    '|$timePattern (?:tomorrow(?: morning)?|$_repeat))';

Map<String, Object?>? parseAlarm(String text, DateTime now) {
  final timeText = RegExp(
    '^(?:(?:tomorrow|$_repeat) (?:at )?)?($timePattern)(?: (?:tomorrow(?: morning)?|$_repeat))?\$',
  ).firstMatch(text)?[1];
  final time = timeText == null ? null : parseTime(timeText);
  if (time == null) return null;

  final repeat = RegExp(_repeat).firstMatch(text)?[0];
  if (repeat != null) {
    final at = _daytime(time, earliest: 4);
    final all = _dayNames.keys.toList();
    return {
      'hour': at.hour,
      'minute': at.minute,
      'days': repeat.contains('weekday')
          ? all.sublist(0, 5)
          : repeat.contains('weekend')
          ? all.sublist(5)
          : [
              for (final MapEntry(:key, :value) in _dayNames.entries)
                if (!repeat.contains(RegExp(_dayNames.values.join('|'))) ||
                    repeat.contains(value))
                  key,
            ],
    };
  }

  if (text.contains('tomorrow')) {
    final at = _on(now, _daytime(time, earliest: 4));
    // Clock apps ring at the next 9 pm, so "9 pm tomorrow" cannot be set yet.
    if (at.isAfter(now)) return null;
    return {'hour': at.hour, 'minute': at.minute};
  }
  final at = _next(time, now);
  return {'hour': at.hour, 'minute': at.minute};
}

// ------------------------------------------------------------ dates and times

final whenPattern =
    '(?:in $durationPattern'
    '|(?:(?:today|tomorrow|tonight) )?at $timePattern'
    '|at $timePattern (?:today|tomorrow|tonight))';

/// Local time as `2026-01-31T19:00`, or null when unclear or already past.
String? parseWhen(String text, DateTime now) {
  DateTime at;
  if (text.startsWith('in ')) {
    final seconds = parseDuration(text.substring(3));
    if (seconds == null || seconds < 60) return null;
    at = now.add(Duration(seconds: seconds));
  } else {
    final timeText = RegExp('at ($timePattern)').firstMatch(text)?[1];
    final time = timeText == null ? null : parseTime(timeText);
    if (time == null) return null;
    if (text.contains('tomorrow')) {
      at = _on(DateTime(now.year, now.month, now.day + 1), _daytime(time));
    } else if (text.contains('tonight')) {
      at = _on(now, time);
      if (at.hour < 12) at = at.add(const Duration(hours: 12));
    } else {
      at = _next(time, now);
      if (text.contains('today') && at.day != now.day) return null;
    }
  }
  if (!at.isAfter(now)) return null;
  return at.toIso8601String().substring(0, 16);
}
