import 'dart:convert';
import 'dart:math';
import 'dart:typed_data';

/// The contents of a group QR code: the random group secret and a display name.
///
/// Encoded as `hopline:1:<secret, base64url without padding>:<URI-encoded group name>`.
/// Anyone holding this string can join and listen, so it is shown only on screen.
class GroupInvite {
  GroupInvite({required this.secret, required this.groupName})
    : assert(
        secret.length == secretLength,
        'secret must be $secretLength bytes',
      );

  /// Creates a new group with a fresh secret from a cryptographically secure generator.
  factory GroupInvite.create(String groupName, {Random? random}) {
    final rng = random ?? Random.secure();
    final secret = Uint8List.fromList(
      List.generate(secretLength, (_) => rng.nextInt(256)),
    );
    return GroupInvite(secret: secret, groupName: groupName);
  }

  static const secretLength = 32;
  static const _scheme = 'hopline';
  static const _version = '1';

  final Uint8List secret;
  final String groupName;

  String encode() {
    final key = base64Url.encode(secret).replaceAll('=', '');
    return '$_scheme:$_version:$key:${Uri.encodeComponent(groupName)}';
  }

  /// Parses a scanned code; returns null for anything that is not a valid Hopline invite.
  static GroupInvite? tryParse(String raw) {
    final parts = raw.trim().split(':');
    if (parts.length != 4 || parts[0] != _scheme || parts[1] != _version) {
      return null;
    }
    try {
      final secret = base64Url.decode(base64Url.normalize(parts[2]));
      if (secret.length != secretLength) return null;
      return GroupInvite(
        secret: secret,
        groupName: Uri.decodeComponent(parts[3]),
      );
    } on FormatException {
      return null;
    } on ArgumentError {
      return null;
    }
  }
}
