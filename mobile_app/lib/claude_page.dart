import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

import 'smart/claude.dart';

/// Takes the user's own key for Claude, which is optional.
class ClaudePage extends StatefulWidget {
  const ClaudePage({super.key, required this.device, required this.client});

  final JarvisDeviceApi device;
  final ClaudeClient client;

  @override
  State<ClaudePage> createState() => _ClaudePageState();
}

class _ClaudePageState extends State<ClaudePage> {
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
    final isReady = await widget.device.readClaudeKey() != null;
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
      await widget.device.saveClaudeKey(key);
      _key.clear();
    } on ClaudeProblem catch (problem) {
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
    await widget.device.saveClaudeKey(null);
    await _refresh();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Claude')),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        const Text(
          'JARVIS works without this. With a key for the Claude API it also '
          'understands commands in your own words and answers questions.\n\n'
          'Those commands, and what JARVIS looks up for them, such as '
          'messages, are then sent to Anthropic. Codes and passwords are '
          'held back. Anthropic charges your account for each one.',
        ),
        const SizedBox(height: 16),
        if (_isReady) ...[
          const ListTile(
            leading: Icon(Icons.check),
            title: Text('Claude is ready'),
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
              labelText: 'API key',
              helperText: 'Create one at platform.claude.com',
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
