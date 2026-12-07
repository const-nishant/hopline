import 'package:flutter/material.dart';

/// One-tap messages to the whole group. [code] matches the Kotlin `GroupSignal` wire code.
enum GroupSignal {
  stop(1, 'Stop', Icons.pan_tool),
  fuel(2, 'Fuel', Icons.local_gas_station),
  regroup(3, 'Regroup', Icons.groups),
  hazard(4, 'Hazard ahead', Icons.warning_amber),
  slowDown(5, 'Slow down', Icons.speed),
  allGood(6, 'All good', Icons.thumb_up);

  const GroupSignal(this.code, this.label, this.icon);

  final int code;
  final String label;
  final IconData icon;
}
