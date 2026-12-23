import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'home_page.dart';
import 'router/command_matcher.dart';
import 'router/command_router.dart';
import 'router/fast_path.dart';
import 'setup_item.dart';
import 'smart/nvidia.dart';
import 'smart/smart_path.dart';
import 'tools/tool_catalog.dart';
import 'tools/tool_executor.dart';
import 'voice.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final device = JarvisDeviceApi();
  final client = NvidiaClient();
  final executor = ToolExecutor(device);
  runApp(
    JarvisApp(
      home: HomePage(
        device: device,
        executor: executor,
        router: await _router(device, client),
        client: client,
        setup: setupItems(device),
      ),
    ),
  );
}

Future<CommandRouter> _router(
  JarvisDeviceApi device,
  NvidiaClient client,
) async {
  final executor = ToolExecutor(device);
  final catalog = await ToolCatalog.load();
  final matcher = await CommandMatcher.load(catalog);
  return CommandRouter(
    device,
    executor,
    FastPath(matcher, executor, device.ask),
    SmartPath(device, executor, catalog, client),
  );
}

/// Started by the native listening service, without a screen.
@pragma('vm:entry-point')
Future<void> voiceMain() async {
  WidgetsFlutterBinding.ensureInitialized();
  final device = JarvisDeviceApi();
  final router = await _router(device, NvidiaClient());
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
