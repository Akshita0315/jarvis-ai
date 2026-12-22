import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'home_page.dart';
import 'router/command_matcher.dart';
import 'router/fast_path.dart';
import 'setup_item.dart';
import 'tools/device_tools.dart';
import 'tools/reminders.dart';
import 'tools/tool_catalog.dart';
import 'tools/tool_executor.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final device = JarvisDeviceApi();
  final catalog = await ToolCatalog.load();
  final executor = ToolExecutor(
    catalog,
    deviceTools(device, remind: Reminders().schedule),
  );
  runApp(
    JarvisApp(
      executor: executor,
      fastPath: FastPath(await CommandMatcher.load(catalog), executor),
      setup: setupItems(device),
    ),
  );
}

class JarvisApp extends StatelessWidget {
  const JarvisApp({
    super.key,
    required this.executor,
    required this.fastPath,
    required this.setup,
  });

  final ToolExecutor executor;
  final FastPath fastPath;
  final List<SetupItem> setup;

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'JARVIS',
    theme: ThemeData(colorSchemeSeed: Colors.cyan),
    darkTheme: ThemeData(
      colorSchemeSeed: Colors.cyan,
      brightness: Brightness.dark,
    ),
    home: HomePage(executor: executor, fastPath: fastPath, setup: setup),
  );
}
