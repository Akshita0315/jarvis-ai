import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_device/jarvis_device.dart';

/// Stands in for the native side and records what Flutter proposes.
class FakeDevice extends Fake implements JarvisDeviceApi {
  final words = <String>[];
  final proposals = <(String session, String tool, Object? args)>[];
  var status = PolicyStatus.done;
  String? message;
  Map<String, Object?> data = {};
  var stopped = false;
  var safetyOpened = false;
  var listening = false;
  String? microphoneProblem;

  /// Overrides [data] for a tool, given its arguments.
  Map<String, Object?> Function(String tool, Map<String, Object?> args)? answer;

  @override
  Future<String?> beginCommand(String words) async {
    if (words == 'jarvis stop') stopped = true;
    if (stopped) return null;
    this.words.add(words);
    return 'session ${this.words.length}';
  }

  @override
  Future<PolicyResult> submit(
    String session,
    String tool,
    String argumentsJson,
  ) async {
    final args = jsonDecode(argumentsJson) as Map<String, Object?>;
    proposals.add((session, tool, args));
    return PolicyResult(
      status: status,
      code: status == PolicyStatus.done ? null : 'code',
      message: message,
      dataJson: jsonEncode(answer?.call(tool, args) ?? data),
    );
  }

  @override
  Future<void> stopEverything() async => stopped = true;
  @override
  Future<void> openSafety() async => safetyOpened = true;
  @override
  Future<void> appOpened() async {}
  @override
  Future<bool> isListening() async => listening && !stopped;
  @override
  Future<String?> setListening(bool on) async {
    if (microphoneProblem == null) listening = on;
    return microphoneProblem;
  }
}
