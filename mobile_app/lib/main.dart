import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'home_page.dart';
import 'router/command_matcher.dart';
import 'router/command_router.dart';
import 'router/fast_path.dart';
import 'setup_item.dart';
import 'smart/backend_client.dart';
import 'smart/connection.dart';
import 'smart/smart_path.dart';
import 'tools/tool_catalog.dart';
import 'tools/tool_executor.dart';
import 'voice.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final device = JarvisDeviceApi();
  final connections = ConnectionStore(device);
  final client = BackendClient(connections);
  final executor = ToolExecutor(device);
  runApp(
    JarvisApp(
      home: HomePage(
        device: device,
        executor: executor,
        router: await _router(device, connections, client),
        connections: connections,
        client: client,
        setup: setupItems(device),
      ),
    ),
  );
}

Future<CommandRouter> _router(
  JarvisDeviceApi device,
  ConnectionStore connections,
  BackendClient client,
) async {
  final executor = ToolExecutor(device);
  final matcher = await CommandMatcher.load(await ToolCatalog.load());
  return CommandRouter(
    executor,
    FastPath(matcher, executor),
    SmartPath(device, executor, connections, client),
  );
}

/// Started by the native listening service, without a screen.
@pragma('vm:entry-point')
Future<void> voiceMain() async {
  WidgetsFlutterBinding.ensureInitialized();
  final device = JarvisDeviceApi();
  final connections = ConnectionStore(device);
  final router = await _router(device, connections, BackendClient(connections));
  VoiceCommands.setUp(SpokenCommands(device, router));
}

class JarvisApp extends StatelessWidget {
  const JarvisApp({super.key, required this.home});

  final Widget home;

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'JARVIS',
    theme: ThemeData(colorSchemeSeed: Colors.cyan),
    darkTheme: ThemeData(
      colorSchemeSeed: Colors.cyan,
      brightness: Brightness.dark,
    ),
    home: home,
  );
}
