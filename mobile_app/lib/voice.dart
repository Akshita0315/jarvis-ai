import 'package:jarvis_device/jarvis_device.dart';

import 'router/fast_path.dart';

/// Answers commands that the native listening service heard.
class SpokenCommands extends VoiceCommands {
  SpokenCommands(this._fastPath);

  final FastPath _fastPath;

  @override
  Future<String> handle(String session, String words) async =>
      (await _fastPath.run(session, words))?.text ?? cannotDoOffline;
}
