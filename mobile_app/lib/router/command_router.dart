import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:jarvis_device/jarvis_device.dart';

import '../smart/smart_path.dart';
import '../tools/tool_executor.dart';
import 'fast_path.dart';
import 'reply.dart';

/// Answers a command offline when a phrase matches or it was learned, and with
/// the language model otherwise.
class CommandRouter {
  CommandRouter(this._device, this._executor, this._fastPath, this._smartPath);

  final JarvisDeviceApi _device;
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
    final (reply, source) = await _answer(session, text, onProgress);
    try {
      final instead = await _device.finishCommand(
        session,
        reply.ok,
        source,
        source == CommandSource.phrase ? 0 : _smartPath.calls,
        reply.text,
      );
      if (instead != null) return (text: instead, ok: reply.ok);
    } on PlatformException {
      // The command itself is done, even if nothing can be learned from it.
    }
    return reply;
  }

  Future<(Reply, CommandSource)> _answer(
    String session,
    String text,
    void Function(String sentence)? onProgress,
  ) async {
    _smartPath.calls = 0;
    final meant = await _device.correctionIn(session);
    // "No, I meant Infosys" stands for the last command with that name in it.
    final words = meant == null || meant.isEmpty ? text : meant;

    Future<(Reply, CommandSource)> askModel({ReplayResult? seen}) async => (
      await _smartPath.run(
        session,
        onProgress: onProgress,
        corrected: meant,
        seen: seen,
      ),
      seen == null ? CommandSource.model : CommandSource.learned,
    );

    final tool = _fastPath.toolFor(words);
    // "Call me later" may be the message that the model has asked for.
    if (tool != 'stop_scrolling' && await _smartPath.takesAnswer(session)) {
      return askModel();
    }
    // "Search Infosys on Groww" is about the app, not a search on the web.
    if (tool == null ||
        tool == 'web_search' &&
            await _smartPath.isForApp(session, corrected: meant)) {
      final learned = await _device.replay(session);
      switch (learned.status) {
        case ReplayStatus.none:
          return askModel();
        case ReplayStatus.over:
          return (
            (text: learned.message ?? 'That did not work.', ok: false),
            CommandSource.learned,
          );
        case ReplayStatus.needsAnswer when await _smartPath.isReady:
          return askModel(seen: learned);
        case ReplayStatus.needsAnswer:
          return (
            (text: 'It is on your screen now.', ok: true),
            CommandSource.learned,
          );
        case ReplayStatus.done:
          final data = jsonDecode(learned.dataJson) as Map<String, Object?>;
          return (
            (text: describe(learned.tool ?? '', data), ok: true),
            CommandSource.learned,
          );
      }
    }

    final fast = await _fastPath.run(session, words);
    if (fast != null) {
      // The language model may know who "my sister" is, or what was meant.
      final couldHelp = _modelCouldHelp.contains(fast.code);
      if (!couldHelp || !await _smartPath.isReady) {
        if (fast.ok) await _smartPath.remember(session, tool, fast.text);
        return ((text: fast.text, ok: fast.ok), CommandSource.phrase);
      }
    }
    return askModel();
  }

  static const _modelCouldHelp = {'contact_not_found', 'app_not_found'};
}
