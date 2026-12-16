import mod.sketchlibx.flutter.FlutterWorkspace;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Build a trusted, synthetic Flutter app using the same generator as Sketchware. */
public class FlutterRuntimeFixture {
    private static FlutterWorkspace.ScreenElement widget(FlutterWorkspace.WidgetKind kind, String label) {
        return new FlutterWorkspace.ScreenElement(kind, label);
    }
    private static FlutterWorkspace.ScreenElement action(String label, FlutterWorkspace.ButtonAction action, String arg) {
        return new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.BUTTON, label, "", 0,
                FlutterWorkspace.ElementAlignment.STRETCH, action, arg);
    }
    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[0]);
        Path archive = Files.createTempFile("sketchware-runtime-fixture", ".zip");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                for (Map.Entry<String,String> e : Map.of("pubspec.yaml", "name: sketchware_fixture\ndependencies:\n  flutter:\n    sdk: flutter\n",
                        "lib/main.dart", "void main() {}").entrySet()) {
                    zip.putNextEntry(new ZipEntry(e.getKey()));
                    zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            List<FlutterWorkspace.ScreenElement> form = Arrays.asList(
                    widget(FlutterWorkspace.WidgetKind.INPUT, "Name"),
                    widget(FlutterWorkspace.WidgetKind.SWITCH, "Notifications"),
                    widget(FlutterWorkspace.WidgetKind.CHECKBOX, "Accept"),
                    action("Message", FlutterWorkspace.ButtonAction.MESSAGE, "Hello from Sketchware"),
                    action("Reset", FlutterWorkspace.ButtonAction.RESET, ""),
                    action("Settings", FlutterWorkspace.ButtonAction.NAVIGATE, "/settings"),
                    widget(FlutterWorkspace.WidgetKind.BUTTON, "Submit"));
            List<FlutterWorkspace.ScreenElement> settings = Arrays.asList(
                    widget(FlutterWorkspace.WidgetKind.ROW_START, ""),
                    widget(FlutterWorkspace.WidgetKind.ICON, "settings"),
                    widget(FlutterWorkspace.WidgetKind.COLUMN_START, ""),
                    widget(FlutterWorkspace.WidgetKind.TEXT, "Settings page"),
                    widget(FlutterWorkspace.WidgetKind.GROUP_END, ""),
                    widget(FlutterWorkspace.WidgetKind.GROUP_END, ""));
            FlutterWorkspace.createDesign(archive.toFile(), "lib/screens/form_screen.dart",
                    new FlutterWorkspace.ScreenDesign("FormScreen", "Home", "", 16, 8, form, true));
            FlutterWorkspace.createDesign(archive.toFile(), "lib/screens/settings_screen.dart",
                    new FlutterWorkspace.ScreenDesign("SettingsScreen", "Settings", "", 16, 8, settings, false));
            Map<String,String> routes = new LinkedHashMap<>();
            routes.put("/home", "lib/screens/form_screen.dart");
            routes.put("/settings", "lib/screens/settings_screen.dart");
            FlutterWorkspace.createRouteEntry(archive.toFile(), "lib/sketchware_app.dart", routes, "/home");
            for (String file : Arrays.asList("lib/screens/form_screen.dart", "lib/screens/settings_screen.dart", "lib/sketchware_app.dart")) {
                Path target = output.resolve(file);
                Files.createDirectories(target.getParent());
                Files.writeString(target, FlutterWorkspace.readDart(archive.toFile(), file), StandardCharsets.UTF_8);
            }
            // Replace the disposable SDK template entry only, never a user's original file.
            Files.writeString(output.resolve("lib/main.dart"),
                    "import 'sketchware_app.dart' as generated;\nvoid main() => generated.main();\n", StandardCharsets.UTF_8);
        } finally { Files.deleteIfExists(archive); }
    }
}
