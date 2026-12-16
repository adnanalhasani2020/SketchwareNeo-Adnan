import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sketchware_fixture/screens/form_screen.dart';
import 'package:sketchware_fixture/sketchware_app.dart';

void main() {
  testWidgets('generated form collects, submits and resets real widget state',
      (tester) async {
    int? submitted;
    Map<int, String>? inputs;
    Map<int, bool>? toggles;
    await tester.pumpWidget(MaterialApp(
      home: FormScreen(onSubmit: (index, values, states) {
        submitted = index;
        inputs = values;
        toggles = states;
      }),
    ));
    final field = find.byType(TextFormField);
    await tester.enterText(field, 'Adnan');
    await tester.tap(find.byType(SwitchListTile));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(CheckboxListTile));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Submit'));
    await tester.tap(find.text('Submit'));
    await tester.pumpAndSettle();
    expect(submitted, 6);
    expect(inputs?[0], 'Adnan');
    expect(toggles?[1], true);
    expect(toggles?[2], true);

    await tester.ensureVisible(find.text('Reset'));
    await tester.tap(find.text('Reset'));
    await tester.pumpAndSettle();
    expect(tester.widget<EditableText>(find.byType(EditableText)).controller.text, '');
    expect(tester.widget<SwitchListTile>(find.byType(SwitchListTile)).value, false);
    expect(tester.widget<CheckboxListTile>(find.byType(CheckboxListTile)).value, false);
  });

  testWidgets('generated app performs messages and named navigation',
      (tester) async {
    await tester.pumpWidget(const SketchwareGeneratedApp());
    await tester.ensureVisible(find.text('Message'));
    await tester.tap(find.text('Message'));
    await tester.pump();
    expect(find.text('Hello from Sketchware'), findsOneWidget);
    await tester.pump(const Duration(seconds: 5));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Settings'));
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    expect(find.text('Settings page'), findsOneWidget);
    expect(find.byIcon(Icons.settings), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
