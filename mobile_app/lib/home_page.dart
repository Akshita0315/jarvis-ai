import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'command_box.dart';
import 'connection_page.dart';
import 'router/command_router.dart';
import 'setup_item.dart';
import 'smart/backend_client.dart';
import 'smart/connection.dart';
import 'tools/tool_executor.dart';

class HomePage extends StatefulWidget {
  const HomePage({
    super.key,
    required this.device,
    required this.executor,
    required this.router,
    required this.connections,
    required this.client,
    required this.setup,
  });

  final JarvisDeviceApi device;
  final ToolExecutor executor;
  final CommandRouter router;
  final ConnectionStore connections;
  final BackendClient client;
  final List<SetupItem> setup;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  late final AppLifecycleListener _lifecycle;
  Map<String, Object?>? _status;
  List<bool>? _granted;
  String? _error;
  bool _stopped = false;
  bool _listening = false;
  bool _connected = false;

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
    final session = await widget.executor.begin();
    final result = session == null
        ? null
        : await widget.executor.run(session, 'get_device_status', const {});
    final granted = [for (final item in widget.setup) await item.isGranted()];
    await widget.device.appOpened();
    final listening = await widget.device.isListening();
    final connected = await widget.connections.read() != null;
    if (!mounted) return;
    setState(() {
      _granted = granted;
      _stopped = session == null;
      _listening = listening;
      _connected = connected;
      _error = result is ToolFailure ? result.message : null;
      _status = result is ToolSuccess ? result.data : null;
    });
  }

  Future<void> _stop() async {
    await widget.device.stopEverything();
    await _refresh();
  }

  Future<void> _setListening(bool on) async {
    final problem = await widget.device.setListening(on);
    await _refresh();
    if (mounted && problem != null) setState(() => _error = problem);
  }

  Future<void> _setFlashlight(bool on) async {
    final session = await widget.executor.begin();
    final result = session == null
        ? null
        : await widget.executor.run(session, 'set_flashlight', {'on': on});
    await _refresh();
    if (!mounted) return;
    if (result case ToolFailure(:final message) || ToolDryRun(:final message)) {
      setState(() => _error = message);
    }
  }

  Future<void> _openConnection() async {
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ConnectionPage(
          connections: widget.connections,
          client: widget.client,
        ),
      ),
    );
    await _refresh();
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
            ListTile(
              leading: Icon(_stopped ? Icons.block : Icons.shield_outlined),
              title: Text(_stopped ? 'JARVIS is stopped' : 'JARVIS is on'),
              subtitle: const Text('Safety, allowed apps and activity log'),
              onTap: widget.device.openSafety,
              trailing: _stopped
                  ? null
                  : FilledButton.tonal(
                      onPressed: _stop,
                      child: const Text('Stop'),
                    ),
            ),
            SwitchListTile(
              secondary: Icon(_listening ? Icons.mic : Icons.mic_off),
              title: const Text('Listen for "Hey JARVIS"'),
              subtitle: const Text('Speech is understood on this phone'),
              value: _listening,
              onChanged: _stopped ? null : _setListening,
            ),
            ListTile(
              leading: const Icon(Icons.computer),
              title: const Text('PC and Claude'),
              subtitle: Text(
                _connected
                    ? 'Connected'
                    : 'Connect to use more than set phrases',
              ),
              onTap: _openConnection,
            ),
            CommandBox(router: widget.router, onDone: _refresh),
            ListTile(title: Text('Phone', style: heading)),
            ListTile(
              leading: const Icon(Icons.battery_std),
              title: Text(battery == null ? 'Battery' : 'Battery $battery%'),
              subtitle: Text(
                status == null
                    ? 'Not available'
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
