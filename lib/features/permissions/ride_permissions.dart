import 'package:permission_handler/permission_handler.dart';

/// Result of asking for everything a ride needs.
sealed class PermissionOutcome {
  const PermissionOutcome();
}

class PermissionsGranted extends PermissionOutcome {
  const PermissionsGranted();
}

/// Some required permissions were refused; [permanently] means only system settings can fix it.
class PermissionsDenied extends PermissionOutcome {
  const PermissionsDenied({required this.missing, required this.permanently});

  final List<Permission> missing;
  final bool permanently;
}

/// Nearby discovery on this Android version needs location services switched on.
class LocationServicesOff extends PermissionOutcome {
  const LocationServicesOff();
}

/// Runtime permissions for a ride, by Android API level.
///
/// Matches the manifest: microphone always; Bluetooth scan/advertise/connect on 31+;
/// nearby Wi-Fi devices on 33+; location up to 32 (Nearby's requirement before the
/// Bluetooth and Wi-Fi permissions existed). Notifications (33+) are requested but optional.
class RidePermissions {
  const RidePermissions(this.sdkInt);

  final int sdkInt;

  List<Permission> get required => [
    Permission.microphone,
    if (sdkInt >= 31) ...[
      Permission.bluetoothScan,
      Permission.bluetoothAdvertise,
      Permission.bluetoothConnect,
    ],
    if (sdkInt >= 33) Permission.nearbyWifiDevices,
    if (sdkInt <= 32) Permission.location,
  ];

  List<Permission> get optional => [if (sdkInt >= 33) Permission.notification];

  bool get needsLocationServices => sdkInt <= 32;

  Future<PermissionOutcome> request() async {
    final results = await [...required, ...optional].request();
    final missing = [
      for (final p in required)
        if (results[p]?.isGranted != true) p,
    ];
    if (missing.isNotEmpty) {
      final permanently = missing.any(
        (p) => results[p]?.isPermanentlyDenied == true,
      );
      return PermissionsDenied(missing: missing, permanently: permanently);
    }
    if (needsLocationServices &&
        await Permission.location.serviceStatus != ServiceStatus.enabled) {
      return const LocationServicesOff();
    }
    return const PermissionsGranted();
  }
}

/// Short human names for permission prompts.
String permissionLabel(Permission p) => switch (p) {
  Permission.microphone => 'microphone',
  Permission.location => 'location',
  Permission.nearbyWifiDevices => 'nearby Wi-Fi devices',
  Permission.bluetoothScan ||
  Permission.bluetoothAdvertise ||
  Permission.bluetoothConnect => 'nearby devices',
  _ => p.toString(),
};
