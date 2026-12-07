import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import '../../theme/app_theme.dart';
import '../ride/start_ride.dart';
import 'group_invite.dart';

/// Scans a group QR code and joins the ride.
class JoinGroupScreen extends ConsumerStatefulWidget {
  const JoinGroupScreen({required this.riderName, super.key});

  final String riderName;

  @override
  ConsumerState<JoinGroupScreen> createState() => _JoinGroupScreenState();
}

class _JoinGroupScreenState extends ConsumerState<JoinGroupScreen> {
  final _scanner = MobileScannerController(
    formats: const [BarcodeFormat.qrCode],
  );
  bool _joining = false;
  String? _rejected;

  @override
  void dispose() {
    unawaited(_scanner.dispose());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Join group')),
      body: SafeArea(
        child: Column(
          children: [
            Expanded(
              child: MobileScanner(
                controller: _scanner,
                onDetect: _onDetect,
                errorBuilder: (context, error) => Center(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Text(
                      'Camera unavailable: ${error.errorCode.name}',
                      textAlign: TextAlign.center,
                    ),
                  ),
                ),
              ),
            ),
            Padding(
              padding: const EdgeInsets.all(20),
              child: Text(
                _rejected ??
                    "Point the camera at the group leader's Hopline QR code.",
                style: TextStyle(
                  fontSize: 18,
                  color: _rejected == null ? Colors.white : AppTheme.alertRed,
                ),
                textAlign: TextAlign.center,
              ),
            ),
          ],
        ),
      ),
    );
  }

  void _onDetect(BarcodeCapture capture) {
    if (_joining) return;
    final raw = capture.barcodes
        .map((b) => b.rawValue)
        .whereType<String>()
        .firstOrNull;
    if (raw == null) return;
    final invite = GroupInvite.tryParse(raw);
    if (invite == null) {
      setState(() => _rejected = 'That is not a Hopline group code.');
      return;
    }
    _joining = true;
    unawaited(_join(invite));
  }

  Future<void> _join(GroupInvite invite) async {
    final navigator = Navigator.of(context);
    await _scanner.stop();
    if (!mounted) return;
    final started = await startRide(context, ref, invite, widget.riderName);
    if (started) {
      navigator.popUntil((r) => r.isFirst);
      return;
    }
    _joining = false;
    if (mounted) await _scanner.start();
  }
}
