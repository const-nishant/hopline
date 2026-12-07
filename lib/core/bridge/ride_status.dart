/// Typed views of the maps the native ride service sends over the status channel.
library;

/// How the rider chooses when to transmit. [wire] matches the Kotlin `TalkMode` enum name.
enum TalkMode {
  voiceActivated('VOICE_ACTIVATED'),
  pushToTalk('PUSH_TO_TALK');

  const TalkMode(this.wire);

  final String wire;

  static TalkMode fromWire(Object? value) =>
      values.firstWhere((m) => m.wire == value, orElse: () => voiceActivated);
}

/// How much a direct radio link can carry, as Nearby rates it. It mostly tells Bluetooth (slow)
/// from Wi-Fi (fast); it is not signal strength.
enum LinkSpeed {
  slow('low'),
  medium('medium'),
  fast('high');

  const LinkSpeed(this.wire);

  final String wire;

  static LinkSpeed? fromWire(Object? value) {
    for (final s in values) {
      if (s.wire == value) return s;
    }
    return null;
  }
}

/// Another rider in the group, as this phone sees them.
class Rider {
  const Rider({
    required this.id,
    required this.name,
    required this.hops,
    required this.signal,
    required this.battery,
    required this.talking,
    required this.lost,
    this.rttMs,
    this.distanceM,
    this.bearingDeg,
    this.locationAgeS,
    this.sos = false,
    this.volume = 1,
    this.link,
    this.talkingPrivately = false,
    this.hasKey = false,
  });

  factory Rider.fromMap(Map<Object?, Object?> m) => Rider(
    id: _int(m['id']),
    name: _string(m['name']),
    hops: _int(m['hops']),
    signal: _int(m['signal']),
    battery: _int(m['battery']),
    talking: m['talking'] == true,
    lost: m['lost'] == true,
    rttMs: _intOrNull(m['rttMs']),
    distanceM: _intOrNull(m['distanceM']),
    bearingDeg: _intOrNull(m['bearingDeg']),
    locationAgeS: _intOrNull(m['locationAgeS']),
    sos: m['sos'] == true,
    volume: m['volume'] is num ? (m['volume']! as num).toDouble() : 1,
    link: LinkSpeed.fromWire(m['link']),
    talkingPrivately: m['talkingPrivately'] == true,
    hasKey: m['hasKey'] == true,
  );

  final int id;
  final String name;

  /// Radio hops between this phone and the rider; 1 means a direct link.
  final int hops;

  /// 0 to 4 bars, estimated from heartbeat reception (the radio exposes no signal strength).
  final int signal;

  /// Battery percent, or 255 when the rider's phone does not report it.
  final int battery;
  final bool talking;
  final bool lost;
  final int? rttMs;

  /// Metres away, when both phones share their location.
  final int? distanceM;

  /// Degrees clockwise from true north, from this phone towards the rider.
  final int? bearingDeg;

  /// Age of the rider's last shared position in seconds.
  final int? locationAgeS;

  /// The rider has called for help.
  final bool sos;

  /// This phone's playback volume for the rider: 0 is muted, 1 unchanged, up to 2.
  final double volume;

  /// For a direct neighbour, how much its link can carry, once Nearby has rated it.
  final LinkSpeed? link;

  /// The rider is talking to this phone alone.
  final bool talkingPrivately;

  /// The rider's app announced a key (0.6.0 on), so private talk and key changes can reach them.
  final bool hasKey;

  bool get mutedHere => volume == 0;

  String get displayName => name.isEmpty ? 'Rider $id' : name;
}

/// The rider this phone's voice goes to alone.
class PrivateTarget {
  const PrivateTarget({
    required this.id,
    required this.name,
    required this.ready,
  });

  static PrivateTarget? fromMap(Object? m) => m is Map<Object?, Object?>
      ? PrivateTarget(
          id: _int(m['id']),
          name: _string(m['name']),
          ready: m['ready'] == true,
        )
      : null;

  final int id;
  final String name;

  /// The rider's key is known, so voice is going out; until then nothing is sent.
  final bool ready;
}

/// The full state of the ride service.
class RideStatus {
  const RideStatus({
    required this.running,
    this.groupName = '',
    this.riderName = '',
    this.link = 'idle',
    this.neighbours = 0,
    this.transmitting = false,
    this.mode = TalkMode.voiceActivated,
    this.muted = false,
    this.pushToTalk = false,
    this.route = 'speaker',
    this.bitrate = 0,
    this.riders = const [],
    this.clockSkewMinutes,
    this.foreignVersion,
    this.spokenAlerts = true,
    this.helmetButton = false,
    this.locationSharing = false,
    this.gpsOn = false,
    this.hasFix = false,
    this.heading,
    this.crashDetection = false,
    this.crashCountdown,
    this.helpCallActive = false,
    this.voiceMarginDb = defaultVoiceMarginDb,
    this.noiseReduction = false,
    this.noiseReductionActive = false,
    this.batterySaver = false,
    this.privateTarget,
  });

  static const defaultVoiceMarginDb = 12;
  static const minVoiceMarginDb = 6;
  static const maxVoiceMarginDb = 18;

  factory RideStatus.fromMap(Map<Object?, Object?> m) {
    if (m['running'] != true) return idle;
    final riders = m['riders'];
    return RideStatus(
      running: true,
      groupName: _string(m['groupName']),
      riderName: _string(m['riderName']),
      link: _string(m['link']),
      neighbours: _int(m['neighbours']),
      transmitting: m['transmitting'] == true,
      mode: TalkMode.fromWire(m['mode']),
      muted: m['muted'] == true,
      pushToTalk: m['pushToTalk'] == true,
      route: _string(m['route']),
      bitrate: _int(m['bitrate']),
      spokenAlerts: m['spokenAlerts'] != false,
      helmetButton: m['helmetButton'] == true,
      locationSharing: m['locationSharing'] == true,
      gpsOn: m['gpsOn'] == true,
      hasFix: m['hasFix'] == true,
      heading: _intOrNull(m['heading']),
      crashDetection: m['crashDetection'] == true,
      crashCountdown: _intOrNull(m['crashCountdown']),
      helpCallActive: m['helpCallActive'] == true,
      voiceMarginDb: _intOrNull(m['voiceMarginDb']) ?? defaultVoiceMarginDb,
      noiseReduction: m['noiseReduction'] == true,
      noiseReductionActive: m['noiseReductionActive'] == true,
      batterySaver: m['batterySaver'] == true,
      privateTarget: PrivateTarget.fromMap(m['privateTarget']),
      foreignVersion: m['foreignVersion'] is int
          ? m['foreignVersion'] as int
          : null,
      clockSkewMinutes: m['clockSkewMinutes'] is int
          ? m['clockSkewMinutes'] as int
          : null,
      riders: riders is List
          ? [
              for (final r in riders.whereType<Map<Object?, Object?>>())
                Rider.fromMap(r),
            ]
          : const [],
    );
  }

  static const idle = RideStatus(running: false);

  final bool running;
  final String groupName;
  final String riderName;

  /// `searching` until a neighbour is linked, then `connected`.
  final String link;
  final int neighbours;
  final bool transmitting;
  final TalkMode mode;
  final bool muted;
  final bool pushToTalk;

  /// `bluetooth`, `wired` or `speaker`.
  final String route;
  final int bitrate;
  final List<Rider> riders;

  /// Set when a nearby rider's messages are being dropped because that phone's clock differs
  /// from this one by more than five minutes; positive means their clock is ahead.
  final int? clockSkewMinutes;

  /// Set when a nearby phone speaks a different Hopline protocol version, so the two cannot talk.
  final int? foreignVersion;

  /// Alerts and signals are spoken aloud; when false they only chime.
  final bool spokenAlerts;

  /// The headset's media button talks (push-to-talk) or mutes (voice mode).
  final bool helmetButton;

  /// This phone shares its GPS position and shows where riders are.
  final bool locationSharing;

  /// The phone's location setting allows GPS.
  final bool gpsOn;

  /// A recent GPS fix is available.
  final bool hasFix;

  /// Degrees from true north the rider faces, if known.
  final int? heading;
  final bool crashDetection;

  /// Seconds left before a detected crash is reported to the group.
  final int? crashCountdown;

  /// This rider's call for help has gone out and not been cancelled.
  final bool helpCallActive;

  /// How far above background noise speech must be to open voice activation; lower is more
  /// sensitive.
  final int voiceMarginDb;

  /// The rider asked for RNNoise noise reduction.
  final bool noiseReduction;

  /// Noise reduction is running; false while asked for means the phone could not record at 48 kHz.
  final bool noiseReductionActive;

  /// Lower bitrate, fewer link measurements and slower GPS and compass.
  final bool batterySaver;

  /// Set while this phone talks to one rider only.
  final PrivateTarget? privateTarget;

  /// Riders who would lose the group along with [target] if it were removed now: out of range,
  /// or on an app that cannot receive a new key.
  List<Rider> leftOutByRemoving(Rider target) => [
    for (final r in riders)
      if (r.id != target.id && (r.lost || !r.hasKey)) r,
  ];

  /// A crash countdown or help call is running and can be cancelled with "I'm OK".
  bool get helpPending => crashCountdown != null || helpCallActive;

  List<Rider> get ridersNeedingHelp => [
    for (final r in riders)
      if (r.sos) r,
  ];

  List<Rider> get lostRiders => [
    for (final r in riders)
      if (r.lost) r,
  ];
}

/// One event from the status channel.
sealed class RideEvent {
  const RideEvent();

  /// Parses a channel event; unknown shapes become an [ErrorEvent] so they are visible.
  factory RideEvent.fromMap(Object? raw) {
    if (raw is! Map<Object?, Object?>) {
      return ErrorEvent('Unexpected status event: $raw');
    }
    return switch (raw['type']) {
      'status' => StatusEvent(RideStatus.fromMap(raw)),
      'alert' => AlertEvent(
        kind: AlertKind.fromWire(raw['kind']),
        riderName: _string(raw['name']),
        text: _string(raw['text']),
      ),
      'error' => ErrorEvent(_string(raw['message'])),
      _ => ErrorEvent('Unknown status event type: ${raw['type']}'),
    };
  }
}

class StatusEvent extends RideEvent {
  const StatusEvent(this.status);

  final RideStatus status;
}

/// What an [AlertEvent] is about.
enum AlertKind {
  lost,
  returned,
  signal,
  sos,
  sosCancelled,

  /// The group key changed: a rider was removed, or riders were left out of the new key.
  keyChanged,

  /// This phone is no longer in the group; the ride ends.
  excluded;

  static AlertKind fromWire(Object? value) =>
      values.firstWhere((k) => k.name == value, orElse: () => signal);
}

/// A rider went out of range, came back, or sent a group signal.
class AlertEvent extends RideEvent {
  const AlertEvent({
    required this.kind,
    required this.riderName,
    required this.text,
  });

  final AlertKind kind;
  final String riderName;

  /// The sentence to show; the native side also speaks it.
  final String text;

  /// Whether this needs the rider's attention right away, worth a strong vibration.
  bool get urgent =>
      kind != AlertKind.returned && kind != AlertKind.sosCancelled;
}

class ErrorEvent extends RideEvent {
  const ErrorEvent(this.message);

  final String message;
}

/// What the last ride amounted to, saved by the native side when it ended.
class RideSummary {
  const RideSummary({
    required this.startedAt,
    required this.duration,
    required this.riders,
    required this.mostRidersAtOnce,
    required this.talkS,
    required this.heardS,
    required this.relayed,
    this.audioQualityPct,
    this.batteryUsedPct,
    this.endedBecause,
  });

  factory RideSummary.fromMap(Map<Object?, Object?> m) {
    final riders = m['riders'];
    return RideSummary(
      startedAt: DateTime.fromMillisecondsSinceEpoch(_int(m['startedAtMs'])),
      duration: Duration(seconds: _int(m['durationS'])),
      riders: riders is List ? riders.whereType<String>().toList() : const [],
      mostRidersAtOnce: _int(m['mostRidersAtOnce']),
      talkS: _int(m['talkS']),
      heardS: _int(m['heardS']),
      relayed: _int(m['relayed']),
      audioQualityPct: _intOrNull(m['audioQualityPct']),
      batteryUsedPct: _intOrNull(m['batteryUsedPct']),
      endedBecause: m['endedBecause'] is String
          ? m['endedBecause'] as String
          : null,
    );
  }

  final DateTime startedAt;
  final Duration duration;

  /// Everyone heard during the ride, by name.
  final List<String> riders;

  /// The most other riders in range at the same moment.
  final int mostRidersAtOnce;

  /// Seconds this rider talked.
  final int talkS;

  /// Seconds of other riders' voices played.
  final int heardS;

  /// Packets this phone relayed for others.
  final int relayed;

  /// Share of received voice that played cleanly; null if nothing was heard.
  final int? audioQualityPct;

  /// Battery percentage points used; null if unknown or the phone was charging.
  final int? batteryUsedPct;

  /// Why the ride ended, when the rider did not leave it (e.g. removed from the group).
  final String? endedBecause;
}

/// Radio features detected on this phone.
class Capabilities {
  const Capabilities({
    required this.sdkInt,
    required this.nearby,
    required this.wifiAware,
    required this.bleCodedPhy,
  });

  factory Capabilities.fromMap(Map<Object?, Object?> m) => Capabilities(
    sdkInt: _int(m['sdkInt']),
    nearby: m['nearby'] == true,
    wifiAware: m['wifiAware'] == true,
    bleCodedPhy: m['bleCodedPhy'] == true,
  );

  final int sdkInt;

  /// Google Play services is present, so Nearby Connections can run.
  final bool nearby;
  final bool wifiAware;
  final bool bleCodedPhy;
}

int _int(Object? v) => v is int ? v : 0;

int? _intOrNull(Object? v) => v is int ? v : null;

String _string(Object? v) => v is String ? v : '';
