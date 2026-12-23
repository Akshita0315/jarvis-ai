import 'package:pigeon/pigeon.dart';

// The whole Dart <-> Kotlin interface. After editing, run from this package:
//   dart run pigeon --input pigeon/device_api.dart
//
// Dart may propose actions and stop JARVIS, never confirm an action or loosen
// a rule. Do not add a method that changes the phone: add an Action in Kotlin,
// so that the policy engine checks it.
@ConfigurePigeon(
  PigeonOptions(
    dartPackageName: 'jarvis_device',
    dartOut: 'lib/src/device_api.g.dart',
    kotlinOut:
        'android/src/main/kotlin/com/jarvis/jarvis_device/DeviceApi.g.kt',
    kotlinOptions: KotlinOptions(package: 'com.jarvis.jarvis_device'),
  ),
)
enum PolicyStatus { done, dryRun, refused, failed }

class PolicyResult {
  PolicyResult({
    required this.status,
    this.code,
    this.message,
    required this.dataJson,
  });

  PolicyStatus status;
  String? code;

  /// Written to be spoken. Null when [dataJson] says it all.
  String? message;
  String dataJson;
}

/// What may be sent to the language model about a command: either [problem], written to be
/// spoken, or the rest.
class SmartRequest {
  SmartRequest({
    required this.words,
    required this.tools,
    required this.apps,
    required this.locked,
    required this.followUp,
    required this.surelyUser,
    this.problem,
  });

  String words;
  List<String> tools;

  /// The names of the apps the user allowed.
  List<String> apps;
  bool locked;

  /// Heard after a reply, without the wake word, so it may go on from it.
  bool followUp;

  /// The laptop has checked the voice. Otherwise a [followUp] may be other
  /// people talking.
  bool surelyUser;
  String? problem;
}

/// [text] is spoken; empty if the command was not meant for JARVIS. After
/// commands that are not [ok], JARVIS soon stops listening on.
class SpokenReply {
  SpokenReply({required this.text, required this.ok});

  String text;
  bool ok;
}

/// Access that the user turns on in Android's settings, not in a prompt.
enum SpecialAccess { brightness, screen, notifications }

@HostApi()
abstract class JarvisDeviceApi {
  /// Starts a command typed or tapped in the app and returns its session. Null
  /// when JARVIS is stopped, including when [words] are what stopped it.
  String? beginCommand(String words);

  /// Proposes one tool call. The policy engine decides whether it runs.
  @asyncCallback
  PolicyResult submit(String session, String tool, String argumentsJson);

  /// Send only what this returns, never the words themselves: it holds back
  /// codes and passwords.
  SmartRequest forModel(String session);

  /// Speaks part of a reply to a spoken command that is still arriving.
  void say(String session, String sentence);

  /// Asks the user aloud for something a spoken command left out, and returns
  /// what they said. Null when they did not answer or the command was typed.
  /// The answer cannot confirm anything.
  @asyncCallback
  String? ask(String session, String question);

  /// The user's own key for the language model, which is stored encrypted.
  String? readAiKey();
  void saveAiKey(String? key);

  void stopEverything();

  /// Opens the native screen with the kill switch, dry run, apps and log.
  void openSafety();

  bool hasAccess(SpecialAccess access);
  void openAccessSettings(SpecialAccess access);

  /// Call whenever the app comes to the front: shows the notification with the
  /// Stop button, and starts listening if the user wants that.
  void appOpened();

  /// Whether the user wants JARVIS to listen for "Hey JARVIS".
  bool isListening();

  /// Returns why it could not be turned on, or null.
  String? setListening(bool on);
}

@FlutterApi()
abstract class VoiceCommands {
  /// Handles one spoken command and returns the reply to speak. [session] was
  /// started by native code, after the user said the wake word, or right after a reply.
  @asyncCallback
  SpokenReply handle(String session, String words);
}
