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
    this.learned,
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

  /// What JARVIS learned that may help with this command: similar commands,
  /// corrections and preferences. Never text from a screen or a message.
  String? learned;
  String? problem;
}

/// What worked out a command: a set phrase, learned steps or the language model.
enum CommandSource { phrase, learned, model }

/// Whether learned steps were repeated. [needsAnswer] means that they were, and
/// that the answer is on the screen in the data. [over] means that the command
/// has ended, for example because the user said no.
enum ReplayStatus { none, done, needsAnswer, over }

class ReplayResult {
  ReplayResult({
    required this.status,
    this.tool,
    this.message,
    required this.dataJson,
  });

  ReplayStatus status;

  /// The last step, whose result is [dataJson].
  String? tool;
  String? message;
  String dataJson;
}

/// A learned macro, phrase or preference, for the user to look at.
class LearnedThing {
  LearnedThing({
    required this.id,
    required this.kind,
    required this.title,
    required this.detail,
  });

  String id;
  String kind;
  String title;
  String detail;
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

  /// What the user wants instead of the last command, if this one corrects it.
  /// Empty when they did not say, and null when it corrects nothing.
  String? correctionIn(String session);

  /// Repeats steps that were learned for a command, if there are any. Every
  /// step goes through the policy engine and asks the user like any other.
  @asyncCallback
  ReplayResult replay(String session);

  /// Call once a command is done, with the [reply] the user will get, so that
  /// JARVIS can learn from it. Now and then it then reads out the reply and
  /// asks about a preference. In that case, returns what to say instead.
  @asyncCallback
  String? finishCommand(
    String session,
    bool ok,
    CommandSource source,
    int modelCalls,
    String reply,
  );

  List<LearnedThing> learnedThings();

  /// How the last seven days went.
  String learningSummary();
  void forgetLearned(String id);

  /// Forgets everything that was learned.
  void resetLearning();
  bool isLearning();
  void setLearning(bool on);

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
