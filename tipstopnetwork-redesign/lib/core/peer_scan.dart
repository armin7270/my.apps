/// Direct peer pre-scan, rebuilt from the Windows 2.8.5 design.
///
/// 48 candidates spread over 162.159.198.0/24, with the last verified peer
/// and any cached peers probed first. There is deliberately NO forced_peer:
/// the winner is simply the fastest candidate the native scan accepted, and
/// if none is accepted the engine is rejected honestly.
library;

enum PeerSource { verified, cache, pool }

class PeerCandidate {
  const PeerCandidate(this.peer, this.source);
  final String peer;
  final PeerSource source;

  @override
  String toString() => '$peer(${source.name})';
}

class AcceptedPeer {
  const AcceptedPeer(this.peer, this.pingMs);
  final String peer;
  final int pingMs;
}

const String directPeerNetwork = '162.159.198';
const int directPeerPoolSize = 48;

/// Deterministic spread of [count] hosts across the /24 (step 5 is coprime
/// with 254, so hosts stay distinct for count <= 254) instead of hammering
/// .1-.48 in a row. Same list every run — scan results stay comparable.
List<String> directPeerPool({int count = directPeerPoolSize}) {
  assert(count >= 0 && count <= 254);
  return [
    for (var i = 0; i < count; i++)
      '$directPeerNetwork.${(i * 5) % 254 + 1}',
  ];
}

/// Ordered candidate list: verified peer first, then cached peers, then the
/// 48-candidate pool. Duplicates are dropped keeping the earliest (highest
/// priority) occurrence, so a verified peer that is also in the pool is
/// probed once, first.
List<PeerCandidate> peerCandidates({
  String? verifiedPeer,
  List<String> cachedPeers = const [],
  int poolSize = directPeerPoolSize,
}) {
  final seen = <String>{};
  final out = <PeerCandidate>[];
  void add(String? peer, PeerSource source) {
    if (peer == null || peer.isEmpty) return;
    if (seen.add(peer)) out.add(PeerCandidate(peer, source));
  }

  add(verifiedPeer, PeerSource.verified);
  for (final p in cachedPeers) {
    add(p, PeerSource.cache);
  }
  for (final p in directPeerPool(count: poolSize)) {
    add(p, PeerSource.pool);
  }
  return out;
}

/// Parse the native scan's `acceptedPeers` payload
/// ([{peer:String, pingMs:int}, ...]). Malformed entries are skipped, not
/// invented; an absent/non-list payload yields an empty list.
List<AcceptedPeer> parseAcceptedPeers(dynamic raw) {
  if (raw is! List) return const [];
  final out = <AcceptedPeer>[];
  for (final entry in raw) {
    if (entry is Map && entry['peer'] != null && entry['pingMs'] is num) {
      out.add(AcceptedPeer(
          entry['peer'].toString(), (entry['pingMs'] as num).toInt()));
    }
  }
  return out;
}

/// Fastest accepted peer; ties keep native scan order. Null when nothing
/// was accepted — the caller must reject, never fall back to a forced peer.
AcceptedPeer? selectFastest(List<AcceptedPeer> accepted) {
  AcceptedPeer? best;
  for (final p in accepted) {
    if (best == null || p.pingMs < best.pingMs) best = p;
  }
  return best;
}

/// Accepted peers ranked fastest-first (stable for equal pings).
List<AcceptedPeer> rankAccepted(List<AcceptedPeer> accepted) {
  final indexed = [
    for (var i = 0; i < accepted.length; i++) (i, accepted[i]),
  ]..sort((a, b) {
      final byPing = a.$2.pingMs.compareTo(b.$2.pingMs);
      return byPing != 0 ? byPing : a.$1.compareTo(b.$1);
    });
  return [for (final e in indexed) e.$2];
}
