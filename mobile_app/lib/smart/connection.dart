import 'dart:convert';

import 'package:jarvis_device/jarvis_device.dart';

/// Where the PC is and how this phone proves who it is.
typedef Connection = ({Uri address, String token, bool keepHistory});

/// Keeps the connection. The native side stores it encrypted.
class ConnectionStore {
  const ConnectionStore(this._device);

  final JarvisDeviceApi _device;

  Future<Connection?> read() async {
    final saved = await _device.readConnection();
    if (saved == null) return null;
    final json = jsonDecode(saved) as Map<String, dynamic>;
    return (
      address: Uri.parse(json['address'] as String),
      token: json['token'] as String,
      keepHistory: json['keep_history'] as bool,
    );
  }

  Future<void> save(Connection? connection) => _device.saveConnection(
    connection == null
        ? null
        : jsonEncode({
            'address': '${connection.address}',
            'token': connection.token,
            'keep_history': connection.keepHistory,
          }),
  );

  /// Stores the token that replaces [old]. The screen and the voice service
  /// share the connection, so it may have changed since it was read.
  Future<void> replaceToken(String old, String token) async {
    final now = await read();
    if (now == null || now.token != old) return;
    await save((
      address: now.address,
      token: token,
      keepHistory: now.keepHistory,
    ));
  }
}

/// The address the user typed as an https address, or null if it cannot be
/// one. Anything else would send commands and the token unencrypted.
Uri? parseAddress(String text) {
  text = text.trim();
  if (!text.contains('://')) text = 'https://$text';
  final address = Uri.tryParse(text);
  if (address == null ||
      address.scheme != 'https' ||
      address.host.isEmpty ||
      address.userInfo.isNotEmpty) {
    return null;
  }
  return Uri(scheme: 'https', host: address.host, port: address.port);
}
