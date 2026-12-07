import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/bridge/hopline_channel.dart';
import '../../core/bridge/ride_status.dart';

/// Raw events from the ride service.
final rideEventsProvider = StreamProvider<RideEvent>(
  (ref) => ref.watch(hoplineChannelProvider).events(),
);

/// The latest ride status; [RideStatus.idle] until the service reports otherwise.
final rideStatusProvider = NotifierProvider<RideStatusNotifier, RideStatus>(
  RideStatusNotifier.new,
);

class RideStatusNotifier extends Notifier<RideStatus> {
  @override
  RideStatus build() {
    ref.listen(rideEventsProvider, (_, next) {
      final event = next.value;
      if (event is StatusEvent) state = event.status;
    });
    return RideStatus.idle;
  }
}

/// Radio capabilities of this phone, read once.
final capabilitiesProvider = FutureProvider<Capabilities>(
  (ref) => ref.watch(hoplineChannelProvider).capabilities(),
);

/// The summary of the last finished ride; refreshed when a ride ends.
final lastRideSummaryProvider = FutureProvider<RideSummary?>(
  (ref) => ref.watch(hoplineChannelProvider).lastRideSummary(),
);

/// The last group, for one-tap rejoin; refreshed after each ride starts or is forgotten.
final lastGroupProvider = FutureProvider<SavedGroup?>(
  (ref) => ref.watch(hoplineChannelProvider).lastGroup(),
);
