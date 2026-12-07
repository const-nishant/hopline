import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/bridge/hopline_channel.dart';
import '../../core/bridge/ride_status.dart';
import '../../theme/app_theme.dart';
import '../ride/ride_providers.dart';
import '../ride/start_ride.dart';
import 'create_group_screen.dart';
import 'join_group_screen.dart';
import 'last_ride_card.dart';

/// Start screen: rider name, then create a group, join one by QR, or rejoin the last one.
class HomeScreen extends ConsumerStatefulWidget {
  const HomeScreen({super.key});

  @override
  ConsumerState<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends ConsumerState<HomeScreen> {
  final _name = TextEditingController();
  bool _prefilled = false;

  @override
  void dispose() {
    _name.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final last = ref.watch(lastGroupProvider).value;
    if (!_prefilled && last != null) {
      _prefilled = true;
      _name.text = last.riderName;
    }
    return Scaffold(
      appBar: AppBar(
        title: const Text('Hopline'),
        actions: [
          IconButton(
            tooltip: 'Licences',
            onPressed: () =>
                showLicensePage(context: context, applicationName: 'Hopline'),
            icon: const Icon(Icons.info_outline),
          ),
        ],
      ),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            TextField(
              controller: _name,
              textCapitalization: TextCapitalization.words,
              style: const TextStyle(fontSize: 20),
              decoration: const InputDecoration(labelText: 'Your name'),
            ),
            const SizedBox(height: 24),
            FilledButton.icon(
              onPressed: () => _open(CreateGroupScreen(riderName: _name.text)),
              icon: const Icon(Icons.qr_code_2),
              label: const Text('Create group'),
            ),
            const SizedBox(height: 16),
            OutlinedButton.icon(
              onPressed: () => _open(JoinGroupScreen(riderName: _name.text)),
              icon: const Icon(Icons.qr_code_scanner),
              label: const Text('Join by QR'),
            ),
            if (last != null) ...[
              const SizedBox(height: 16),
              _RejoinCard(
                group: last,
                onRejoin: () => _rejoin(last),
                onForget: _forget,
              ),
            ],
            const SizedBox(height: 16),
            const LastRideCard(),
            const SizedBox(height: 32),
            const _CapabilityNote(),
          ],
        ),
      ),
    );
  }

  void _open(Widget screen) {
    unawaited(
      Navigator.of(context)
          .push(MaterialPageRoute<void>(builder: (_) => screen)),
    );
  }

  Future<void> _rejoin(SavedGroup group) =>
      startRide(context, ref, group.invite, _name.text);

  Future<void> _forget() async {
    await ref.read(hoplineChannelProvider).forgetGroup();
    ref.invalidate(lastGroupProvider);
  }
}

class _RejoinCard extends StatelessWidget {
  const _RejoinCard({
    required this.group,
    required this.onRejoin,
    required this.onForget,
  });

  final SavedGroup group;
  final Future<void> Function() onRejoin;
  final Future<void> Function() onForget;

  @override
  Widget build(BuildContext context) {
    return Card(
      color: AppTheme.panel,
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Row(
          children: [
            Expanded(
              child: FilledButton.tonal(
                onPressed: () => unawaited(onRejoin()),
                child: Text(
                  'Rejoin ${group.invite.groupName}',
                  overflow: TextOverflow.fade,
                  softWrap: false,
                ),
              ),
            ),
            IconButton(
              tooltip: 'Forget this group',
              iconSize: 32,
              onPressed: () => unawaited(onForget()),
              icon: const Icon(Icons.delete_outline),
            ),
          ],
        ),
      ),
    );
  }
}

/// Explains which radios this phone has, so a missing Play services is obvious up front.
class _CapabilityNote extends ConsumerWidget {
  const _CapabilityNote();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final caps = ref.watch(capabilitiesProvider);
    final text = switch (caps) {
      AsyncData(value: final Capabilities c) => [
        c.nearby
            ? 'Nearby radio links: ready'
            : 'Google Play services missing: Hopline cannot connect',
        'Wi-Fi Aware: ${c.wifiAware ? 'present' : 'absent'} · BLE long range: ${c.bleCodedPhy ? 'present' : 'absent'}',
      ].join('\n'),
      AsyncError(:final error) => 'Could not read radio capabilities: $error',
      _ => 'Checking radios…',
    };
    return Text(text, style: const TextStyle(color: AppTheme.muted));
  }
}
