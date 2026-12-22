import 'package:material_ui/material_ui.dart';

import 'smart/backend_client.dart';
import 'smart/connection.dart';

/// Connects the phone to the backend on the user's PC.
class ConnectionPage extends StatefulWidget {
  const ConnectionPage({
    super.key,
    required this.connections,
    required this.client,
  });

  final ConnectionStore connections;
  final BackendClient client;

  @override
  State<ConnectionPage> createState() => _ConnectionPageState();
}

class _ConnectionPageState extends State<ConnectionPage> {
  final _address = TextEditingController();
  final _code = TextEditingController();
  Connection? _connection;
  String? _error;
  bool _isBusy = false;

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  @override
  void dispose() {
    _address.dispose();
    _code.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    final connection = await widget.connections.read();
    if (mounted) setState(() => _connection = connection);
  }

  Future<void> _connect() async {
    final address = parseAddress(_address.text);
    setState(() {
      _error = address == null ? 'Enter an address that uses https.' : null;
      _isBusy = address != null;
    });
    if (address == null) return;
    String? error;
    try {
      await widget.client.pair(address, _code.text);
      _code.clear();
    } on BackendProblem catch (problem) {
      error = problem.message;
    }
    await _refresh();
    if (!mounted) return;
    setState(() {
      _error = error;
      _isBusy = false;
    });
  }

  Future<void> _keepHistory(bool keep) async {
    final now = await widget.connections.read();
    if (now != null) {
      await widget.connections.save((
        address: now.address,
        token: now.token,
        keepHistory: keep,
      ));
    }
    await _refresh();
  }

  Future<void> _disconnect() async {
    await widget.connections.save(null);
    await _refresh();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('PC and Claude')),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: switch (_connection) {
        final connection? => [
          ListTile(
            leading: const Icon(Icons.computer),
            title: Text('Connected to ${connection.address.host}'),
            subtitle: const Text(
              'Commands that no offline phrase matches are sent to your PC, '
              'and from there to Claude.',
            ),
          ),
          SwitchListTile(
            secondary: const Icon(Icons.history),
            title: const Text('Keep command history'),
            subtitle: const Text(
              'Saved in your database, without messages, names or numbers',
            ),
            value: connection.keepHistory,
            onChanged: _keepHistory,
          ),
          TextButton(onPressed: _disconnect, child: const Text('Disconnect')),
        ],
        null => [
          const Text(
            'On your PC, start the phone backend and run '
            '"python -m backend.phone.devices pair". Then enter the address '
            'and the code here.',
          ),
          const SizedBox(height: 16),
          TextField(
            controller: _address,
            keyboardType: TextInputType.url,
            autocorrect: false,
            decoration: const InputDecoration(
              border: OutlineInputBorder(),
              labelText: 'Address',
              hintText: 'my-pc.example.ts.net',
            ),
          ),
          const SizedBox(height: 16),
          TextField(
            controller: _code,
            autocorrect: false,
            enableSuggestions: false,
            textCapitalization: TextCapitalization.characters,
            decoration: const InputDecoration(
              border: OutlineInputBorder(),
              labelText: 'Code',
            ),
          ),
          if (_error case final error?)
            Padding(
              padding: const EdgeInsets.only(top: 16),
              child: Text(
                error,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
            ),
          const SizedBox(height: 16),
          FilledButton(
            onPressed: _isBusy ? null : _connect,
            child: const Text('Connect'),
          ),
        ],
      },
    ),
  );
}
