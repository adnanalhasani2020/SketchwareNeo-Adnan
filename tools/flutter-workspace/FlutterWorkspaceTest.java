import mod.sketchlibx.flutter.FlutterWorkspace;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class FlutterWorkspaceTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static File zip(Path dir, String name, Map<String,String> entries) throws Exception {
        File file = dir.resolve(name).toFile();
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
            for (Map.Entry<String,String> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file;
    }
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("flutter-workspace-test");
        try {
            String pubspec = "name: demo\ndependencies:\n  flutter:\n    sdk: flutter\n";
            Map<String,String> entries = new LinkedHashMap<>();
            entries.put("demo/pubspec.yaml", pubspec);
            entries.put("demo/lib/main.dart", "void main() {}");
            entries.put("demo/assets/sample.txt", "asset");
            entries.put("demo/android/app/build.gradle", "android {}");
            File source = zip(temp, "source.zip", entries);
            check(FlutterWorkspace.inspect(source).root.equals("demo/"), "wrapped root");
            File workspace = FlutterWorkspace.importArchive(source, temp.resolve("store").toFile());
            check(Arrays.equals(Files.readAllBytes(source.toPath()), Files.readAllBytes(workspace.toPath())), "byte-identical import");
            FlutterWorkspace.writeDart(workspace, "demo/lib/main.dart", "void main() { print('edited'); }");
            check(FlutterWorkspace.readDart(workspace, "demo/lib/main.dart").contains("edited"), "Dart edit");
            try (ZipFile z = new ZipFile(workspace)) {
                check(z.size() == entries.size(), "entry count");
                try (InputStream in = z.getInputStream(z.getEntry("demo/assets/sample.txt"))) {
                    check(new String(in.readAllBytes(), StandardCharsets.UTF_8).equals("asset"), "asset preserved");
                }
                check(z.getEntry("demo/android/app/build.gradle") != null, "Android Gradle preserved");
            }
            check(FlutterWorkspace.inspect(workspace).packageName.equals("demo"), "package name");
            check(FlutterWorkspace.readPubspec(workspace).equals(pubspec), "read pubspec");
            String updated = pubspec + "  http: ^1.0.0\n";
            FlutterWorkspace.writePubspec(workspace, updated);
            check(FlutterWorkspace.readPubspec(workspace).equals(updated), "dependency edit");
            FlutterWorkspace.createDart(workspace, "lib/screens/home.dart", "class Home {}");
            check(FlutterWorkspace.readDart(workspace, "demo/lib/screens/home.dart").equals("class Home {}"), "create nested Dart file");
            FlutterWorkspace.createMaterialScreen(workspace, "lib/screens/welcome_screen.dart", "WelcomeScreen",
                    "Welcome $user", "It's a test\nمرحبا", "Continue");
            String generated = FlutterWorkspace.readDart(workspace, "demo/lib/screens/welcome_screen.dart");
            check(generated.contains("class WelcomeScreen extends StatelessWidget"), "screen class");
            check(generated.contains("FilledButton(onPressed: onPressed"), "optional callback");
            check(generated.contains("Welcome \\$user"), "Dart interpolation escaped");
            check(generated.contains("It\\'s a test\\nمرحبا"), "Dart text escaped");
            check(!FlutterWorkspace.materialScreenSource("EmptyScreen", "Title", "Body", "").contains("FilledButton"), "optional button");
            boolean badClass = false;
            try { FlutterWorkspace.materialScreenSource("Scaffold", "Title", "Body", ""); }
            catch (IOException expected) { badClass = true; }
            check(badClass, "conflicting class name rejected");
            List<FlutterWorkspace.ScreenElement> layout = Arrays.asList(
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.TEXT, "Welcome"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.INPUT, "Phone"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.CARD, "Details"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.DIVIDER, ""),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.SPACER, ""),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, "Save"));
            FlutterWorkspace.createComposedScreen(workspace, "lib/screens/composed_screen.dart", "ComposedScreen", "Home", layout);
            String composed = FlutterWorkspace.readDart(workspace, "demo/lib/screens/composed_screen.dart");
            check(composed.contains("ListView(") && composed.contains("TextField(")
                    && composed.contains("Card(") && composed.contains("Divider()"), "composed widget types");
            check(composed.indexOf("Text('Welcome')") < composed.indexOf("TextField(")
                    && composed.indexOf("TextField(") < composed.indexOf("FilledButton("), "widget order retained");
            check(composed.contains("onAction!(5)"), "button callback index");
            boolean emptyLayout = false;
            try { FlutterWorkspace.composeScreenSource("EmptyScreen", "", Collections.emptyList()); }
            catch (IOException expected) { emptyLayout = true; }
            check(emptyLayout, "empty layout rejected");
            String designPath = "demo/lib/screens/composed_screen.dart";
            FlutterWorkspace.ScreenDesign initial = FlutterWorkspace.readDesign(workspace, designPath);
            check(initial.elements.size() == 6 && initial.padding == 16, "saved design roundtrip");
            FlutterWorkspace.ScreenDesign changed = new FlutterWorkspace.ScreenDesign(initial.className,
                    "واجهة جديدة", "#aabbcc", 24, 8, initial.elements);
            FlutterWorkspace.saveDesign(workspace, designPath, initial, changed);
            String styled = FlutterWorkspace.readDart(workspace, designPath);
            check(styled.contains("Color(0xFFAABBCC)") && styled.contains("EdgeInsets.all(24)")
                    && styled.contains("SizedBox(height: 8)"), "design style generated");
            check(FlutterWorkspace.readDesign(workspace, designPath).title.equals("واجهة جديدة"), "design reload");
            byte[] beforeConflict = Files.readAllBytes(workspace.toPath());
            boolean staleDesign = false;
            try { FlutterWorkspace.saveDesign(workspace, designPath, initial, changed); }
            catch (IOException expected) { staleDesign = true; }
            check(staleDesign && Arrays.equals(beforeConflict, Files.readAllBytes(workspace.toPath())), "stale design rejected");
            boolean editedDesign = false;
            try { FlutterWorkspace.parseDesign(styled + "// manual edit\n"); }
            catch (IOException expected) { editedDesign = true; }
            check(editedDesign, "manual edits protected");
            boolean invalidColor = false;
            try { FlutterWorkspace.designSource(new FlutterWorkspace.ScreenDesign("HomeScreen", "", "#nope", 16, 12, layout)); }
            catch (IOException expected) { invalidColor = true; }
            check(invalidColor, "invalid background rejected");
            check(styled.startsWith("// sketchware-flutter-design-v1: "), "legacy format remains stable");
            FlutterWorkspace.ScreenElement styledText = new FlutterWorkspace.ScreenElement(
                    FlutterWorkspace.WidgetKind.TEXT, "Title", "#aabbcc", 22, FlutterWorkspace.ElementAlignment.CENTER);
            FlutterWorkspace.ScreenElement styledInput = new FlutterWorkspace.ScreenElement(
                    FlutterWorkspace.WidgetKind.INPUT, "Phone", "#112233", 18, FlutterWorkspace.ElementAlignment.STRETCH);
            FlutterWorkspace.ScreenElement styledDivider = new FlutterWorkspace.ScreenElement(
                    FlutterWorkspace.WidgetKind.DIVIDER, "", "#445566", 0, FlutterWorkspace.ElementAlignment.STRETCH);
            FlutterWorkspace.ScreenDesign advanced = new FlutterWorkspace.ScreenDesign("ComposedScreen", "New title", "", 16, 12,
                    Arrays.asList(styledText, styledInput, styledDivider));
            String advancedSource = FlutterWorkspace.designSource(advanced);
            check(advancedSource.startsWith("// sketchware-flutter-design-v2: "), "styled design version");
            check(advancedSource.contains("Align(alignment: AlignmentDirectional.center, child: Text('Title', style: const TextStyle(color: Color(0xFFAABBCC), fontSize: 22, ))"), "styled text generation");
            check(advancedSource.contains("TextField(style: const TextStyle(color: Color(0xFF112233), fontSize: 18, ), decoration:"), "input text style generation");
            check(advancedSource.contains("const Divider(color: Color(0xFF445566))"), "divider color generation");
            FlutterWorkspace.ScreenDesign reopened = FlutterWorkspace.parseDesign(advancedSource);
            check(reopened.elements.get(0).fontSize == 22 && reopened.elements.get(0).color.equals("#AABBCC")
                    && reopened.elements.get(0).alignment == FlutterWorkspace.ElementAlignment.CENTER, "style metadata retained");
            FlutterWorkspace.saveDesign(workspace, designPath, FlutterWorkspace.readDesign(workspace, designPath), advanced);
            check(FlutterWorkspace.readDart(workspace, designPath).equals(advancedSource), "legacy design upgrade");
            boolean badFont = false;
            try {
                FlutterWorkspace.composeScreenSource("BadFontScreen", "", Collections.singletonList(
                        new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.TEXT, "", "", 1000, FlutterWorkspace.ElementAlignment.STRETCH)));
            } catch (IOException expected) { badFont = true; }
            check(badFont, "invalid font size rejected");
            List<FlutterWorkspace.ScreenElement> nestedLayout = Arrays.asList(
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.ROW_START, ""),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.ICON, "home", "#112233", 24, FlutterWorkspace.ElementAlignment.CENTER),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.COLUMN_START, ""),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.TEXT, "Details"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, "Open"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.GROUP_END, ""),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.GROUP_END, ""),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.SWITCH, "Enabled"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.CHECKBOX, "Accept"));
            FlutterWorkspace.ScreenDesign nestedDesign = new FlutterWorkspace.ScreenDesign("NestedScreen", "Nested", "", 16, 12, nestedLayout);
            String nestedSource = FlutterWorkspace.designSource(nestedDesign);
            check(nestedSource.startsWith("// sketchware-flutter-design-v3: "), "nested metadata version");
            check(nestedSource.contains("Row(children: [") && nestedSource.contains("Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: ["), "nested Row/Column");
            check(nestedSource.contains("Icon(Icons.home, color: Color(0xFF112233), size: 24)"), "Material icon style");
            check(nestedSource.contains("SwitchListTile(") && nestedSource.contains("CheckboxListTile("), "additional widgets");
            check(nestedSource.contains("onAction!(4)"), "nested callback index");
            check(FlutterWorkspace.parseDesign(nestedSource).elements.size() == 9, "nested roundtrip");
            FlutterWorkspace.createDesign(workspace, "lib/screens/nested_screen.dart", nestedDesign);
            check(FlutterWorkspace.readDesign(workspace, "demo/lib/screens/nested_screen.dart").elements.size() == 9, "nested archive persistence");
            boolean unmatched = false;
            try { FlutterWorkspace.composeScreenSource("BadGroupScreen", "", nestedLayout.subList(0, 5)); }
            catch (IOException expected) { unmatched = true; }
            check(unmatched, "unclosed group rejected");
            boolean invalidIcon = false;
            try { FlutterWorkspace.composeScreenSource("BadIconScreen", "", Collections.singletonList(
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.ICON, "home); unexpected("))); }
            catch (IOException expected) { invalidIcon = true; }
            check(invalidIcon, "unrecognized icon rejected");
            List<FlutterWorkspace.ScreenElement> form = Arrays.asList(
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.INPUT, "Name"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.SWITCH, "Notifications"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.CHECKBOX, "Accept"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, "Save"));
            FlutterWorkspace.ScreenDesign interactiveDesign = new FlutterWorkspace.ScreenDesign("FormScreen", "Form", "", 16, 12, form, true);
            String interactiveCode = FlutterWorkspace.designSource(interactiveDesign);
            check(interactiveCode.startsWith("// sketchware-flutter-design-v4: "), "interactive metadata");
            check(interactiveCode.contains("class FormScreen extends StatefulWidget"), "stateful widget");
            check(interactiveCode.contains("TextFormField(key: const ValueKey(0), initialValue: _inputs[0], onChanged: (value) => _inputs[0] = value"), "retained text input");
            check(interactiveCode.contains("_toggles[1] = value;") && interactiveCode.contains("_toggles[2] = value ?? false;"), "toggle state");
            check(interactiveCode.contains("_handleAction(3)") && interactiveCode.contains("Map<int, String>.unmodifiable(_inputs)"), "submit callback with immutable state");
            check(FlutterWorkspace.parseDesign(interactiveCode).interactive, "interactive design roundtrip");
            check(!FlutterWorkspace.parseDesign(nestedSource).interactive, "v3 unchanged");
            FlutterWorkspace.createDesign(workspace, "lib/screens/form_screen.dart", interactiveDesign);
            check(FlutterWorkspace.readDesign(workspace, "demo/lib/screens/form_screen.dart").interactive, "interactive persistence");
            List<FlutterWorkspace.ScreenElement> actions = Arrays.asList(
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.INPUT, "Name"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, "Hello", "", 0,
                            FlutterWorkspace.ElementAlignment.STRETCH, FlutterWorkspace.ButtonAction.MESSAGE, "Hello $user"),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, "Clear", "", 0,
                            FlutterWorkspace.ElementAlignment.STRETCH, FlutterWorkspace.ButtonAction.RESET, ""),
                    new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, "Settings", "", 0,
                            FlutterWorkspace.ElementAlignment.STRETCH, FlutterWorkspace.ButtonAction.NAVIGATE, "/settings"));
            FlutterWorkspace.ScreenDesign actionDesign = new FlutterWorkspace.ScreenDesign("ActionScreen", "Actions", "", 16, 12, actions, true);
            String actionCode = FlutterWorkspace.designSource(actionDesign);
            check(actionCode.startsWith("// sketchware-flutter-design-v5: "), "action metadata");
            check(actionCode.contains("ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Hello \\$user')))"), "message action escaped");
            check(actionCode.contains("_formRevision++") && actionCode.contains("ValueKey(_formRevision * 1000 + 0)"), "reset refreshes text fields");
            check(actionCode.contains("Navigator.of(context).pushNamed('/settings')"), "named route");
            check(actionCode.contains("FilledButton(onPressed: () => _handleAction(1)"), "built-in action enabled without callback");
            check(FlutterWorkspace.parseDesign(actionCode).elements.get(3).action == FlutterWorkspace.ButtonAction.NAVIGATE, "action roundtrip");
            check(FlutterWorkspace.parseDesign(interactiveCode).interactive, "v4 remains compatible");
            boolean staticAction = false;
            try { FlutterWorkspace.composeScreenSource("StaticScreen", "", actions); }
            catch (IOException expected) { staticAction = true; }
            check(staticAction, "static actions rejected");
            boolean badRoute = false;
            try {
                FlutterWorkspace.designSource(new FlutterWorkspace.ScreenDesign("RouteScreen", "", "", 16, 12,
                    Collections.singletonList(new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, "Go", "", 0,
                        FlutterWorkspace.ElementAlignment.STRETCH, FlutterWorkspace.ButtonAction.NAVIGATE, "https://example.com")), true));
            } catch (IOException expected) { badRoute = true; }
            check(badRoute, "invalid named route rejected");
            FlutterWorkspace.createDesign(workspace, "lib/screens/action_screen.dart", actionDesign);
            Map<String, FlutterWorkspace.ScreenDesign> availableRoutes = FlutterWorkspace.findRouteScreens(workspace);
            check(availableRoutes.containsKey("lib/screens/action_screen.dart"), "generated route screen discovered");
            check(!availableRoutes.containsKey("lib/main.dart"), "ordinary source excluded from generated routes");
            Map<String, String> routes = new LinkedHashMap<>();
            routes.put("/home", "lib/screens/action_screen.dart");
            routes.put("/settings", "lib/screens/form_screen.dart");
            FlutterWorkspace.createRouteEntry(workspace, "lib/sketchware_app.dart", routes, "/home");
            String routeCode = FlutterWorkspace.readDart(workspace, "demo/lib/sketchware_app.dart");
            check(routeCode.contains("import 'screens/action_screen.dart' as screen0;"), "relative import");
            check(routeCode.contains("'/': (context) => screen0.ActionScreen()"), "start screen");
            check(routeCode.contains("'/settings': (context) => screen1.FormScreen()"), "registered route");
            check(!FlutterWorkspace.findRouteScreens(workspace).containsKey("lib/sketchware_app.dart"), "entry not treated as screen");
            byte[] beforeRejectedEntry = Files.readAllBytes(workspace.toPath());
            boolean missingRoute = false;
            try { FlutterWorkspace.createRouteEntry(workspace, "lib/another_app.dart",
                    Collections.singletonMap("/home", "lib/screens/action_screen.dart"), "/home"); }
            catch (IOException expected) { missingRoute = true; }
            check(missingRoute, "unregistered navigation rejected");
            boolean mainOverwrite = false;
            try { FlutterWorkspace.createRouteEntry(workspace, "lib/main.dart", routes, "/home"); }
            catch (IOException expected) { mainOverwrite = true; }
            check(mainOverwrite && Arrays.equals(beforeRejectedEntry, Files.readAllBytes(workspace.toPath())), "original entry and archive protected");
            byte[] saved = Files.readAllBytes(workspace.toPath());
            boolean duplicate = false;
            try { FlutterWorkspace.createDart(workspace, "lib/screens/home.dart", "overwrite"); }
            catch (IOException expected) { duplicate = true; }
            check(duplicate, "duplicate source rejected");
            boolean badPath = false;
            try { FlutterWorkspace.createDart(workspace, "lib/../escape.dart", "bad"); }
            catch (IOException expected) { badPath = true; }
            check(badPath, "unsafe source path rejected");
            boolean badPubspec = false;
            try { FlutterWorkspace.writePubspec(workspace, "name: demo"); }
            catch (IOException expected) { badPubspec = true; }
            check(badPubspec, "Flutter SDK dependency protected");
            check(Arrays.equals(saved, Files.readAllBytes(workspace.toPath())), "failed edits preserve archive");
            FlutterWorkspace.addGitHubBuildWorkflow(workspace);
            String workflowPath = "demo/.github/workflows/sketchware-flutter-build.yml";
            try (ZipFile z = new ZipFile(workspace)) {
                ZipEntry wf = z.getEntry(workflowPath);
                check(wf != null, "workflow added at Flutter root");
                try (InputStream in = z.getInputStream(wf)) {
                    String yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    check(yaml.contains("workflow_dispatch:"), "manual trigger");
                    check(yaml.contains("flutter pub get"), "dependency install");
                    check(yaml.contains("flutter build apk --debug"), "debug APK build");
                    check(yaml.contains("persist-credentials: false"), "no persistent checkout credentials");
                    check(!yaml.contains("push:") && !yaml.contains("pull_request:"), "no automatic trigger");
                }
            }
            byte[] configured = Files.readAllBytes(workspace.toPath());
            boolean existingWorkflow = false;
            try { FlutterWorkspace.addGitHubBuildWorkflow(workspace); }
            catch (IOException expected) { existingWorkflow = true; }
            check(existingWorkflow, "existing workflow not overwritten");
            check(Arrays.equals(configured, Files.readAllBytes(workspace.toPath())), "workflow unchanged");
            File nonAndroid = zip(temp, "package.zip", Map.of("pubspec.yaml", pubspec, "lib/main.dart", "void main() {}"));
            boolean noAndroid = false;
            try { FlutterWorkspace.addGitHubBuildWorkflow(nonAndroid); }
            catch (IOException expected) { noAndroid = true; }
            check(noAndroid, "missing Android target rejected");
            check(FlutterWorkspace.list(workspace.getParentFile()).size() == 1, "workspace list");
            File android = zip(temp, "android.zip", Map.of("app/src/main/AndroidManifest.xml", "<manifest/>"));
            check(FlutterWorkspace.inspect(android) == null, "native project routing");
            entries.put("../escape.dart", "bad");
            boolean refused = false;
            try { FlutterWorkspace.inspect(zip(temp, "unsafe.zip", entries)); }
            catch (IOException expected) { refused = true; }
            check(refused, "path traversal rejected");
            System.out.println("Flutter workspace tests passed.");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(temp)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
            }
        }
    }
}
