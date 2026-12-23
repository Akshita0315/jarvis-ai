import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_device/jarvis_device.dart';

/// Stands in for the native side and records what Flutter proposes.
class FakeDevice extends Fake implements JarvisDeviceApi {
  final words = <String>[];
  final proposals = <(String session, String tool, Object? args)>[];
  var status = PolicyStatus.done;
  String? message;
  String? code;

  /// Why the words of a command may not be sent to the language model.
  String? problem;
  String? aiKey;
  var locked = false;
  var followUp = false;
  var surelyUser = false;
  List<String> tools = ['get_device_status', 'send_sms'];

  List<String> apps = ['Groww', 'WhatsApp'];

  /// Answers to the questions JARVIS asks, in order.
  final answers = <String?>[];
  final questions = <String>[];

  /// Tools that fail, with their codes.
  final failures = <String, String>{};
  final spoken = <String>[];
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
    if (failures[tool] case final code?) {
      return PolicyResult(
        status: PolicyStatus.refused,
        code: code,
        message: 'No: $code.',
        dataJson: '{}',
      );
    }
    return PolicyResult(
      status: status,
      code: status == PolicyStatus.done ? null : code ?? 'code',
      message: message,
      dataJson: jsonEncode(answer?.call(tool, args) ?? data),
    );
  }

  @override
  Future<SmartRequest> forModel(String session) async => SmartRequest(
    words: words.lastOrNull ?? 'heard',
    tools: tools,
    apps: apps,
    locked: locked,
    followUp: followUp,
    surelyUser: surelyUser,
    learned: learned,
    problem: problem,
  );
  @override
  Future<void> say(String session, String sentence) async =>
      spoken.add(sentence);
  @override
  Future<String?> ask(String session, String question) async {
    questions.add(question);
    return answers.isEmpty ? null : answers.removeAt(0);
  }

  /// What the native side makes of a correction and of learned steps.
  String? correction;
  var replayed = ReplayResult(status: ReplayStatus.none, dataJson: '{}');
  String? learned;
  final finished = <(bool ok, CommandSource source, int calls, String reply)>[];
  String? closing;
  final things = <LearnedThing>[];
  var learns = true;

  @override
  Future<String?> correctionIn(String session) async => correction;
  @override
  Future<ReplayResult> replay(String session) async => replayed;
  @override
  Future<String?> finishCommand(
    String session,
    bool ok,
    CommandSource source,
    int modelCalls,
    String reply,
  ) async {
    finished.add((ok, source, modelCalls, reply));
    return closing;
  }

  @override
  Future<List<LearnedThing>> learnedThings() async => [...things];
  @override
  Future<String> learningSummary() async => '3 commands in 7 days';
  @override
  Future<void> forgetLearned(String id) async =>
      things.removeWhere((one) => one.id == id);
  @override
  Future<void> resetLearning() async => things.clear();
  @override
  Future<bool> isLearning() async => learns;
  @override
  Future<void> setLearning(bool on) async => learns = on;

  @override
  Future<String?> readAiKey() async => aiKey;
  @override
  Future<void> saveAiKey(String? key) async => aiKey = key;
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
