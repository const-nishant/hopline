import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'app.dart';

void main() {
  LicenseRegistry.addLicense(_nativeLicenses);
  runApp(const ProviderScope(child: HoplineApp()));
}

/// The native libraries built into the app, whose BSD licences require their notices to ship
/// with it; Flutter's licence page does not see them on its own.
Stream<LicenseEntry> _nativeLicenses() async* {
  for (final (package, asset) in const [
    ('libopus', 'assets/licenses/opus.txt'),
    ('RNNoise', 'assets/licenses/rnnoise.txt'),
  ]) {
    yield LicenseEntryWithLineBreaks([
      package,
    ], await rootBundle.loadString(asset));
  }
}
