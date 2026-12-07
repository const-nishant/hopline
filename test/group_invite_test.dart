import 'dart:math';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:hopline/features/group/group_invite.dart';

void main() {
  test('round trips secret and a name containing separators', () {
    final invite = GroupInvite.create(
      'Sunday: Ghats & Coast',
      random: Random(1),
    );
    final parsed = GroupInvite.tryParse(invite.encode());

    expect(parsed, isNotNull);
    expect(parsed!.secret, invite.secret);
    expect(parsed.groupName, 'Sunday: Ghats & Coast');
  });

  test('encodes as hopline:1 with an unpadded base64url secret', () {
    final invite = GroupInvite(secret: Uint8List(32), groupName: 'A');
    expect(invite.encode(), 'hopline:1:${'A' * 43}:A');
  });

  test('new groups get distinct 32-byte secrets', () {
    final a = GroupInvite.create('x');
    final b = GroupInvite.create('x');
    expect(a.secret, hasLength(GroupInvite.secretLength));
    expect(a.secret, isNot(equals(b.secret)));
  });

  test('rejects anything that is not a valid invite', () {
    final valid = GroupInvite.create('x').encode();
    for (final bad in [
      '',
      'https://example.com',
      valid.replaceFirst('hopline:1', 'hopline:2'),
      valid.replaceFirst('hopline:', 'other:'),
      'hopline:1:${'A' * 40}:x',
      'hopline:1:!!!:x',
      '$valid:extra',
    ]) {
      expect(GroupInvite.tryParse(bad), isNull, reason: bad);
    }
  });
}
