/// Quick-start wizard recommendation logic (pure, unit-tested).
///
/// The wizard probes the REAL direct network (DNS lookup, Cloudflare
/// trace, timed foreign HTTPS) and must recommend from those measured
/// facts only — never a fixed "Auto + lock something" answer. The old
/// wizard always recommended Auto with an optional lock even when the
/// probe showed the network was already foreign, fully blocked, or
/// measured through the VPN itself (Armin, 2026-12-20).
library;

/// Measured probe facts. Null/false means that probe really failed;
/// nothing here is invented or defaulted to a healthy value.
class WizardProbe {
  const WizardProbe({
    required this.dnsOk,
    required this.dnsMs,
    required this.traceOk,
    required this.traceMs,
    required this.ip,
    required this.loc,
    required this.httpsOk,
    required this.httpsMs,
    required this.vpnConnected,
    required this.killSwitchBlocking,
  });

  final bool dnsOk;
  final int dnsMs;
  final bool traceOk;
  final int traceMs;
  final String? ip;
  final String? loc;
  final bool httpsOk;
  final int httpsMs;

  /// Probe ran while our VPN was up: it measured the VPN exit, not
  /// the direct network, so it must not drive a fresh recommendation.
  final bool vpnConnected;

  /// Kill Switch is sealing user traffic right now. Our own package
  /// bypasses the blocking TUN, so the probe still measures the
  /// direct network — but the user must be told traffic stays sealed
  /// until this connect succeeds.
  final bool killSwitchBlocking;
}

enum WizardVerdict {
  /// Already connected: probe measured the VPN exit.
  alreadyConnected,

  /// Nothing answered (DNS + trace + HTTPS all failed): heavy
  /// filtering or no network. No country lock — a lock only narrows
  /// the race when every engine is needed.
  networkBlocked,

  /// DNS is broken but IP-literal paths may still work: engines that
  /// scan IP literals / bridges (PoW scan, Tor bridges) must race
  /// without a lock.
  dnsBroken,

  /// Foreign HTTPS blocked/slow while trace answered: filtered
  /// network, resilient engines race; NL lock keeps Geph Free in the
  /// race (it has no US/DE exit), no lock is fastest.
  filtered,

  /// Direct network already exits abroad and HTTPS is healthy:
  /// another VPN may already be on; connecting is optional.
  alreadyForeign,

  /// Direct Iranian network, HTTPS healthy: Auto, no lock needed
  /// unless the user wants a specific exit country.
  healthyDirect,
}

class WizardRecommendation {
  const WizardRecommendation({
    required this.verdict,
    required this.suggestedLock,
    required this.canConnect,
    required this.reasonFa,
    required this.reasonEn,
  });

  final WizardVerdict verdict;

  /// Country lock the wizard pre-selects (user can change it).
  final String? suggestedLock;

  /// False only when a one-tap connect would be meaningless
  /// (already connected through our VPN).
  final bool canConnect;
  final String reasonFa;
  final String reasonEn;
}

WizardRecommendation wizardRecommend(WizardProbe p) {
  if (p.vpnConnected) {
    return const WizardRecommendation(
      verdict: WizardVerdict.alreadyConnected,
      suggestedLock: null,
      canConnect: false,
      reasonFa:
          'همین حالا وصلی؛ این تست خروجی VPN را اندازه گرفت، نه اینترنت مستقیم را. برای پیشنهاد تازه اول قطع کن.',
      reasonEn:
          'You are already connected; this probe measured the VPN exit, not the direct network. Disconnect first for a fresh recommendation.',
    );
  }
  final ksNoteFa = p.killSwitchBlocking
      ? ' Kill Switch اینترنت بقیه برنامه‌ها را بسته نگه داشته تا این اتصال موفق شود.'
      : '';
  final ksNoteEn = p.killSwitchBlocking
      ? ' Kill Switch keeps other apps sealed until this connect succeeds.'
      : '';
  if (!p.dnsOk && !p.traceOk && !p.httpsOk) {
    return WizardRecommendation(
      verdict: WizardVerdict.networkBlocked,
      suggestedLock: null,
      canConnect: true,
      reasonFa:
          'هیچ‌کدام از تست‌های واقعی جواب نداد (DNS و trace و HTTPS خارجی)؛ شبکه یا قطع است یا به‌شدت فیلتر شده. پیشنهاد: Auto بدون قفل کشور تا هر سه موتور (PoW و Tor و Geph) در مسابقه باشند؛ قفل کشور فقط انتخاب‌ها را کمتر می‌کند.$ksNoteFa',
      reasonEn:
          'No real probe answered (DNS, trace and foreign HTTPS); the network is down or heavily filtered. Recommendation: Auto with no country lock so all three engines (PoW, Tor, Geph) race; a lock only narrows the choices.$ksNoteEn',
    );
  }
  if (!p.dnsOk) {
    return WizardRecommendation(
      verdict: WizardVerdict.dnsBroken,
      suggestedLock: null,
      canConnect: true,
      reasonFa:
          'DNS شبکه جواب نمی‌دهد، ولی مسیرهای آی‌پی مستقیم هنوز ممکن‌اند. پیشنهاد: Auto بدون قفل؛ اسکن PoW و پل‌های Tor به DNS سیستم وابسته نیستند و داخل تونل DNS از مسیر VPN حل می‌شود.$ksNoteFa',
      reasonEn:
          'Network DNS does not answer, but direct-IP paths may still work. Recommendation: Auto with no lock; the PoW scan and Tor bridges do not depend on system DNS, and inside the tunnel DNS resolves through the VPN.$ksNoteEn',
    );
  }
  final loc = (p.loc ?? '').toUpperCase();
  if (p.traceOk && loc.isNotEmpty && loc != 'IR' && p.httpsOk && p.httpsMs <= 3000) {
    return WizardRecommendation(
      verdict: WizardVerdict.alreadyForeign,
      suggestedLock: null,
      canConnect: true,
      reasonFa:
          'اینترنت مستقیم همین حالا از کشور $loc بیرون می‌رود و HTTPS خارجی سالم است (${p.httpsMs} ms)؛ شاید VPN دیگری روشن است. اتصال TipFree اختیاری است؛ اگر وصل می‌شوی Auto بدون قفل سریع‌ترین است.$ksNoteFa',
      reasonEn:
          'Your direct network already exits in $loc and foreign HTTPS is healthy (${p.httpsMs} ms); another VPN may already be on. Connecting TipFree is optional; if you do, Auto with no lock is fastest.$ksNoteEn',
    );
  }
  if (!p.httpsOk || p.httpsMs > 3000) {
    return WizardRecommendation(
      verdict: WizardVerdict.filtered,
      suggestedLock: 'NL',
      canConnect: true,
      reasonFa:
          '${p.httpsOk ? 'HTTPS خارجی کند است (${p.httpsMs} ms)' : 'HTTPS خارجی مسدود/مختل است'}؛ شبکه فیلتر شده. پیشنهاد: Auto با قفل NL تا Geph رایگان هم در مسابقه بماند (خروجی آمریکا و آلمان ندارد)؛ بدون قفل هم می‌شود و سریع‌ترین اثبات‌شده برنده است.$ksNoteFa',
      reasonEn:
          '${p.httpsOk ? 'Foreign HTTPS is slow (${p.httpsMs} ms)' : 'Foreign HTTPS is blocked/disrupted'}; the network is filtered. Recommendation: Auto locked to NL so Geph Free stays in the race (it has no US/DE exit); no lock also works and the fastest proven engine wins.$ksNoteEn',
    );
  }
  return WizardRecommendation(
    verdict: WizardVerdict.healthyDirect,
    suggestedLock: null,
    canConnect: true,
    reasonFa:
        'HTTPS خارجی پاسخ می‌دهد (${p.httpsMs} ms) و شبکه مستقیم سالم به نظر می‌رسد. پیشنهاد: Auto بدون قفل کشور؛ فقط اگر کشور خروجی خاصی می‌خواهی قفل کن.$ksNoteFa',
    reasonEn:
        'Foreign HTTPS responds (${p.httpsMs} ms) and the direct network looks healthy. Recommendation: Auto with no country lock; lock only if you want a specific exit country.$ksNoteEn',
  );
}
