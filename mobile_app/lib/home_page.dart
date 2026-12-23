import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'ai_page.dart';
import 'command_box.dart';
import 'learning_page.dart';
import 'router/command_router.dart';
import 'setup_item.dart';
import 'smart/nvidia.dart';
import 'tools/tool_executor.dart';

class HomePage extends StatefulWidget {
  const HomePage({
    super.key,
    required this.device,
    required this.executor,
    required this.router,
    required this.client,
    required this.setup,
  });

  final JarvisDeviceApi device;
  final ToolExecutor executor;
  final CommandRouter router;
  final NvidiaClient client;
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
  bool _hasAi = false;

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
    final hasAi = await widget.device.readAiKey() != null;
    if (!mounted) return;
    setState(() {
      _granted = granted;
      _stopped = session == null;
      _listening = listening;
      _hasAi = hasAi;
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

  Future<void> _openAi() async {
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => AiPage(device: widget.device, client: widget.client),
      ),
    );
    await _refresh();
  }

  Future<void> _openLearning() => Navigator.of(context).push(
    MaterialPageRoute<void>(
      builder: (_) => LearningPage(device: widget.device),
    ),
  );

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
              subtitle: const Text(
                'Once is enough for a conversation. Say "stop" to end it',
              ),
              value: _listening,
              onChanged: _stopped ? null : _setListening,
            ),
            ListTile(
              leading: const Icon(Icons.auto_awesome),
              title: const Text('Understand my own words'),
              subtitle: Text(
                _hasAi ? 'On, with your NVIDIA key' : 'Off. Add your NVIDIA key; until then only set phrases work',
              ),
              onTap: _openAi,
            ),
            ListTile(
              leading: const Icon(Icons.school_outlined),
              title: const Text('Jarvis memory'),
              subtitle: const Text('What it learned from your commands'),
              onTap: _openLearning,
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
