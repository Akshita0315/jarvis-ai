import 'dart:async';
import 'dart:convert';
import 'dart:io';

/// Something went wrong with Claude. [message] is written to be spoken.
class ClaudeProblem implements Exception {
  const ClaudeProblem(this.message, {this.canRetry = false});
  final String message;
  final bool canRetry;
}

/// One complete answer. [content] goes back unchanged in the next request.
typedef ClaudeMessage = ({
  List<Map<String, Object?>> content,
  String? stopReason,
});

const unfinished = ClaudeProblem('I could not finish that. Please try again.');

/// Sends requests to the Claude API. There is no official library for Dart.
class ClaudeClient {
  ClaudeClient({Uri? address, this._pause = const Duration(seconds: 2)})
    : _address = address ?? Uri.https('api.anthropic.com');

  final Uri _address;

  /// Before trying again.
  final Duration _pause;

  static const _connectTime = Duration(seconds: 8);

  /// The longest silence. Claude's stream has a sign of life more often.
  static const _quietTime = Duration(seconds: 60);

  /// Throws when [key] does not work. This costs nothing.
  Future<void> check(String key) async {
    await for (final _ in _request('GET', '/v1/models', key)) {}
  }

  /// Gives [onText] the reply as it arrives, and returns the whole of it.
  Future<ClaudeMessage> send(
    String key,
    Map<String, Object?> body, {
    required void Function(String text) onText,
  }) async {
    for (var triesLeft = 2; ; triesLeft--) {
      var hasSpoken = false;
      try {
        return await _read(_request('POST', '/v1/messages', key, body), (text) {
          hasSpoken = true;
          onText(text);
        });
      } on ClaudeProblem catch (problem) {
        // What was said aloud cannot be taken back.
        if (!problem.canRetry || hasSpoken || triesLeft == 0) rethrow;
        await Future<void>.delayed(_pause);
      }
    }
  }

  Stream<String> _request(
    String method,
    String path,
    String key, [
    Map<String, Object?>? body,
  ]) async* {
    final client = HttpClient()..connectionTimeout = _connectTime;
    try {
      final request = await client.openUrl(
        method,
        _address.replace(path: path),
      );
      // The key belongs to this address only.
      request.followRedirects = false;
      request.headers
        ..set('x-api-key', key)
        ..set('anthropic-version', '2026-10-21')
        ..contentType = ContentType.json;
      if (body != null) {
        request.headers.set(
          'anthropic-beta',
          'server-side-fallback-2026-07-01',
        );
        request.add(utf8.encode(jsonEncode(body)));
      }
      final response = await request.close().timeout(_quietTime);
      if (response.statusCode != HttpStatus.ok) {
        throw _problem(response.statusCode);
      }
      // Not `yield*`, which would hand errors on past the catches below.
      await for (final line
          in response
              .timeout(_quietTime)
              .transform(utf8.decoder)
              .transform(const LineSplitter())) {
        yield line;
      }
    } on IOException {
      throw _unreachable;
    } on TimeoutException {
      throw _unreachable;
    } on FormatException {
      // For example a key with characters that no header may have.
      throw unfinished;
    } finally {
      client.close(force: true);
    }
  }

  static const _unreachable = ClaudeProblem(
    'I cannot reach Claude. Check your internet connection.',
    canRetry: true,
  );

  static ClaudeProblem _problem(int status) => switch (status) {
    401 => const ClaudeProblem(
      'Claude did not accept your key. Check it in JARVIS.',
    ),
    402 => const ClaudeProblem('Your Claude account has no credit left.'),
    403 => const ClaudeProblem('Your key may not be used for this.'),
    408 || 409 || 429 || >= 500 => const ClaudeProblem(
      'Claude is busy right now. Please try again soon.',
      canRetry: true,
    ),
    _ => const ClaudeProblem('Claude could not take that request.'),
  };

  /// Puts the events of a reply together.
  /// https://platform.claude.com/docs/en/build-with-claude/streaming
  static Future<ClaudeMessage> _read(
    Stream<String> lines,
    void Function(String text) onText,
  ) async {
    final content = <int, Map<String, Object?>>{};
    final inputs = <int, StringBuffer>{};
    String? stopReason;

    await for (final line in lines) {
      if (!line.startsWith('data:')) continue;
      final Map<String, Object?> event;
      try {
        event = jsonDecode(line.substring(5)) as Map<String, Object?>;
      } on FormatException {
        throw unfinished;
      }
      final index = event['index'] as int? ?? 0;
      switch (event['type']) {
        case 'content_block_start':
          content[index] = {...event['content_block']! as Map};
          if (content[index]!['text'] case final String text
              when text.isNotEmpty) {
            onText(text);
          }
        case 'content_block_delta':
          final delta = event['delta']! as Map;
          final block = content[index]!;
          void extend(String name) =>
              block[name] = '${block[name] ?? ''}${delta[name]}';
          switch (delta['type']) {
            case 'text_delta':
              extend('text');
              onText(delta['text'] as String);
            case 'thinking_delta':
              extend('thinking');
            case 'signature_delta':
              extend('signature');
            case 'input_json_delta':
              (inputs[index] ??= StringBuffer()).write(delta['partial_json']);
          }
        case 'content_block_stop':
          final json = inputs[index]?.toString() ?? '';
          if (json.isEmpty) continue;
          try {
            content[index]!['input'] = jsonDecode(json);
          } on FormatException {
            // A tool call that broke off. It must never run.
            throw const ClaudeProblem(
              'I could not finish that. Please try again.',
              canRetry: true,
            );
          }
        case 'message_delta':
          stopReason = (event['delta']! as Map)['stop_reason'] as String?;
        case 'message_stop':
          final order = content.keys.toList()..sort();
          return (
            content: [for (final index in order) content[index]!],
            stopReason: stopReason,
          );
        case 'error':
          final type = (event['error'] as Map?)?['type'];
          throw switch (type) {
            'overloaded_error' ||
            'api_error' ||
            'rate_limit_error' => _problem(HttpStatus.serviceUnavailable),
            _ => unfinished,
          };
      }
    }
    // Without the end, a tool call in it could be incomplete.
    throw const ClaudeProblem(
      'I could not finish that. Please try again.',
      canRetry: true,
    );
  }
}
