import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'smart/nvidia.dart';

/// Takes the user's own key for NVIDIA's language model.
class AiPage extends StatefulWidget {
  const AiPage({super.key, required this.device, required this.client});

  final JarvisDeviceApi device;
  final NvidiaClient client;

  @override
  State<AiPage> createState() => _AiPageState();
}

class _AiPageState extends State<AiPage> {
  final _key = TextEditingController();
  bool _isReady = false;
  bool _isBusy = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  @override
  void dispose() {
    _key.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    final isReady = await widget.device.readAiKey() != null;
    if (mounted) setState(() => _isReady = isReady);
  }

  Future<void> _save() async {
    final key = _key.text.trim();
    if (key.isEmpty) return;
    setState(() {
      _isBusy = true;
      _error = null;
    });
    String? error;
    try {
      await widget.client.check(key);
      await widget.device.saveAiKey(key);
      _key.clear();
    } on AiProblem catch (problem) {
      error = problem.message;
    }
    await _refresh();
    if (!mounted) return;
    setState(() {
      _error = error;
      _isBusy = false;
    });
  }

  Future<void> _remove() async {
    await widget.device.saveAiKey(null);
    await _refresh();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Understanding')),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        const Text(
          'With your NVIDIA key, JARVIS understands commands in your own '
          'words and works inside the apps you chose in Safety. Without it, '
          'only set phrases work.\n\n'
          'Those commands, and what is on the screen of the app being used, '
          'are sent to NVIDIA, which may keep them to improve its products. '
          'Codes and passwords are held back. Choose only apps in Safety '
          'that you are happy to use this way.',
        ),
        const SizedBox(height: 16),
        if (_isReady) ...[
          const ListTile(
            leading: Icon(Icons.check),
            title: Text('JARVIS understands your own words'),
            subtitle: Text('Your key is stored encrypted on this phone'),
          ),
          TextButton(onPressed: _remove, child: const Text('Remove the key')),
        ] else ...[
          TextField(
            controller: _key,
            obscureText: true,
            autocorrect: false,
            enableSuggestions: false,
            decoration: InputDecoration(
              border: const OutlineInputBorder(),
              labelText: 'NVIDIA API key',
              helperText:
                  'The key that starts with nvapi-, from build.nvidia.com',
              errorText: _error,
              errorMaxLines: 3,
            ),
          ),
          const SizedBox(height: 16),
          FilledButton(
            onPressed: _isBusy ? null : _save,
            child: const Text('Save'),
          ),
        ],
      ],
    ),
  );
}
