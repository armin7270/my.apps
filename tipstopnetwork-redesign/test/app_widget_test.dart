// First-frame smoke test: the home screen must render on a phone
// size with no layout exception (regression: 3.0.4 blank screen from
// Row(stretch) with unbounded height inside the scrolling column).
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/main.dart';

void main() {
  testWidgets('home renders without exception on phone size',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 100));
    expect(tester.takeException(), isNull);
    expect(find.text('AUTO ENGINE'), findsOneWidget);
    expect(find.text('قفل کشور'), findsOneWidget);
    expect(find.text('لوکیشن من'), findsOneWidget);
  });

  testWidgets('home renders without exception on narrow size',
      (tester) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    FlutterError.onError = (d) => debugPrint('DEEP: ${d.toStringDeep()}');
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 100));
    final ex = tester.takeException();
    if (ex != null) debugPrint('LAYOUT-EXCEPTION: $ex');
    expect(ex, isNull);
  });
}
