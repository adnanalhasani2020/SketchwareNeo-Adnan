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
