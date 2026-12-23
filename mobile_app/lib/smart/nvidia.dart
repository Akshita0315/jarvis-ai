import 'dart:async';
import 'dart:convert';
import 'dart:io';

/// Something went wrong with the language model. [message] is written to be
/// spoken.
class AiProblem implements Exception {
  const AiProblem(this.message, {this.canRetry = false});
  final String message;
  final bool canRetry;
}

const unfinished = AiProblem('I could not finish that. Please try again.');

/// One tool call. [arguments] is JSON that nobody has checked yet.
typedef AiCall = ({String id, String name, String arguments});

/// One complete answer.
typedef AiMessage = ({String text, List<AiCall> calls, String? stopReason});

/// Sends requests to NVIDIA's hosted models, which the Windows assistant uses
/// too. https://docs.api.nvidia.com/nim/reference/llm-apis
class NvidiaClient {
  NvidiaClient({Uri? address, this._pause = const Duration(seconds: 3)})
    : _address = address ?? Uri.https('integrate.api.nvidia.com');

  final Uri _address;

  /// Before trying again. It gets longer each time.
  final Duration _pause;

  static const model = 'nvidia/nemotron-3.5-lightning-30b-a3b';
  static const _connectTime = Duration(seconds: 8);

  /// How many words' worth the model may think before it answers. Without a
  /// limit it sometimes goes on for 10 seconds, and is not more often right.
  static const _mostThinking = 160;

  /// A quick answer that takes longer than this is not quick.
  static const _quickTime = Duration(seconds: 4);

  /// Kept open between requests: connecting takes about half a second, and one
  /// command can need six requests.
  HttpClient? _open;

  /// A command ends by itself after 60 seconds without a step.
  static const _longest = Duration(seconds: 50);

  /// Throws when [key] does not work. NVIDIA's list of models accepts any key,
  /// so only a real request can tell.
  Future<void> check(String key) => _request(key, {
    'model': model,
    'max_tokens': 1,
    'messages': [
      {'role': 'user', 'content': 'Hi'},
    ],
  });

  /// An answer without thinking first, in about a third of the time. Null when
  /// that did not work. Only for what the caller can check: without thinking,
  /// this model makes up prices and picks wrong tools.
  Future<AiMessage?> quick(
    String key, {
    required List<Map<String, Object?>> messages,
    required List<Map<String, Object?>> tools,
  }) async {
    try {
      return _read(
        await _request(key, {
          'model': model,
          'max_tokens': 400,
          'temperature': 0.2,
          'chat_template_kwargs': {'enable_thinking': false},
          'messages': messages,
          if (tools.isNotEmpty) 'tools': tools,
        }, _quickTime),
      );
    } on AiProblem {
      return null;
    }
  }

  /// Returns the answer to [messages], in the format of OpenAI's chat API.
  Future<AiMessage> send(
    String key, {
    required List<Map<String, Object?>> messages,
    required List<Map<String, Object?>> tools,
  }) async {
    final body = {
      'model': model,
      'max_tokens': 4000,
      'temperature': 0.2,
      // Without it, this model makes up prices instead of looking them up.
      'chat_template_kwargs': {'enable_thinking': true},
      'reasoning_budget': _mostThinking,
      'messages': messages,
      if (tools.isNotEmpty) 'tools': tools,
    };
    for (var tries = 1; ; tries++) {
      try {
        return _read(await _request(key, body));
      } on AiProblem catch (problem) {
        if (!problem.canRetry || tries == 3) rethrow;
        await Future<void>.delayed(_pause * tries);
      }
    }
  }

  Future<Object?> _request(
    String key,
    Map<String, Object?> body, [
    Duration longest = _longest,
  ]) async {
    final wasOpen = _open != null;
    final client = _open ??= HttpClient()
      ..connectionTimeout = _connectTime
      ..idleTimeout = const Duration(minutes: 2);
    try {
      return await _post(client, key, body).timeout(longest);
    } on IOException {
      _close(client);
      // The other side closes a connection that was not used for a while.
      if (wasOpen) return _request(key, body, longest);
      throw const AiProblem(
        'I cannot reach the language model. Check your internet connection.',
        canRetry: true,
      );
    } on TimeoutException {
      _close(client);
      // Waiting as long again would leave the user in silence.
      throw const AiProblem('That took too long. Please try again.');
    } on FormatException {
      // For example a key with characters that no header may have.
      throw unfinished;
    }
  }

  void _close(HttpClient client) {
    client.close(force: true);
    if (identical(_open, client)) _open = null;
  }

  Future<Object?> _post(
    HttpClient client,
    String key,
    Map<String, Object?> body,
  ) async {
    final request = await client.postUrl(
      _address.replace(path: '/v1/chat/completions'),
    );
    // The key belongs to this address only.
    request.followRedirects = false;
    request.headers
      ..set('authorization', 'Bearer $key')
      ..contentType = ContentType.json;
    request.add(utf8.encode(jsonEncode(body)));
    final response = await request.close();
    if (response.statusCode != HttpStatus.ok) {
      // Otherwise the connection could not be used again.
      await response.drain<void>();
      throw _problem(response.statusCode);
    }
    return jsonDecode(await utf8.decodeStream(response));
  }

  static AiProblem _problem(int status) => switch (status) {
    401 || 403 => const AiProblem(
      'NVIDIA did not accept your key. Check it in JARVIS.',
    ),
    402 => const AiProblem('Your NVIDIA account has no credit left.'),
    404 || 410 => const AiProblem('NVIDIA no longer offers this model.'),
    408 || 409 || 429 || >= 500 => const AiProblem(
      'The language model is busy right now. Please try again soon.',
      canRetry: true,
    ),
    _ => const AiProblem('The language model could not take that request.'),
  };

  static AiMessage _read(Object? answer) {
    if (answer case {
      'choices': [
        {
          'message': final Map<String, Object?> message,
          'finish_reason': final String? stopReason,
        },
        ...,
      ],
    }) {
      final calls = <AiCall>[];
      for (final call in message['tool_calls'] as List? ?? const []) {
        if (call case {
          'id': final String id,
          'function': {
            'name': final String name,
            'arguments': final String arguments,
          },
        }) {
          calls.add((id: id, name: name, arguments: arguments));
        } else {
          throw unfinished;
        }
      }
      final text = message['content'];
      return (
        text: text is String ? text.trim() : '',
        calls: calls,
        stopReason: stopReason,
      );
    }
    throw unfinished;
  }
}
