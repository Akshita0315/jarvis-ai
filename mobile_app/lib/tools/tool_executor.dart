import 'dart:convert';

import 'package:jarvis_device/jarvis_device.dart';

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
  ToolExecutor(this._device);

  final JarvisDeviceApi _device;

  /// Starts a command and returns its session, or null when JARVIS is stopped.
  ///
  /// [words] are what the user typed; leave them empty for a button.
  Future<String?> begin([String words = '']) => _device.beginCommand(words);

  Future<ToolResult> run(
    String session,
    String tool,
    Map<String, Object?> args,
  ) async {
    final result = await _device.submit(session, tool, jsonEncode(args));
    final message = result.message ?? 'That did not work.';
    return switch (result.status) {
      PolicyStatus.done => ToolSuccess(
        jsonDecode(result.dataJson) as Map<String, Object?>,
      ),
      PolicyStatus.dryRun => ToolDryRun(message),
      PolicyStatus.refused ||
      PolicyStatus.failed => ToolFailure(result.code ?? 'error', message),
    };
  }
}
