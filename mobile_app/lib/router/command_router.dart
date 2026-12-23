import '../smart/smart_path.dart';
import '../tools/tool_executor.dart';
import 'fast_path.dart';
import 'reply.dart';

/// Answers a command offline when a phrase matches, and with the language model
/// otherwise.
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
    void Function(String sentence)? onProgress,
  }) async {
    // "Search Infosys on Groww" is about the app, not a search on the web.
    if (_fastPath.isWebSearch(text) && await _smartPath.isForApp(session)) {
      return _smartPath.run(session, onProgress: onProgress);
    }
    final fast = await _fastPath.run(session, text);
    if (fast != null) {
      // The language model may know who "my sister" is, or what was meant.
      final couldHelp = _modelCouldHelp.contains(fast.code);
      if (!couldHelp || !await _smartPath.isReady) {
        return (text: fast.text, ok: fast.ok);
      }
    }
    return _smartPath.run(session, onProgress: onProgress);
  }

  static const _modelCouldHelp = {'contact_not_found', 'app_not_found'};
}
