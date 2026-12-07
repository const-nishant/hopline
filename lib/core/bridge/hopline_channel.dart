import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../features/group/group_invite.dart';
import '../../features/ride/group_signal.dart';
import 'ride_status.dart';

/// The last group joined, kept by the native side for one-tap rejoin.
class SavedGroup {
  const SavedGroup({required this.invite, required this.riderName});

  final GroupInvite invite;
  final String riderName;
}

/// Commands to, and events from, the native ride service.
class HoplineChannel {
  const HoplineChannel();

  static const _control = MethodChannel('app.hopline/control');
  static const _status = EventChannel('app.hopline/status');

  /// Every status, alert and error event; the latest status is replayed on subscribe.
  Stream<RideEvent> events() =>
      _status.receiveBroadcastStream().map(RideEvent.fromMap);

  Future<Capabilities> capabilities() async => Capabilities.fromMap(
    await _control.invokeMapMethod<Object?, Object?>('capabilities') ?? {},
  );

  /// Whether Bluetooth is switched on; Nearby cannot find riders without it.
  Future<bool> bluetoothEnabled() async =>
      await _control.invokeMethod<bool>('bluetoothEnabled') ?? false;

  Future<SavedGroup?> lastGroup() async {
    final m = await _control.invokeMapMethod<Object?, Object?>('lastGroup');
    final secret = m?['secret'];
    if (m == null ||
        secret is! Uint8List ||
        secret.length != GroupInvite.secretLength) {
      return null;
    }
    final invite = GroupInvite(
      secret: secret,
      groupName: '${m['groupName'] ?? ''}',
    );
    return SavedGroup(invite: invite, riderName: '${m['riderName'] ?? ''}');
  }

  Future<void> startRide(GroupInvite invite, String riderName) =>
      _control.invokeMethod<void>('startRide', {
        'secret': invite.secret,
        'groupName': invite.groupName,
        'riderName': riderName,
      });

  Future<void> stopRide() => _control.invokeMethod<void>('stopRide');

  Future<void> forgetGroup() => _control.invokeMethod<void>('forgetGroup');

  Future<TalkMode> talkMode() async =>
      TalkMode.fromWire(await _control.invokeMethod<String>('talkMode'));

  Future<void> setTalkMode(TalkMode mode) =>
      _control.invokeMethod<void>('setTalkMode', {'mode': mode.wire});

  Future<void> setPushToTalk({required bool held}) =>
      _control.invokeMethod<void>('setPushToTalk', {'held': held});

  /// Floods [signal] to every rider in range; the sender does not hear it back.
  Future<void> sendSignal(GroupSignal signal) =>
      _control.invokeMethod<void>('sendSignal', {'code': signal.code});

  Future<void> setSpokenAlerts({required bool enabled}) =>
      _control.invokeMethod<void>('setSpokenAlerts', {'enabled': enabled});

  Future<void> setHelmetButton({required bool enabled}) =>
      _control.invokeMethod<void>('setHelmetButton', {'enabled': enabled});

  /// Returns false if Android has not granted precise location.
  Future<bool> setLocationSharing({required bool enabled}) async =>
      await _control.invokeMethod<bool>('setLocationSharing', {
        'enabled': enabled,
      }) ??
      false;

  /// Returns false if the phone has no accelerometer.
  Future<bool> setCrashDetection({required bool enabled}) async =>
      await _control.invokeMethod<bool>('setCrashDetection', {
        'enabled': enabled,
      }) ??
      false;

  /// Calls the group for help at once; repeated until [imOk].
  Future<void> callForHelp() => _control.invokeMethod<void>('callForHelp');

  /// Cancels a crash countdown or a help call.
  Future<void> imOk() => _control.invokeMethod<void>('imOk');

  /// [marginDb] above background noise opens voice activation; lower is more sensitive.
  Future<void> setVoiceSensitivity(int marginDb) => _control.invokeMethod<void>(
    'setVoiceSensitivity',
    {'marginDb': marginDb},
  );

  Future<void> setNoiseReduction({required bool enabled}) =>
      _control.invokeMethod<void>('setNoiseReduction', {'enabled': enabled});

  Future<void> setBatterySaver({required bool enabled}) =>
      _control.invokeMethod<void>('setBatterySaver', {'enabled': enabled});

  /// This phone's playback volume for one rider for this ride: 0 mutes, 1 is normal, up to 2.
  Future<void> setRiderVolume(int riderId, double volume) =>
      _control.invokeMethod<void>('setRiderVolume', {
        'rider': riderId,
        'volume': volume,
      });

  /// Sends this phone's voice to [riderId] alone, or to the group again when null.
  Future<void> setPrivateTarget(int? riderId) =>
      _control.invokeMethod<void>('setPrivateTarget', {'rider': riderId});

  /// Changes the group key so that [riderId] can no longer listen or talk.
  Future<void> removeRider(int riderId) =>
      _control.invokeMethod<void>('removeRider', {'rider': riderId});

  /// The summary of the last finished ride, if any.
  Future<RideSummary?> lastRideSummary() async {
    final m = await _control.invokeMapMethod<Object?, Object?>(
      'lastRideSummary',
    );
    return m == null ? null : RideSummary.fromMap(m);
  }

  Future<void> setMuted({required bool muted}) =>
      _control.invokeMethod<void>('setMuted', {'muted': muted});
}

final hoplineChannelProvider = Provider<HoplineChannel>(
  (ref) => const HoplineChannel(),
);
