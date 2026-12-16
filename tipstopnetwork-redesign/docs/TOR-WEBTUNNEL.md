# Tor+WebTunnel — implementation contract (from Armin's UAC video/log, 2026-12-16)

Observed in the original UAC app and to be reproduced with our own UI/code:

- Country picker: rounded popup, search, suggested + all countries,
  automatic (no lock) first. Implemented in the redesign settings tab.
- Live steps card with real timer and real phases:
  bridges → transport → directory → circuits → tunnel, with real details
  (TLS reachability probe, WebTunnel, bootstrap %, loading relay
  descriptors). Current step also shown under the power disc.
- Bridge pool: ~93 built-in WebTunnel bridges, deduped by address
  (last fingerprint wins), visible scan/probe before Tor starts
  (~9 s observed), healthy/warm bridge remembered per network.
- Fragment fallback: if Tor stops with "Managed proxy failed to
  configure the pluggable transport's outgoing proxy (proxy is not
  supported)", retry automatically without the fragment proxy and keep
  fragment=false for that route.
- Bootstrap is slow (~43 s to 95%+ observed): show real % and elapsed
  timer, allow cancel; never fake progress.
- TUN: HEV backend, mtu=1280, sinkhole/webrtc/ipv6 packet filter.
- DomesticDirect (category-ir suffixes, ~196) + DomesticSocksSplit so
  domestic domains bypass / split correctly.

Our honesty law stays: "connected" only after real traffic through the
tunnel AND exit-country proof through Tor's own path; T1/unknown never
satisfies a country lock (ExitNodes alone is not proof).
