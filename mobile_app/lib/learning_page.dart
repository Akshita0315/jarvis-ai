import 'package:jarvis_device/jarvis_device.dart';
import 'package:material_ui/material_ui.dart';

/// Shows what JARVIS learned, and lets the user delete it. It cannot add
/// anything: preferences are only saved after a spoken yes.
class LearningPage extends StatefulWidget {
  const LearningPage({super.key, required this.device});

  final JarvisDeviceApi device;

  @override
  State<LearningPage> createState() => _LearningPageState();
}

class _LearningPageState extends State<LearningPage> {
  List<LearnedThing>? _things;
  String _summary = '';
  bool _isOn = true;

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  Future<void> _refresh() async {
    final things = await widget.device.learnedThings();
    final summary = await widget.device.learningSummary();
    final isOn = await widget.device.isLearning();
    if (!mounted) return;
    setState(() {
      _things = things;
      _summary = summary;
      _isOn = isOn;
    });
  }

  Future<void> _set(bool on) async {
    await widget.device.setLearning(on);
    await _refresh();
  }

  Future<void> _delete(LearnedThing thing) async {
    await widget.device.forgetLearned(thing.id);
    await _refresh();
  }

  Future<void> _reset() async {
    final isSure = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Reset learning?'),
        content: const Text(
          'JARVIS forgets every macro, phrase, preference and past command it '
          'learned from. This cannot be undone.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(context).pop(true),
            child: const Text('Reset'),
          ),
        ],
      ),
    );
    if (isSure != true) return;
    await widget.device.resetLearning();
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final things = _things;
    final heading = Theme.of(context).textTheme.titleMedium;
    return Scaffold(
      appBar: AppBar(title: const Text('Jarvis memory')),
      body: things == null
          ? const Center(child: CircularProgressIndicator())
          : ListView(
              padding: const EdgeInsets.symmetric(vertical: 8),
              children: [
                SwitchListTile(
                  title: const Text('Learn from my commands'),
                  subtitle: const Text(
                    'Kept encrypted on this phone only, without messages or '
                    'codes. Sending and calling always ask you',
                  ),
                  value: _isOn,
                  onChanged: _set,
                ),
                if (things.isEmpty)
                  const ListTile(
                    title: Text('Nothing learned yet'),
                    subtitle: Text(
                      'A command that works the same way three times is '
                      'learned by itself',
                    ),
                  ),
                for (final kind in {for (final one in things) one.kind}) ...[
                  ListTile(title: Text(kind, style: heading)),
                  for (final one in things.where((it) => it.kind == kind))
                    ListTile(
                      title: Text(one.title),
                      subtitle: Text(one.detail),
                      trailing: IconButton(
                        icon: const Icon(Icons.delete_outline),
                        tooltip: 'Delete',
                        onPressed: () => _delete(one),
                      ),
                    ),
                ],
                const Divider(),
                ListTile(
                  title: Text('Last 7 days', style: heading),
                  subtitle: Text(_summary),
                ),
                Padding(
                  padding: const EdgeInsets.all(16),
                  child: OutlinedButton(
                    onPressed: _reset,
                    child: const Text('Reset learning'),
                  ),
                ),
              ],
            ),
    );
  }
}
