import 'dart:convert';

import 'package:flutter/services.dart';

import '../tools/tool_catalog.dart';
import 'spoken_values.dart';

/// What a phrase asks for.
typedef ToolCall = ({
  String tool,
  Map<String, Object?> args,

  /// A question for each argument the phrase leaves out.
  Map<String, String> asks,

  /// The argument holding a name that may go on in the message after it, as in
  /// "message Asha Rao I'm late". Until it is looked up, it is one word.
  String? guessed,
});

/// The fast path: matches phrases against `shared/grammar.json`, offline.
///
/// The Windows assistant has a smaller matcher in `voice/command_grammar.py`.
/// Both must agree with `shared/grammar_cases.json`.
class CommandMatcher {
  CommandMatcher(
    String grammarJson, {
    required ToolCatalog catalog,
    String platform = 'android',
  }) {
    final grammar = jsonDecode(grammarJson) as Map<String, dynamic>;
    final before = (grammar['ignore_before'] as List).join('|');
    final after = (grammar['ignore_after'] as List).join('|');
    final choices = {
      for (final MapEntry(:key, :value)
          in (grammar['choices'] as Map<String, dynamic>).entries)
        key: _Choice(value as Map<String, dynamic>),
    };

    for (final rule
        in (grammar['rules'] as List).cast<Map<String, dynamic>>()) {
      final tool = rule['tool'] as String;
      final allowed = rule['platforms'] as List?;
      if (!(allowed?.contains(platform) ??
          catalog[tool]!.platforms.contains(platform))) {
        continue;
      }

      for (final phrase in (rule['phrases'] as List).cast<String>()) {
        final slots = <String, _Slot>{};
        final body = phrase.replaceAllMapped(RegExp(r'\{(\w+):(\w+)\}'), (m) {
          final slot = slots[m[1]!] = _slotTypes[m[2]] ?? choices[m[2]]!;
          return '(?<${m[1]}>${slot.pattern})';
        });
        // At the end of a message, "now" or "Jarvis" belongs to it.
        final ignored = RegExp(r'\{\w+:\w*message\}$').hasMatch(phrase)
            ? ''
            : '(?:[\\s,]+(?:$after))*';
        final pattern =
            '^\\s*(?:(?:$before)[\\s,]+)*(?:$body)$ignored[\\s.!?,]*\$'
                .replaceAll(' ?', r'\s*')
                .replaceAll(' ', r'\s+');
        _rules.add((
          tool: tool,
          args: rule['args'] as Map<String, dynamic>? ?? const {},
          asks: (rule['ask'] as Map? ?? const {}).cast<String, String>(),
          slots: slots,
          pattern: RegExp(pattern, caseSensitive: false),
        ));
      }
    }
  }

  static Future<CommandMatcher> load(
    ToolCatalog catalog, [
    AssetBundle? bundle,
  ]) async => CommandMatcher(
    await (bundle ?? rootBundle).loadString(
      'packages/jarvis_shared/grammar.json',
    ),
    catalog: catalog,
  );

  /// Names of the tools some phrase can start.
  Set<String> get tools => {for (final rule in _rules) rule.tool};

  final _rules =
      <
        ({
          String tool,
          Map<String, Object?> args,
          Map<String, String> asks,
          Map<String, _Slot> slots,
          RegExp pattern,
        })
      >[];

  /// The tool call for [text], or null when it needs the smart path.
  ToolCall? match(String text, {DateTime? now}) {
    text = text.replaceAll('\u2019', "'");
    now ??= DateTime.now();

    rules:
    for (final rule in _rules) {
      final found = rule.pattern.firstMatch(text);
      if (found == null) continue;

      final args = {...rule.args};
      String? guessed;
      for (final MapEntry(key: name, value: slot) in rule.slots.entries) {
        final value = slot.parse(found.namedGroup(name)!, now);
        if (value == null) continue rules;
        if (slot is _NameThenMessage) guessed = slot.name;
        // An alarm fills several arguments at once.
        value is Map<String, Object?> ? args.addAll(value) : args[name] = value;
      }
      return (tool: rule.tool, args: args, asks: rule.asks, guessed: guessed);
    }
    return null;
  }
}

abstract interface class _Slot {
  String get pattern;

  /// The argument, or null when the text makes no sense.
  Object? parse(String text, DateTime now);
}

class _Parsed implements _Slot {
  const _Parsed(this.pattern, this._parse);

  @override
  final String pattern;
  final Object? Function(String text, DateTime now) _parse;

  @override
  Object? parse(String text, DateTime now) => _parse(text, now);
}

/// A name and a message with nothing between them.
class _NameThenMessage implements _Slot {
  const _NameThenMessage(this.name);

  /// The argument for the name.
  final String name;

  @override
  String get pattern => r'\S+\s+\S.*?';

  @override
  Object? parse(String text, DateTime now) {
    final split = text.indexOf(RegExp(r'\s'));
    return _hasSecondCommand(text)
        ? null
        : {
            name: text.substring(0, split),
            'message': text.substring(split).trim(),
          };
  }
}

/// Two requests in one sentence need the smart path.
bool _hasSecondCommand(String text) => RegExp(
  r'\b(?:and|then) (?:(?:then|also|please) )*(?:call|send|text|message|tell|set|'
  r'open|turn|play|pause|remind|search|read|reply|create|add|start|navigate|'
  r'take|show|check|share|mute)\b',
  caseSensitive: false,
).hasMatch(text);

/// A fixed list of values, each with the ways to say it.
class _Choice implements _Slot {
  _Choice(Map<String, dynamic> json) {
    for (final MapEntry(key: value, value: spoken) in json.entries) {
      for (final phrase in (spoken as List).cast<String>()) {
        _values[phrase] = switch (value) {
          'true' => true,
          'false' => false,
          _ => value,
        };
      }
    }
  }

  final _values = <String, Object>{};

  @override
  String get pattern => '(?:${_values.keys.join('|')})';

  @override
  Object? parse(String text, DateTime now) => _values[_plain(text)];
}

String _plain(String text) =>
    text.toLowerCase().trim().replaceAll(RegExp(r'\s+'), ' ');

int? _within(int? value, int min, int max) =>
    value == null || value < min || value > max ? null : value;

final _slotTypes = <String, _Slot>{
  'text': _Parsed(r'\S.*?', (text, _) => text),
  'word': _Parsed(r'\S+?', (text, _) => text),
  'message': _Parsed(
    r'\S.*?',
    (text, _) => _hasSecondCommand(text) ? null : text,
  ),
  'to_message': const _NameThenMessage('to'),
  'from_message': const _NameThenMessage('from'),
  'verbatim': _Parsed(r'\S.*', (text, _) => text),
  'name': _Parsed(
    r'\S.*?',
    (text, _) =>
        RegExp(r'\b(?:and|then)\b', caseSensitive: false).hasMatch(text)
        ? null
        : text,
  ),
  'domain': _Parsed(
    r'(?:https?://)?[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/\S*?)?',
    (text, _) => text.contains('://') ? text : 'https://${text.toLowerCase()}',
  ),
  // Only used for percentages.
  'number': _Parsed(
    numberPattern,
    (text, _) => _within(parseNumber(_plain(text)), 0, 100),
  ),
  // Android timers run from a second to a day.
  'duration': _Parsed(
    durationPattern,
    (text, _) => _within(parseDuration(_plain(text)), 1, 86400),
  ),
  'alarm': _Parsed(alarmPattern, (text, now) => parseAlarm(_plain(text), now)),
  'when': _Parsed(whenPattern, (text, now) => parseWhen(_plain(text), now)),
};
