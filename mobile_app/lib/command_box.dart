import 'package:material_ui/material_ui.dart';

import 'router/fast_path.dart';

/// Types a command until the microphone arrives in milestone (c).
class CommandBox extends StatefulWidget {
  const CommandBox({super.key, required this.fastPath, required this.onDone});

  final FastPath fastPath;

  /// Called after a command ran, since it may have changed the phone.
  final VoidCallback onDone;

  @override
  State<CommandBox> createState() => _CommandBoxState();
}

class _CommandBoxState extends State<CommandBox> {
  final _input = TextEditingController();
  String? _reply;
  int? _milliseconds;

  @override
  void dispose() {
    _input.dispose();
    super.dispose();
  }

  Future<void> _run(String text) async {
    if (text.trim().isEmpty) return;
    final watch = Stopwatch()..start();
    final reply = await widget.fastPath.handle(text);
    final elapsed = watch.elapsedMilliseconds;
    if (!mounted) return;
    if (reply?.ok ?? false) _input.clear();
    setState(() {
      _reply = reply?.text ?? 'I cannot do that offline yet.';
      _milliseconds = elapsed;
    });
    widget.onDone();
  }

  @override
  Widget build(BuildContext context) => Column(
    children: [
      Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
        child: TextField(
          controller: _input,
          textInputAction: TextInputAction.send,
          onSubmitted: _run,
          decoration: InputDecoration(
            border: const OutlineInputBorder(),
            labelText: 'Command',
            hintText: 'Set an alarm for 7 am',
            suffixIcon: IconButton(
              icon: const Icon(Icons.send),
              tooltip: 'Run',
              onPressed: () => _run(_input.text),
            ),
          ),
        ),
      ),
      if (_reply case final reply?)
        ListTile(
          leading: const Icon(Icons.chat_bubble_outline),
          title: Text(reply),
          subtitle: Text('$_milliseconds ms'),
        ),
    ],
  );
}
