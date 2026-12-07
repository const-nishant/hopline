import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../theme/app_theme.dart';
import '../ride/start_ride.dart';
import 'group_invite.dart';
import 'invite_qr.dart';

/// Names a new group, shows its QR for the others to scan, and starts the ride.
class CreateGroupScreen extends ConsumerStatefulWidget {
  const CreateGroupScreen({required this.riderName, super.key});

  final String riderName;

  @override
  ConsumerState<CreateGroupScreen> createState() => _CreateGroupScreenState();
}

class _CreateGroupScreenState extends ConsumerState<CreateGroupScreen> {
  final _groupName = TextEditingController(text: 'Ride');
  late GroupInvite _invite = GroupInvite.create(_groupName.text);

  @override
  void dispose() {
    _groupName.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('New group')),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            TextField(
              controller: _groupName,
              textCapitalization: TextCapitalization.words,
              style: const TextStyle(fontSize: 20),
              decoration: const InputDecoration(labelText: 'Group name'),
              onChanged: (name) => setState(() {
                _invite = GroupInvite(
                  secret: _invite.secret,
                  groupName: name.trim(),
                );
              }),
            ),
            const SizedBox(height: 20),
            InviteQr(invite: _invite),
            const SizedBox(height: 12),
            const Text(
              'Riders scan this code to join. Anyone who scans it can listen, so only show it to your group.',
              style: TextStyle(color: AppTheme.muted),
            ),
            const SizedBox(height: 20),
            FilledButton.icon(
              onPressed: () => unawaited(_start()),
              icon: const Icon(Icons.two_wheeler),
              label: const Text('Start ride'),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _start() async {
    final navigator = Navigator.of(context);
    if (await startRide(context, ref, _invite, widget.riderName)) {
      navigator.popUntil((r) => r.isFirst);
    }
  }
}
