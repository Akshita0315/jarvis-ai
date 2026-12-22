import 'package:jarvis_device/jarvis_device.dart';

String _plain(String text) =>
    text.toLowerCase().replaceAll(RegExp(r'[^\p{L}\p{N}]+', unicode: true), '');

/// The installed app that best fits a spoken name, or null.
InstalledApp? findApp(String spoken, List<InstalledApp> apps) {
  final wanted = _plain(spoken);
  if (wanted.isEmpty) return null;

  // Best kind of match first; the shortest label wins within a kind.
  final byLength = [...apps]
    ..sort((a, b) => a.label.length.compareTo(b.label.length));
  final kinds = <bool Function(String label)>[
    (label) => label == wanted,
    (label) => label.startsWith(wanted),
    (label) => wanted.length >= 3 && label.contains(wanted),
    // "google maps" for an app labelled "Maps".
    (label) => label.length >= 4 && wanted.endsWith(label),
  ];
  for (final matches in kinds) {
    for (final app in byLength) {
      if (matches(_plain(app.label))) return app;
    }
  }
  return null;
}
