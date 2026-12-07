import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/bridge/hopline_channel.dart';
import '../../core/bridge/ride_status.dart';
import '../../theme/app_theme.dart';
import '../group/invite_qr.dart';
import 'ride_providers.dart';
import 'ride_sheets.dart';
import 'safety_widgets.dart';
import 'ride_widgets.dart';

/// The in-ride screen: talk control, talk mode, group signals, rider list and lost-rider banner.
class RideScreen extends ConsumerWidget {
  const RideScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final status = ref.watch(rideStatusProvider);
    final channel = ref.read(hoplineChannelProvider);
    final lost = status.lostRiders;
    return Scaffold(
      appBar: AppBar(
        title: Text(status.groupName.isEmpty ? 'Ride' : status.groupName),
        actions: [
          IconButton(
            tooltip: 'Ride settings',
            iconSize: 32,
            onPressed: () => unawaited(showRideSettingsSheet(context)),
            icon: const Icon(Icons.tune),
          ),
          IconButton(
            tooltip: 'Show group QR',
            iconSize: 32,
            onPressed: () => unawaited(_showInvite(context, ref)),
            icon: const Icon(Icons.qr_code_2),
          ),
          IconButton(
            tooltip: 'Leave ride',
            iconSize: 32,
            onPressed: () => unawaited(channel.stopRide()),
            icon: const Icon(Icons.logout),
          ),
        ],
      ),
      body: SafeArea(
        child: CustomScrollView(
          slivers: [
            SliverList.list(
              children: [
                if (status.helpPending)
                  OwnHelpCard(
                    status: status,
                    onImOk: () => unawaited(channel.imOk()),
                  ),
                for (final rider in status.ridersNeedingHelp)
                  HelpBanner(rider: rider),
                if (lost.isNotEmpty) LostBanner(riders: lost),
                if (status.foreignVersion != null)
                  const WarningBanner(message: WarningBanner.foreignVersion),
                if (status.clockSkewMinutes case final skew?)
                  WarningBanner(message: WarningBanner.clockSkew(skew)),
                if (status.privateTarget case final target?)
                  PrivateTalkBanner(
                    target: target,
                    onStop: () => unawaited(channel.setPrivateTarget(null)),
                  ),
                _LinkStrip(status: status),
                const SizedBox(height: 16),
                TalkButton(
                  status: status,
                  onToggleMute: () =>
                      unawaited(channel.setMuted(muted: !status.muted)),
                  onPushToTalk: (held) =>
                      unawaited(channel.setPushToTalk(held: held)),
                ),
                const SizedBox(height: 16),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 20),
                  child: SegmentedButton<TalkMode>(
                    segments: const [
                      ButtonSegment(
                        value: TalkMode.voiceActivated,
                        label: Text('Voice'),
                        icon: Icon(Icons.record_voice_over),
                      ),
                      ButtonSegment(
                        value: TalkMode.pushToTalk,
                        label: Text('Push to talk'),
                        icon: Icon(Icons.touch_app),
                      ),
                    ],
                    selected: {status.mode},
                    onSelectionChanged: (s) =>
                        unawaited(channel.setTalkMode(s.first)),
                  ),
                ),
                const SizedBox(height: 12),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 20),
                  child: OutlinedButton.icon(
                    onPressed: () => unawaited(showSignalSheet(context)),
                    icon: const Icon(Icons.campaign),
                    label: const Text('Send a signal'),
                  ),
                ),
                const Divider(height: 32),
              ],
            ),
            _RiderList(riders: status.riders, heading: status.heading),
          ],
        ),
      ),
    );
  }

  Future<void> _showInvite(BuildContext context, WidgetRef ref) async {
    final group = await ref.read(hoplineChannelProvider).lastGroup();
    if (group == null || !context.mounted) return;
    await showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text('Join ${group.invite.groupName}'),
        content: SizedBox(width: 280, child: InviteQr(invite: group.invite)),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(),
            child: const Text('Done'),
          ),
        ],
      ),
    );
  }
}

class _LinkStrip extends StatelessWidget {
  const _LinkStrip({required this.status});

  final RideStatus status;

  @override
  Widget build(BuildContext context) {
    final link = status.neighbours == 0
        ? 'Searching for riders…'
        : '${status.neighbours} direct link${status.neighbours == 1 ? '' : 's'}';
    final kbps = status.bitrate ~/ 1000;
    return Padding(
      padding: const EdgeInsets.fromLTRB(20, 12, 20, 0),
      child: Text(
        '$link · audio: ${status.route} · $kbps kbps',
        style: const TextStyle(color: AppTheme.muted, fontSize: 16),
      ),
    );
  }
}

class _RiderList extends StatelessWidget {
  const _RiderList({required this.riders, this.heading});

  final List<Rider> riders;
  final int? heading;

  @override
  Widget build(BuildContext context) {
    if (riders.isEmpty) {
      return const SliverToBoxAdapter(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: Text(
            'No other riders yet. Keep phones within a few metres while the group connects.',
            textAlign: TextAlign.center,
            style: TextStyle(color: AppTheme.muted, fontSize: 16),
          ),
        ),
      );
    }
    return SliverList.builder(
      itemCount: riders.length,
      itemBuilder: (context, i) => RiderTile(
        key: ValueKey(riders[i].id),
        rider: riders[i],
        heading: heading,
        onTap: () => unawaited(showRiderSheet(context, riders[i])),
      ),
    );
  }
}
