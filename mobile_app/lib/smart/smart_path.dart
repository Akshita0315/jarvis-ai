import 'package:jarvis_device/jarvis_device.dart';

import '../router/reply.dart';
import '../tools/tool_executor.dart';
import 'backend_client.dart';
import 'connection.dart';

/// Answers commands that no offline phrase matches, with Claude on the PC.
///
/// Claude proposes tool calls. Each one goes to the policy engine like any
/// other, and only what the engine reports goes back.
class SmartPath {
  SmartPath(this._device, this._executor, this._connections, this._client);

  final JarvisDeviceApi _device;
  final ToolExecutor _executor;
  final ConnectionStore _connections;
  final BackendClient _client;

  Future<bool> get isConnected async => await _connections.read() != null;

  /// [onSentence] gets each sentence of the reply as soon as it is complete.
  Future<Reply> run(
    String session, {
    void Function(String sentence)? onSentence,
  }) async {
    final connection = await _connections.read();
    if (connection == null) return (text: notConnected, ok: false);

    // The words come from native code, which holds back codes and passwords.
    final request = await _device.forBackend(session);
    if (request.problem case final problem?) return (text: problem, ok: false);

    final said = StringBuffer();
    final sentences = SentenceSplitter(onSentence ?? (_) {});
    var path = '/phone/commands';
    var body = <String, Object?>{
      'words': request.words,
      'tools': request.tools,
      'now': _now(),
      'locked': request.locked,
      'keep_history': connection.keepHistory,
    };

    try {
      while (true) {
        // Read again each time, because the token can change in between.
        final current = await _connections.read();
        if (current == null) return (text: notConnected, ok: false);

        Map<String, Object?>? last;
        await for (final event in _client.send(current, path, body)) {
          if (event['type'] == 'text') {
            said.write(event['text']);
            sentences.add(event['text']! as String);
          } else {
            last = event;
          }
        }
        sentences.finish();

        switch (last?['type']) {
          case 'done':
            final text = said.toString().trim();
            return (text: text.isEmpty ? 'Done.' : text, ok: true);
          case 'error':
            return (text: last!['message']! as String, ok: false);
          case 'tools':
            if (said.isNotEmpty) said.write(' ');
            final results = <Map<String, Object?>>[];
            for (final call in (last!['calls']! as List).cast<Map>()) {
              final result = await _executor.run(
                session,
                call['tool'] as String,
                (call['arguments'] as Map).cast<String, Object?>(),
              );
              // The user stopped JARVIS or the command ran out of time.
              if (result case ToolFailure(
                code: 'stopped' || 'no_session',
                :final message,
              )) {
                return (text: message, ok: false);
              }
              results.add({'id': call['id'], ..._describe(result)});
            }
            path = '/phone/commands/${last['command_id']}/results';
            body = {'results': results};
          default:
            return (text: 'Your PC stopped in the middle.', ok: false);
        }
      }
    } on BackendProblem catch (problem) {
      return (text: problem.message, ok: false);
    }
  }

  static Map<String, Object?> _describe(ToolResult result) => switch (result) {
    ToolSuccess(:final data) => {'status': 'done', 'data': data},
    ToolDryRun(:final message) => {'status': 'dry_run', 'message': message},
    ToolFailure(:final message) => {'status': 'refused', 'message': message},
  };

  static const _days = [
    'Monday',
    'Tuesday',
    'Wednesday',
    'Thursday',
    'Friday',
    'Saturday',
    'Sunday',
  ];

  static String _now() {
    final now = DateTime.now();
    return '${_days[now.weekday - 1]} ${now.toString().substring(0, 16)}';
  }
}

/// Cuts text that arrives in pieces into sentences.
class SentenceSplitter {
  SentenceSplitter(this._onSentence);

  final void Function(String sentence) _onSentence;
  String _rest = '';

  // Needs the space after it, so "3.5" and "example.com" stay whole.
  static final _end = RegExp(r'[.!?]["\u201d)]?\s+|\n+');

  void add(String text) {
    _rest += text;
    for (final end in _end.allMatches(_rest).toList().reversed.take(1)) {
      // Everything complete so far goes out together, which sounds smoother.
      _emit(_rest.substring(0, end.end));
      _rest = _rest.substring(end.end);
    }
  }

  /// Nothing more is coming, so the rest is a sentence too.
  void finish() {
    _emit(_rest);
    _rest = '';
  }

  void _emit(String text) {
    if (text.trim().isNotEmpty) _onSentence(text.trim());
  }
}
