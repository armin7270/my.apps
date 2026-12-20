import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/wizard.dart';

WizardProbe probe({
  bool dnsOk = true,
  bool traceOk = true,
  String? loc = 'IR',
  bool httpsOk = true,
  int httpsMs = 400,
  bool vpnConnected = false,
  bool killSwitchBlocking = false,
}) =>
    WizardProbe(
      dnsOk: dnsOk,
      dnsMs: 30,
      traceOk: traceOk,
      traceMs: 300,
      ip: traceOk ? '1.2.3.4' : null,
      loc: loc,
      httpsOk: httpsOk,
      httpsMs: httpsMs,
      vpnConnected: vpnConnected,
      killSwitchBlocking: killSwitchBlocking,
    );

void main() {
  test('wizard: already connected probe is not a fresh recommendation', () {
    final r = wizardRecommend(probe(vpnConnected: true, loc: 'DE'));
    expect(r.verdict, WizardVerdict.alreadyConnected);
    expect(r.canConnect, isFalse);
  });

  test('wizard: everything blocked -> Auto, no lock, all engines race', () {
    final r = wizardRecommend(
        probe(dnsOk: false, traceOk: false, loc: null, httpsOk: false));
    expect(r.verdict, WizardVerdict.networkBlocked);
    expect(r.suggestedLock, isNull);
    expect(r.canConnect, isTrue);
    expect(r.reasonFa, contains('بدون قفل'));
  });

  test('wizard: DNS broken but trace ok -> dnsBroken, no lock', () {
    final r = wizardRecommend(probe(dnsOk: false));
    expect(r.verdict, WizardVerdict.dnsBroken);
    expect(r.suggestedLock, isNull);
  });

  test('wizard: filtered HTTPS -> NL lock keeps Geph Free in race', () {
    final blocked = wizardRecommend(probe(httpsOk: false));
    expect(blocked.verdict, WizardVerdict.filtered);
    expect(blocked.suggestedLock, 'NL');
    final slow = wizardRecommend(probe(httpsMs: 4500));
    expect(slow.verdict, WizardVerdict.filtered);
    expect(slow.suggestedLock, 'NL');
  });

  test('wizard: already foreign + healthy -> optional connect', () {
    final r = wizardRecommend(probe(loc: 'NL', httpsMs: 300));
    expect(r.verdict, WizardVerdict.alreadyForeign);
    expect(r.suggestedLock, isNull);
    expect(r.reasonFa, contains('NL'));
  });

  test('wizard: healthy direct IR -> Auto no lock', () {
    final r = wizardRecommend(probe());
    expect(r.verdict, WizardVerdict.healthyDirect);
    expect(r.suggestedLock, isNull);
    expect(r.canConnect, isTrue);
  });

  test('wizard: kill switch sealing is stated, verdict unchanged', () {
    final r = wizardRecommend(probe(killSwitchBlocking: true));
    expect(r.verdict, WizardVerdict.healthyDirect);
    expect(r.reasonFa, contains('Kill Switch'));
    expect(r.reasonEn, contains('Kill Switch'));
  });
}
