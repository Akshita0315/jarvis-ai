import 'package:material_ui/material_ui.dart';

import 'command_box.dart';
import 'router/fast_path.dart';
import 'setup_item.dart';
import 'tools/tool_executor.dart';

class HomePage extends StatefulWidget {
  const HomePage({
    super.key,
    required this.executor,
    required this.fastPath,
    required this.setup,
  });

  final ToolExecutor executor;
  final FastPath fastPath;
  final List<SetupItem> setup;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  late final AppLifecycleListener _lifecycle;
  Map<String, Object?>? _status;
  List<bool>? _granted;
  String? _error;

  @override
  void initState() {
    super.initState();
    // Permissions and the torch can change while another screen is open.
    _lifecycle = AppLifecycleListener(onResume: _refresh);
    _refresh();
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    final result = await widget.executor.run('get_device_status', const {});
    final granted = [for (final item in widget.setup) await item.isGranted()];
    if (!mounted) return;
    setState(() {
      _granted = granted;
      _error = null;
      switch (result) {
        case ToolSuccess(:final data):
          _status = data;
        case ToolFailure(:final message):
          _error = message;
        case ToolNeedsConfirmation():
          break;
      }
    });
  }

  Future<void> _setFlashlight(bool on) async {
    final result = await widget.executor.run('set_flashlight', {'on': on});
    await _refresh();
    if (result case ToolFailure(:final message) when mounted) {
      setState(() => _error = message);
    }
  }

  Future<void> _request(SetupItem item) async {
    await item.request();
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final status = _status;
    final battery = status?['battery_percent'];
    final hasFlashlight = status?['has_flashlight'] == true;
    final heading = Theme.of(context).textTheme.titleMedium;

    return Scaffold(
      appBar: AppBar(title: const Text('JARVIS')),
      body: RefreshIndicator(
        onRefresh: _refresh,
        child: ListView(
          padding: const EdgeInsets.symmetric(vertical: 8),
          children: [
            if (_error case final error?)
              ListTile(
                leading: const Icon(Icons.error_outline),
                title: Text(error),
              ),
            CommandBox(fastPath: widget.fastPath, onDone: _refresh),
            ListTile(title: Text('Phone', style: heading)),
            ListTile(
              leading: const Icon(Icons.battery_std),
              title: Text(battery == null ? 'Battery' : 'Battery $battery%'),
              subtitle: Text(
                status == null
                    ? 'Checking...'
                    : '${status['charging'] == true ? 'Charging' : 'Not charging'}'
                          ' · ${status['model']} · Android ${status['android_version']}',
              ),
            ),
            SwitchListTile(
              secondary: const Icon(Icons.flashlight_on),
              title: const Text('Flashlight'),
              subtitle: status != null && !hasFlashlight
                  ? const Text('This phone has no flashlight')
                  : null,
              value: status?['flashlight_on'] == true,
              onChanged: hasFlashlight ? _setFlashlight : null,
            ),
            const Divider(),
            ListTile(title: Text('Setup', style: heading)),
            for (final (index, item) in widget.setup.indexed)
              ListTile(
                title: Text(item.title),
                subtitle: Text(item.reason),
                trailing: switch (_granted?[index]) {
                  null => null,
                  true => const Icon(Icons.check, semanticLabel: 'Allowed'),
                  false => TextButton(
                    onPressed: () => _request(item),
                    child: const Text('Allow'),
                  ),
                },
              ),
          ],
        ),
      ),
    );
  }
}
