import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'home_page.dart';
import 'setup_item.dart';
import 'tools/device_tools.dart';
import 'tools/tool_catalog.dart';
import 'tools/tool_executor.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final executor = ToolExecutor(
    await ToolCatalog.load(),
    deviceTools(JarvisDeviceApi()),
  );
  runApp(JarvisApp(executor: executor));
}

class JarvisApp extends StatelessWidget {
  const JarvisApp({super.key, required this.executor});

  final ToolExecutor executor;

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'JARVIS',
    theme: ThemeData(colorSchemeSeed: Colors.cyan),
    darkTheme: ThemeData(
      colorSchemeSeed: Colors.cyan,
      brightness: Brightness.dark,
    ),
    home: HomePage(executor: executor, setup: setupItems),
  );
}
