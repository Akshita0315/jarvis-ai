import 'dart:convert';

import 'package:jarvis_device/jarvis_device.dart';

import 'weather.dart';

sealed class ToolResult {
  const ToolResult();
}

class ToolSuccess extends ToolResult {
  const ToolSuccess(this.data);
  final Map<String, Object?> data;
}

/// Every rule allowed it, but dry run is on, so nothing was done.
class ToolDryRun extends ToolResult {
  const ToolDryRun(this.message);
  final String message;
}

class ToolFailure extends ToolResult {
  const ToolFailure(this.code, this.message);
  final String code;
  final String message;
}

/// Sends proposed tool calls to the native policy engine.
///
/// The engine decides whether anything runs: it checks the arguments, asks the
/// user and keeps the log. Nothing here can approve an action.
class ToolExecutor {
  ToolExecutor(this._device, {this._weather = getWeather});

  final JarvisDeviceApi _device;
  final Future<Map<String, Object?>> Function(String place) _weather;

  /// Who the last message or call was with, and the last message. Only kept
  /// here in memory, so that "send him another one" works without telling the
  /// language model who that is.
  String? _person;
  String? _message;
  DateTime _since = DateTime(0);

  bool get _isOld => DateTime.now().difference(_since) > rememberedFor;

  /// Whether "him" stands for somebody, and "the same message" for a text.
  bool get knowsPerson => _person != null && !_isOld;
  bool get knowsMessage => _message != null && !_isOld;

  /// Starts a command and returns its session, or null when JARVIS is stopped.
  ///
  /// [words] are what the user typed; leave them empty for a button.
  Future<String?> begin([String words = '']) => _device.beginCommand(words);

  Future<ToolResult> run(
    String session,
    String tool,
    Map<String, Object?> said,
  ) async {
    final args = _meant(said);
    if (args == null) {
      return const ToolFailure(
        'contact_not_found',
        'I do not know who you mean. Say the name.',
      );
    }
    final result = await _device.submit(session, tool, jsonEncode(args));
    if (_withPerson.contains(tool)) _keep(args, result);
    final message = result.message ?? 'That did not work.';
    if (tool == 'get_weather' && result.status == PolicyStatus.done) {
      try {
        return ToolSuccess(await _weather(args['place']! as String));
      } catch (_) {
        return const ToolFailure('no_weather', 'I could not get the weather.');
      }
    }
    return switch (result.status) {
      PolicyStatus.done => ToolSuccess(
        jsonDecode(result.dataJson) as Map<String, Object?>,
      ),
      PolicyStatus.dryRun => ToolDryRun(message),
      PolicyStatus.refused ||
      PolicyStatus.failed => ToolFailure(result.code ?? 'error', message),
    };
  }

  /// [args] with the name for "him", or null when nobody was talked about. The
  /// user still hears the full name before anything is sent.
  Map<String, Object?>? _meant(Map<String, Object?> args) {
    final meant = {...args};
    for (final key in const ['to', 'from', 'name']) {
      if (!_lastPerson.hasMatch('${meant[key]}'.trim())) continue;
      if (!knowsPerson) return null;
      meant[key] = _person;
    }
    if (knowsMessage && _sameMessage.hasMatch('${meant['message']}'.trim())) {
      meant['message'] = _message;
    }
    return meant;
  }

  void _keep(Map<String, Object?> args, PolicyResult result) {
    final isDone = result.status == PolicyStatus.done;
    // Also what the user stopped or was not sent: they may try again.
    if (const {'contact_not_found', 'several_contacts'}.contains(result.code)) {
      return;
    }
    final data = isDone ? jsonDecode(result.dataJson) as Map : const {};
    final person = data['to'] ?? data['with'] ?? args['to'] ?? args['from'];
    if (person is! String) return;
    if (_isOld || person != _person) _message = null;
    _person = person;
    _since = DateTime.now();
    if (args['message'] case final String message) _message = message;
  }

  static const _withPerson = {
    'send_chat_message',
    'send_sms',
    'place_call',
    'read_chat',
    'reply_to_notification',
  };
  static final _lastPerson = RegExp(
    r'^(?:him|her|them|(?:the )?(?:same|last|previous) '
    r'(?:person|one|contact|guy|number)|that person)$',
    caseSensitive: false,
  );
  static final _sameMessage = RegExp(
    r'^(?:the )?(?:same|last|previous) (?:message|text|thing)$',
    caseSensitive: false,
  );
}

/// How long JARVIS keeps what was said before. Never saved, so it is also gone
/// when the app is stopped.
const rememberedFor = Duration(hours: 12);
