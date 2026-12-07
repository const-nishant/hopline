import 'package:flutter/material.dart';
import 'package:pretty_qr_code/pretty_qr_code.dart';

import 'group_invite.dart';

/// A group QR code drawn black on white with a quiet zone, which scans most reliably.
class InviteQr extends StatelessWidget {
  const InviteQr({required this.invite, super.key});

  final GroupInvite invite;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: 'QR code for group ${invite.groupName}',
      child: AspectRatio(
        aspectRatio: 1,
        child: PrettyQrView.data(
          data: invite.encode(),
          errorCorrectLevel: QrErrorCorrectLevel.M,
          decoration: const PrettyQrDecoration(
            background: Colors.white,
            quietZone: PrettyQrQuietZone.standard,
            shape: PrettyQrSmoothSymbol(color: Colors.black),
          ),
        ),
      ),
    );
  }
}
