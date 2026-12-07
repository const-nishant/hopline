import 'package:flutter/material.dart';

import '../../core/bridge/ride_status.dart';
import '../../theme/app_theme.dart';
import 'safety_widgets.dart';

/// Four-bar signal indicator; the bar count is also spoken by screen readers.
class SignalBars extends StatelessWidget {
  const SignalBars({required this.bars, super.key});

  final int bars;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: 'Signal $bars of 4',
      child: ExcludeSemantics(
        child: Row(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.end,
          children: [
            for (var i = 0; i < 4; i++)
              Container(
                width: 6,
                height: 8.0 + i * 6,
                margin: const EdgeInsets.only(right: 3),
                color: i < bars ? AppTheme.amber : AppTheme.panel,
              ),
          ],
        ),
      ),
    );
  }
}

/// One rider: name, talking state, hop count, signal and battery; lost riders are marked in red.
class RiderTile extends StatelessWidget {
  const RiderTile({required this.rider, this.heading, this.onTap, super.key});

  final Rider rider;

  /// Opens the rider's volume controls.
  final VoidCallback? onTap;

  /// This rider's heading, to turn the direction arrow; null shows a compass point.
  final int? heading;

  @override
  Widget build(BuildContext context) {
    final hops = rider.hops == 1 ? 'direct' : '${rider.hops} hops';
    final battery = rider.battery <= 100 ? ' · ${rider.battery}%' : '';
    final link = switch (rider.link) {
      LinkSpeed.fast => ' · fast link',
      LinkSpeed.medium => ' · medium link',
      LinkSpeed.slow => ' · slow link',
      null => '',
    };
    final muted = rider.mutedHere ? ' · muted for you' : '';
    final private = rider.talkingPrivately ? 'Talking to you privately · ' : '';
    return ListTile(
      minTileHeight: 64,
      onTap: onTap,
      leading: Icon(
        rider.lost
            ? Icons.warning_amber
            : (rider.talkingPrivately
                  ? Icons.lock
                  : (rider.talking ? Icons.graphic_eq : Icons.person)),
        color: rider.lost
            ? AppTheme.alertRed
            : (rider.talking ? AppTheme.talkGreen : Colors.white),
        size: 32,
      ),
      title: Text(
        rider.name.isEmpty ? 'Rider ${rider.id}' : rider.name,
        style: const TextStyle(fontSize: 20),
      ),
      subtitle: Text(
        rider.lost ? 'Lost: out of range' : '$private$hops$link$battery$muted',
        style: TextStyle(
          color: rider.lost ? AppTheme.alertRed : AppTheme.muted,
        ),
      ),
      trailing: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (rider case Rider(
            :final distanceM?,
            :final bearingDeg?,
            :final locationAgeS?,
          )) ...[
            RiderDirection(
              distanceM: distanceM,
              bearingDeg: bearingDeg,
              heading: heading,
              ageS: locationAgeS,
            ),
            const SizedBox(width: 16),
          ],
          SignalBars(bars: rider.signal),
        ],
      ),
    );
  }
}

/// An amber banner for problems that silently stop riders hearing each other.
class WarningBanner extends StatelessWidget {
  const WarningBanner({required this.message, super.key});

  /// Explains the problem and what the rider should do about it.
  final String message;

  /// Text for a nearby phone whose clock is [minutes] away from this one.
  static String clockSkew(int minutes) =>
      "A nearby rider's phone clock is about ${minutes.abs()} min "
      '${minutes > 0 ? 'ahead of' : 'behind'} yours, so their phone and yours cannot hear each '
      'other. Turn on automatic date and time on every phone.';

  /// Text for a nearby phone running another protocol version.
  static const foreignVersion =
      'A nearby rider has a different version of Hopline, so your phones cannot talk. '
      'Install the same release on every phone.';

  @override
  Widget build(BuildContext context) {
    return Semantics(
      liveRegion: true,
      child: Container(
        width: double.infinity,
        color: AppTheme.amber,
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
        child: Text(
          message,
          style: const TextStyle(
            color: Colors.black,
            fontSize: 16,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
    );
  }
}

/// Shown while this phone talks to one rider only, with a way back to the whole group.
class PrivateTalkBanner extends StatelessWidget {
  const PrivateTalkBanner({
    required this.target,
    required this.onStop,
    super.key,
  });

  final PrivateTarget target;
  final VoidCallback onStop;

  @override
  Widget build(BuildContext context) {
    final name = target.name.isEmpty ? 'Rider ${target.id}' : target.name;
    final text = target.ready
        ? 'Only $name hears you.'
        : "Waiting for $name's phone. Nothing is sent until it answers.";
    return Semantics(
      liveRegion: true,
      child: Container(
        width: double.infinity,
        color: AppTheme.panel,
        padding: const EdgeInsets.fromLTRB(16, 8, 8, 8),
        child: Row(
          children: [
            const Icon(Icons.lock, color: AppTheme.talkGreen),
            const SizedBox(width: 12),
            Expanded(child: Text(text, style: const TextStyle(fontSize: 16))),
            TextButton(onPressed: onStop, child: const Text('Talk to all')),
          ],
        ),
      ),
    );
  }
}

/// Banner naming riders currently out of range.
class LostBanner extends StatelessWidget {
  const LostBanner({required this.riders, super.key});

  final List<Rider> riders;

  @override
  Widget build(BuildContext context) {
    final names = riders.map((r) => r.name).join(', ');
    return Semantics(
      liveRegion: true,
      child: Container(
        width: double.infinity,
        color: AppTheme.alertRed,
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
        child: Row(
          children: [
            const Icon(Icons.warning_amber, color: Colors.black),
            const SizedBox(width: 12),
            Expanded(
              child: Text(
                'Rider lost: $names',
                style: const TextStyle(
                  color: Colors.black,
                  fontSize: 18,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// The main control. Voice-activated: tap to mute or unmute. Push-to-talk: hold to talk.
class TalkButton extends StatelessWidget {
  const TalkButton({
    required this.status,
    required this.onToggleMute,
    required this.onPushToTalk,
    super.key,
  });

  final RideStatus status;
  final VoidCallback onToggleMute;
  final ValueChanged<bool> onPushToTalk;

  @override
  Widget build(BuildContext context) {
    final ptt = status.mode == TalkMode.pushToTalk;
    final (label, color, icon) = switch ((
      ptt,
      status.muted,
      status.transmitting,
    )) {
      (_, true, _) => ('Muted', AppTheme.alertRed, Icons.mic_off),
      (_, false, true) => ('Talking', AppTheme.talkGreen, Icons.mic),
      (true, false, false) => ('Hold to talk', AppTheme.amber, Icons.mic_none),
      (false, false, false) => ('Mic live', AppTheme.amber, Icons.mic_none),
    };
    final circle = AnimatedContainer(
      duration: const Duration(milliseconds: 120),
      width: 220,
      height: 220,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: color.withValues(alpha: status.transmitting ? 0.35 : 0.12),
        border: Border.all(color: color, width: status.transmitting ? 10 : 4),
      ),
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          Icon(icon, size: 72, color: color),
          Text(
            label,
            style: TextStyle(
              fontSize: 22,
              color: color,
              fontWeight: FontWeight.w700,
            ),
          ),
        ],
      ),
    );
    final hint = ptt
        ? 'Hold to talk'
        : (status.muted ? 'Tap to unmute' : 'Tap to mute');
    return Semantics(
      button: true,
      label: '$label. $hint',
      child: ExcludeSemantics(
        child: ptt
            ? Listener(
                onPointerDown: (_) => onPushToTalk(true),
                onPointerUp: (_) => onPushToTalk(false),
                onPointerCancel: (_) => onPushToTalk(false),
                child: circle,
              )
            : GestureDetector(onTap: onToggleMute, child: circle),
      ),
    );
  }
}
