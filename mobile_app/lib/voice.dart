import 'package:jarvis_device/jarvis_device.dart';

import 'router/command_router.dart';

/// Answers commands that the native listening service heard.
class SpokenCommands extends VoiceCommands {
  SpokenCommands(this._device, this._router);

  final JarvisDeviceApi _device;
  final CommandRouter _router;

  @override
  Future<String> handle(String session, String words) async {
    var hasSpoken = false;
    final reply = await _router.run(
      session,
      words,
      onSentence: (sentence) {
        hasSpoken = true;
        _device.say(session, sentence);
      },
    );
    // Whatever was already said is not said again.
    return reply.ok && hasSpoken ? '' : reply.text;
  }
}
