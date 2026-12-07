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
  });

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
  sosCancelled;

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
