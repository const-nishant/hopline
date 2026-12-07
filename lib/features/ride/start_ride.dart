import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:permission_handler/permission_handler.dart';

import '../../core/bridge/hopline_channel.dart';
import '../group/group_invite.dart';
import '../permissions/ride_permissions.dart';
import 'ride_providers.dart';

/// Checks name, Play services and permissions, then starts the ride service.
///
/// Returns true once the service was asked to start; every refusal is explained in a snackbar.
Future<bool> startRide(
  BuildContext context,
  WidgetRef ref,
  GroupInvite invite,
  String riderName,
) async {
  final messenger = ScaffoldMessenger.of(context);
  void tell(String text, {SnackBarAction? action}) =>
      messenger.showSnackBar(SnackBar(content: Text(text), action: action));

  final name = riderName.trim();
  if (name.isEmpty) {
    tell('Enter your name first, so other riders know who is talking.');
    return false;
  }
  try {
    final caps = await ref.read(capabilitiesProvider.future);
    if (!caps.nearby) {
      tell('Hopline needs Google Play services for its radio links.');
      return false;
    }
    if (!await ref.read(hoplineChannelProvider).bluetoothEnabled()) {
      tell('Turn on Bluetooth: riders find each other over Bluetooth.');
      return false;
    }
    final outcome = await RidePermissions(caps.sdkInt).request();
    switch (outcome) {
      case PermissionsGranted():
        break;
      case LocationServicesOff():
        tell(
          'Turn on Location: this Android version needs it to find nearby riders.',
        );
        return false;
      case PermissionsDenied(:final missing, :final permanently):
        final names = missing.map(permissionLabel).toSet().join(', ');
        tell(
          'Hopline needs $names access to ride.',
          action: permanently
              ? SnackBarAction(
                  label: 'Settings',
                  onPressed: () => unawaited(openAppSettings()),
                )
              : null,
        );
        return false;
    }
    await ref.read(hoplineChannelProvider).startRide(invite, name);
    ref.invalidate(lastGroupProvider);
    return true;
  } on PlatformException catch (e) {
    tell('Could not start the ride: ${e.message ?? e.code}');
    return false;
  }
}
