import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'connection.dart';

/// Something went wrong with the PC. [message] is written to be spoken.
class BackendProblem implements Exception {
  const BackendProblem(this.message);
  final String message;
}

const _unreachable = BackendProblem('I cannot reach your PC.');

/// Talks to backend/phone/app.py. The phone makes every request; the PC can
/// only answer.
class BackendClient {
  BackendClient(this._connections, {HttpClient Function()? newHttpClient})
    : _newHttpClient = newHttpClient ?? HttpClient.new;

  final ConnectionStore _connections;
  final HttpClient Function() _newHttpClient;

  static const _connectTime = Duration(seconds: 6);

  /// Longer than the backend waits for Claude to begin.
  static const _quietTime = Duration(seconds: 45);

  /// Trades the code shown on the PC for a token.
  Future<void> pair(Uri address, String code) async {
    final lines = await _post(address, '/phone/pair', {
      'code': code,
      'name': 'Android phone',
    }).toList();
    final token = lines.firstOrNull?['token'];
    if (token is! String) throw _unreachable;
    await _connections.save((
      address: address,
      token: token,
      keepHistory: true,
    ));
  }

  /// The events that [path] answers with, as they arrive.
  Stream<Map<String, Object?>> send(
    Connection connection,
    String path,
    Map<String, Object?> body,
  ) => _post(connection.address, path, body, token: connection.token);

  Stream<Map<String, Object?>> _post(
    Uri address,
    String path,
    Map<String, Object?> body, {
    String? token,
  }) async* {
    final client = _newHttpClient()..connectionTimeout = _connectTime;
    try {
      final request = await client.postUrl(address.replace(path: path));
      // The token belongs to this address only.
      request.followRedirects = false;
      request.headers.contentType = ContentType.json;
      if (token != null) request.headers.set('Authorization', 'Bearer $token');
      request.write(jsonEncode(body));
      final response = await request.close().timeout(_quietTime);

      final newToken = response.headers.value('X-Jarvis-Token');
      if (token != null && newToken != null) {
        await _connections.replaceToken(token, newToken);
      }

      if (response.statusCode == HttpStatus.unauthorized) {
        throw const BackendProblem(
          'Your PC no longer knows this phone. Connect it again in JARVIS.',
        );
      }
      if (response.statusCode == HttpStatus.forbidden) {
        throw const BackendProblem(
          'That code is wrong or too old. Make a new one on the PC.',
        );
      }
      if (response.statusCode != HttpStatus.ok) {
        throw const BackendProblem('Your PC could not answer that.');
      }

      final lines = response
          .timeout(_quietTime)
          .transform(utf8.decoder)
          .transform(const LineSplitter());
      // Not `yield*`, which would hand errors on past the catches below.
      await for (final line in lines) {
        if (line.isNotEmpty) yield jsonDecode(line) as Map<String, Object?>;
      }
    } on IOException {
      throw _unreachable;
    } on TimeoutException {
      throw _unreachable;
    } on FormatException {
      throw const BackendProblem('Your PC sent something I do not understand.');
    } finally {
      client.close(force: true);
    }
  }
}
