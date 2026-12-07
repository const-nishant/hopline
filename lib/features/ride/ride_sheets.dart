import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:permission_handler/permission_handler.dart';

import '../../core/bridge/hopline_channel.dart';
import '../../core/bridge/ride_status.dart';
import '../../theme/app_theme.dart';
import 'group_signal.dart';
import 'ride_providers.dart';

/// Opens the group-signal picker; a tap sends the signal and closes it.
Future<void> showSignalSheet(BuildContext context) =>
    showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (context) => const _SignalSheet(),
    );

/// Opens the ride options: alerts, helmet button, location sharing and crash alert.
Future<void> showRideSettingsSheet(BuildContext context) =>
    showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (context) => const _RideSettingsSheet(),
    );

class _SignalSheet extends ConsumerWidget {
  const _SignalSheet();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return SafeArea(
      child: SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            GridView.count(
              physics: const NeverScrollableScrollPhysics(),
              crossAxisCount: 2,
              shrinkWrap: true,
              mainAxisSpacing: 12,
              crossAxisSpacing: 12,
              childAspectRatio: 2.4,
              children: [
                for (final signal in GroupSignal.values)
                  FilledButton.tonalIcon(
                    onPressed: () => unawaited(_send(context, ref, signal)),
                    icon: Icon(signal.icon, size: 28),
                    label: Text(
                      signal.label,
                      style: const TextStyle(fontSize: 18),
                    ),
                  ),
              ],
            ),
            const SizedBox(height: 16),
            _SosButton(onHeld: () => unawaited(_callForHelp(context, ref))),
          ],
        ),
      ),
    );
  }

  Future<void> _callForHelp(BuildContext context, WidgetRef ref) async {
    final messenger = ScaffoldMessenger.of(context);
    Navigator.of(context).pop();
    await ref.read(hoplineChannelProvider).callForHelp();
    messenger.showSnackBar(
      const SnackBar(content: Text('Help call sent. Tap "I\'m OK" to cancel.')),
    );
  }

  Future<void> _send(
    BuildContext context,
    WidgetRef ref,
    GroupSignal signal,
  ) async {
    final messenger = ScaffoldMessenger.of(context);
    Navigator.of(context).pop();
    await ref.read(hoplineChannelProvider).sendSignal(signal);
    messenger.showSnackBar(
      SnackBar(content: Text('Sent "${signal.label}" to the group')),
    );
  }
}

/// Calls for help only on a long press, so a gloved brush cannot send it.
class _SosButton extends StatelessWidget {
  const _SosButton({required this.onHeld});

  final VoidCallback onHeld;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      button: true,
      label: 'Call riders in range for help. Press and hold.',
      excludeSemantics: true,
      onLongPress: onHeld,
      child: GestureDetector(
        onLongPress: onHeld,
        child: Container(
          height: 64,
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: AppTheme.alertRed,
            borderRadius: BorderRadius.circular(32),
          ),
          child: const Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(Icons.sos, color: Colors.black, size: 28),
              SizedBox(width: 12),
              Text(
                'Hold to call riders for help',
                style: TextStyle(
                  color: Colors.black,
                  fontSize: 18,
                  fontWeight: FontWeight.w800,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _RideSettingsSheet extends ConsumerWidget {
  const _RideSettingsSheet();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final status = ref.watch(rideStatusProvider);
    final channel = ref.read(hoplineChannelProvider);
    return SafeArea(
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            SwitchListTile(
              title: const Text('Spoken alerts'),
              subtitle: const Text(
                'Read lost riders and signals aloud. When off, a chime plays instead.',
              ),
              value: status.spokenAlerts,
              onChanged: (on) =>
                  unawaited(channel.setSpokenAlerts(enabled: on)),
            ),
            SwitchListTile(
              title: const Text('Helmet button (experimental)'),
              subtitle: const Text(
                'The headset play/pause button talks in push-to-talk mode and mutes in voice mode. '
                'Many helmet units cannot send it while the intercom is on, and a music app '
                'started later takes it over.',
              ),
              value: status.helmetButton,
              onChanged: (on) =>
                  unawaited(channel.setHelmetButton(enabled: on)),
            ),
            SwitchListTile(
              title: const Text('Share my location'),
              subtitle: Text(_locationHint(status)),
              value: status.locationSharing,
              onChanged: (on) => unawaited(_setLocation(context, ref, on)),
            ),
            SwitchListTile(
              title: const Text('Crash alert'),
              subtitle: const Text(
                'A helper, not emergency help. After a hard hit and about 10 s of stillness it counts '
                'down 30 s, then alerts Hopline riders within radio range with your location. It '
                'never calls emergency services; alone and out of range, it reaches no one. The '
                'limits are untested guesses: a dropped phone can set it off and a real crash might '
                'not. Cancel with "I\'m OK".',
              ),
              value: status.crashDetection,
              onChanged: (on) => unawaited(_setCrash(context, ref, on)),
            ),
            const SizedBox(height: 8),
          ],
        ),
      ),
    );
  }

  static String _locationHint(RideStatus status) {
    if (!status.locationSharing) {
      return 'Shows how far and which way each sharing rider is, and adds your position to '
          'help calls. Riders see your position while you share it.';
    }
    if (!status.gpsOn) return 'Turn on Location in Android settings.';
    return status.hasFix
        ? 'Sharing.'
        : 'Waiting for GPS. Go outside for a fix.';
  }

  Future<void> _setLocation(
    BuildContext context,
    WidgetRef ref,
    bool on,
  ) async {
    final messenger = ScaffoldMessenger.of(context);
    final channel = ref.read(hoplineChannelProvider);
    if (!on) {
      await channel.setLocationSharing(enabled: false);
      return;
    }
    final granted = await Permission.locationWhenInUse.request();
    final shared =
        granted.isGranted && await channel.setLocationSharing(enabled: true);
    if (shared) return;
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          granted.isPermanentlyDenied
              ? 'Location is blocked for Hopline. Allow it in Android settings.'
              : 'Location sharing needs precise location. Choose "Precise" when asked.',
        ),
      ),
    );
  }

  Future<void> _setCrash(BuildContext context, WidgetRef ref, bool on) async {
    final messenger = ScaffoldMessenger.of(context);
    final ok = await ref
        .read(hoplineChannelProvider)
        .setCrashDetection(enabled: on);
    if (!ok) {
      messenger.showSnackBar(
        const SnackBar(content: Text('This phone has no motion sensor.')),
      );
    }
  }
}
