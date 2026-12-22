import '../smart/smart_path.dart';
import '../tools/tool_executor.dart';
import 'fast_path.dart';
import 'reply.dart';

/// Answers a command offline when a phrase matches, and with Claude otherwise.
class CommandRouter {
  CommandRouter(this._executor, this._fastPath, this._smartPath);

  final ToolExecutor _executor;
  final FastPath _fastPath;
  final SmartPath _smartPath;

  /// Runs a typed command.
  Future<Reply> handle(String text) async {
    // First, so that "Jarvis stop" works even though no phrase matches it.
    final session = await _executor.begin(text);
    if (session == null) {
      return (text: 'JARVIS is stopped. Turn it on in Safety.', ok: false);
    }
    return run(session, text);
  }

  /// Runs a command whose session has already started.
  Future<Reply> run(
    String session,
    String text, {
    void Function(String sentence)? onSentence,
  }) async {
    final fast = await _fastPath.run(session, text);
    if (fast != null) {
      // Claude may know who "my sister" is, or what was meant.
      final couldHelp = _claudeCouldHelp.contains(fast.code);
      if (!couldHelp || !await _smartPath.isConnected) {
        return (text: fast.text, ok: fast.ok);
      }
    }
    return _smartPath.run(session, onSentence: onSentence);
  }

  static const _claudeCouldHelp = {'contact_not_found', 'app_not_found'};
}
