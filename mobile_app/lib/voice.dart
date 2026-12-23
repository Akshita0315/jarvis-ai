import 'package:jarvis_device/jarvis_device.dart';

import 'router/command_router.dart';

/// Answers commands that the native listening service heard.
class SpokenCommands extends VoiceCommands {
  SpokenCommands(this._device, this._router);

  final JarvisDeviceApi _device;
  final CommandRouter _router;

  @override
  Future<SpokenReply> handle(String session, String words) async {
    final reply = await _router.run(
      session,
      words,
      onProgress: (sentence) => _device.say(session, sentence),
    );
    return SpokenReply(text: reply.text, ok: reply.ok);
  }
}
