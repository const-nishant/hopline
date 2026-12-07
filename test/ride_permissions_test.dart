import 'package:flutter_test/flutter_test.dart';
import 'package:hopline/features/permissions/ride_permissions.dart';
import 'package:permission_handler/permission_handler.dart';

void main() {
  test('Android 8 to 11 need microphone and location only', () {
    for (final sdk in [26, 29, 30]) {
      expect(RidePermissions(sdk).required, [
        Permission.microphone,
        Permission.location,
      ], reason: '$sdk');
      expect(RidePermissions(sdk).needsLocationServices, isTrue);
    }
  });

  test('Android 12 adds the Bluetooth permissions and keeps location', () {
    expect(const RidePermissions(31).required, [
      Permission.microphone,
      Permission.bluetoothScan,
      Permission.bluetoothAdvertise,
      Permission.bluetoothConnect,
      Permission.location,
    ]);
  });

  test('Android 13+ uses nearby Wi-Fi devices instead of location', () {
    final p = const RidePermissions(34);
    expect(p.required, contains(Permission.nearbyWifiDevices));
    expect(p.required, isNot(contains(Permission.location)));
    expect(p.optional, [Permission.notification]);
    expect(p.needsLocationServices, isFalse);
  });
}
