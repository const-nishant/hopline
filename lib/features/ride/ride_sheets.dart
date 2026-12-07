import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/bridge/hopline_channel.dart';
import 'group_signal.dart';
import 'ride_providers.dart';

/// Opens the group-signal picker; a tap sends the signal and closes it.
Future<void> showSignalSheet(BuildContext context) =>
    showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      builder: (context) => const _SignalSheet(),
    );

/// Opens the ride options: spoken alerts and the helmet button.
Future<void> showRideSettingsSheet(BuildContext context) =>
    showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      builder: (context) => const _RideSettingsSheet(),
    );

class _SignalSheet extends ConsumerWidget {
  const _SignalSheet();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return SafeArea(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
        child: GridView.count(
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
                label: Text(signal.label, style: const TextStyle(fontSize: 18)),
              ),
          ],
        ),
      ),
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

class _RideSettingsSheet extends ConsumerWidget {
  const _RideSettingsSheet();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final status = ref.watch(rideStatusProvider);
    final channel = ref.read(hoplineChannelProvider);
    return SafeArea(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          SwitchListTile(
            title: const Text('Spoken alerts'),
            subtitle: const Text(
              'Read lost riders and signals aloud. When off, a chime plays instead.',
            ),
            value: status.spokenAlerts,
            onChanged: (on) => unawaited(channel.setSpokenAlerts(enabled: on)),
          ),
          SwitchListTile(
            title: const Text('Helmet button (experimental)'),
            subtitle: const Text(
              'The headset play/pause button talks in push-to-talk mode and mutes in voice mode. '
              'Many helmet units cannot send it while the intercom is on, and a music app '
              'started later takes it over.',
            ),
            value: status.helmetButton,
            onChanged: (on) => unawaited(channel.setHelmetButton(enabled: on)),
          ),
          const SizedBox(height: 8),
        ],
      ),
    );
  }
}
