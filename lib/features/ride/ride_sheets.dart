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
            _SensitivitySlider(
              marginDb: status.voiceMarginDb,
              onChanged: (margin) =>
                  unawaited(channel.setVoiceSensitivity(margin)),
            ),
            SwitchListTile(
              title: const Text('Noise reduction'),
              subtitle: Text(_noiseHint(status)),
              value: status.noiseReduction,
              onChanged: (on) =>
                  unawaited(channel.setNoiseReduction(enabled: on)),
            ),
            SwitchListTile(
              title: const Text('Battery saver'),
              subtitle: const Text(
                'For long rides: voice at 8 kbps (a little less clear), fewer link checks, and '
                'GPS every 10 s instead of 2 s. Other riders still see you as normal.',
              ),
              value: status.batterySaver,
              onChanged: (on) =>
                  unawaited(channel.setBatterySaver(enabled: on)),
            ),
            const SizedBox(height: 8),
          ],
        ),
      ),
    );
  }

  static String _noiseHint(RideStatus status) {
    if (status.noiseReduction && !status.noiseReductionActive) {
      return 'This phone cannot record at 48 kHz, so noise reduction is off.';
    }
    return 'Removes wind and engine drone from your voice before sending it (RNNoise). Costs '
        'battery while your mic is live: about a third of one small processor core on a '
        'Redmi Note 7S.';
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

/// Voice-activation sensitivity. Sends the new margin when the rider lets go, so a drag does not
/// flood the service; right is more sensitive (a smaller margin above background noise).
class _SensitivitySlider extends StatefulWidget {
  const _SensitivitySlider({required this.marginDb, required this.onChanged});

  final int marginDb;
  final ValueChanged<int> onChanged;

  @override
  State<_SensitivitySlider> createState() => _SensitivitySliderState();
}

class _SensitivitySliderState extends State<_SensitivitySlider> {
  double? _dragging;

  static const _min = RideStatus.minVoiceMarginDb;
  static const _max = RideStatus.maxVoiceMarginDb;

  double _sensitivityOf(int margin) => (_max + _min - margin).toDouble();

  @override
  Widget build(BuildContext context) {
    final value = _dragging ?? _sensitivityOf(widget.marginDb);
    return ListTile(
      title: const Text('Voice sensitivity'),
      subtitle: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Voice mode only. Slide right if quiet speech is cut off, left if wind opens the mic.',
          ),
          Slider(
            value: value,
            min: _min.toDouble(),
            max: _max.toDouble(),
            divisions: (_max - _min) ~/ 2,
            label: value == _sensitivityOf(RideStatus.defaultVoiceMarginDb)
                ? 'Normal'
                : (value > _sensitivityOf(RideStatus.defaultVoiceMarginDb)
                      ? 'More sensitive'
                      : 'Less sensitive'),
            semanticFormatterCallback: (v) =>
                'Sensitivity ${(v - _min).round() ~/ 2 + 1} of ${(_max - _min) ~/ 2 + 1}',
            onChanged: (v) => setState(() => _dragging = v),
            onChangeEnd: (v) {
              widget.onChanged(_max + _min - v.round());
              setState(() => _dragging = null);
            },
          ),
        ],
      ),
    );
  }
}

/// Opens one rider's volume and mute controls, for this ride only.
Future<void> showRiderSheet(BuildContext context, Rider rider) =>
    showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (context) => _RiderSheet(riderId: rider.id),
    );

class _RiderSheet extends ConsumerStatefulWidget {
  const _RiderSheet({required this.riderId});

  final int riderId;

  @override
  ConsumerState<_RiderSheet> createState() => _RiderSheetState();
}

class _RiderSheetState extends ConsumerState<_RiderSheet> {
  double? _dragging;

  @override
  Widget build(BuildContext context) {
    final rider = ref.watch(
      rideStatusProvider.select(
        (s) => s.riders.where((r) => r.id == widget.riderId).firstOrNull,
      ),
    );
    if (rider == null) {
      return const Padding(
        padding: EdgeInsets.all(24),
        child: Text('This rider has left the group.'),
      );
    }
    final channel = ref.read(hoplineChannelProvider);
    final volume = _dragging ?? rider.volume;
    final talkingToThem = ref.watch(
      rideStatusProvider.select((s) => s.privateTarget?.id == rider.id),
    );
    return SafeArea(
      child: SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              rider.displayName,
              style: const TextStyle(fontSize: 22, fontWeight: FontWeight.w700),
            ),
            const SizedBox(height: 8),
            const Text(
              'Only changes what you hear, for this ride.',
              style: TextStyle(color: AppTheme.muted),
            ),
            Slider(
              value: volume,
              max: 2,
              divisions: 8,
              label: '${(volume * 100).round()}%',
              semanticFormatterCallback: (v) =>
                  'Volume ${(v * 100).round()} percent',
              onChanged: (v) => setState(() => _dragging = v),
              onChangeEnd: (v) {
                unawaited(channel.setRiderVolume(rider.id, v));
                setState(() => _dragging = null);
              },
            ),
            FilledButton.tonalIcon(
              style: FilledButton.styleFrom(
                minimumSize: const Size.fromHeight(56),
              ),
              onPressed: () => unawaited(
                channel.setRiderVolume(rider.id, rider.mutedHere ? 1 : 0),
              ),
              icon: Icon(rider.mutedHere ? Icons.volume_up : Icons.volume_off),
              label: Text(rider.mutedHere ? 'Unmute' : 'Mute for me'),
            ),
            const SizedBox(height: 12),
            _PrivateTalkButton(rider: rider, talkingToThem: talkingToThem),
            const SizedBox(height: 12),
            OutlinedButton.icon(
              style: OutlinedButton.styleFrom(
                minimumSize: const Size.fromHeight(56),
                foregroundColor: AppTheme.alertRed,
                side: const BorderSide(color: AppTheme.alertRed),
              ),
              onPressed: () => unawaited(_confirmRemove(context, rider)),
              icon: const Icon(Icons.person_remove),
              label: const Text('Remove from ride…'),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _confirmRemove(BuildContext context, Rider rider) async {
    final leftOut = ref.read(rideStatusProvider).leftOutByRemoving(rider);
    final navigator = Navigator.of(context);
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => RemoveRiderDialog(rider: rider, leftOut: leftOut),
    );
    if (confirmed != true) return;
    await ref.read(hoplineChannelProvider).removeRider(rider.id);
    if (mounted) navigator.pop();
  }
}

class _PrivateTalkButton extends ConsumerWidget {
  const _PrivateTalkButton({required this.rider, required this.talkingToThem});

  final Rider rider;
  final bool talkingToThem;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final channel = ref.read(hoplineChannelProvider);
    if (!talkingToThem && !rider.hasKey) {
      return Text(
        "${rider.displayName}'s Hopline is older than 0.6.0, so private talk "
        'cannot reach them.',
        style: const TextStyle(color: AppTheme.muted),
      );
    }
    return FilledButton.tonalIcon(
      style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(56)),
      onPressed: () =>
          unawaited(channel.setPrivateTarget(talkingToThem ? null : rider.id)),
      icon: Icon(talkingToThem ? Icons.groups : Icons.lock),
      label: Text(
        talkingToThem
            ? 'Talk to everyone again'
            : 'Talk only to ${rider.displayName}',
      ),
    );
  }
}

/// Asks before removing [rider], naming everyone else who would lose the group with them.
class RemoveRiderDialog extends StatelessWidget {
  const RemoveRiderDialog({
    required this.rider,
    required this.leftOut,
    super.key,
  });

  final Rider rider;
  final List<Rider> leftOut;

  @override
  Widget build(BuildContext context) {
    final name = rider.displayName;
    return AlertDialog(
      title: Text('Remove $name?'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              'Everyone else in range gets a new group key. $name stops hearing the group, '
              'and the old QR no longer works. Any rider can do this.',
            ),
            if (leftOut.isNotEmpty) ...[
              const SizedBox(height: 12),
              const Text(
                'These riders will also be cut off and need the new QR:',
                style: TextStyle(fontWeight: FontWeight.w700),
              ),
              for (final r in leftOut)
                Text(
                  '• ${r.displayName} '
                  '(${r.lost ? 'out of range' : 'Hopline older than 0.6.0'})',
                ),
            ],
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.of(context).pop(false),
          child: const Text('Cancel'),
        ),
        TextButton(
          onPressed: () => Navigator.of(context).pop(true),
          child: Text('Remove $name'),
        ),
      ],
    );
  }
}
