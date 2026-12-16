package mod.sketchlibx.flutter;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Flutter projects are preserved as ZIP workspaces, never translated to Android blocks. */
public final class FlutterWorkspace {
    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    private static final int MAX_ENTRIES = 50000;
    private static final int MAX_TEXT = 1024 * 1024;
    private static final Pattern FLUTTER = Pattern.compile("(?m)^\\s*sdk\\s*:\\s*['\"]?flutter['\"]?\\s*(?:#.*)?$");
    public static final class Report {
        public final String root;
        public final List<String> dartFiles;
        public final String packageName;
        Report(String root, List<String> files, String packageName) {
            this.packageName = packageName;
            this.root = root;
            this.dartFiles = Collections.unmodifiableList(new ArrayList<>(files));
        }
    }
    private FlutterWorkspace() {}
    /** Null means no Flutter package detected; ambiguous roots are rejected. */
    public static Report inspect(File archive) throws IOException {
        if (archive.length() > MAX_BYTES) throw new IOException("Archive exceeds 1 GB.");
        try (ZipFile zip = new ZipFile(archive)) {
            // Leave non-Flutter archives to the existing Android importer.
            boolean flutterCandidate = false;
            Enumeration<? extends ZipEntry> probe = zip.entries();
            int scanned = 0;
            while (probe.hasMoreElements()) {
                ZipEntry e = probe.nextElement();
                if (++scanned > MAX_ENTRIES) throw new IOException("Too many archive entries.");
                String name = e.getName();
                if (!e.isDirectory() && (name.equals("pubspec.yaml") || name.endsWith("/pubspec.yaml"))
                        && e.getSize() >= 0 && e.getSize() <= MAX_TEXT
                        && FLUTTER.matcher(readText(zip, e)).find()) {
                    flutterCandidate = true;
                    break;
                }
            }
            if (!flutterCandidate) return null;
            Set<String> names = new HashSet<>();
            List<String> roots = new ArrayList<>(), darts = new ArrayList<>();
            long bytes = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (++count > MAX_ENTRIES) throw new IOException("Too many archive entries.");
                String name = e.getName();
                validateName(name);
                if (!names.add(name)) throw new IOException("Duplicate ZIP entry: " + name);
                if (e.isDirectory()) continue;
                long size = e.getSize();
                if (size < 0 || size > MAX_BYTES - bytes) throw new IOException("Archive expands beyond 1 GB.");
                bytes += size;
                if (name.equals("pubspec.yaml") || name.endsWith("/pubspec.yaml")) {
                    if (size <= MAX_TEXT && FLUTTER.matcher(readText(zip, e)).find())
                        roots.add(name.substring(0, name.length() - "pubspec.yaml".length()));
                }
                if (name.endsWith(".dart")) darts.add(name);
            }
            if (roots.isEmpty()) return null;
            // Prefer the outermost Flutter package; refuse unrelated packages in a monorepo.
            roots.sort(Comparator.comparingInt(String::length));
            String root = roots.get(0);
            for (String candidate : roots)
                if (!candidate.startsWith(root)) throw new IOException("Multiple Flutter roots; select one package.");
            List<String> sources = new ArrayList<>();
            boolean hasLib = false;
            for (String name : darts) if (name.startsWith(root)) {
                sources.add(name);
                if (name.startsWith(root + "lib/")) hasLib = true;
            }
            if (!hasLib) throw new IOException("Flutter package has no Dart source in lib/.");
            Collections.sort(sources);
            String pubspec = readText(zip, zip.getEntry(root + "pubspec.yaml"));
            java.util.regex.Matcher name = Pattern.compile("(?m)^name[ \\t]*:[ \\t]*['\"]?([a-z][a-z0-9_]*)['\"]?[ \\t]*(?:#.*)?$").matcher(pubspec);
            return new Report(root, sources, name.find() ? name.group(1) : "flutter_project");
        }
    }
    private static void validateName(String name) throws IOException {
        if (name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0
                || name.matches("^[A-Za-z]:.*")) throw new IOException("Unsafe archive path.");
        String[] parts = name.split("/", -1);
        for (int i = 0; i < parts.length; i++)
            if (".".equals(parts[i]) || "..".equals(parts[i]) || (parts[i].isEmpty() && i < parts.length - 1))
                throw new IOException("Unsafe archive path: " + name);
    }
    /** Preserve source archive byte-for-byte; commit only a verified copy. */
    public static File importArchive(File source, File workspaceDir) throws IOException {
        if (inspect(source) == null) throw new IOException("Not a Flutter project.");
        if (!workspaceDir.isDirectory() && !workspaceDir.mkdirs()) throw new IOException("Cannot create workspace.");
        File temp = File.createTempFile("import-", ".tmp", workspaceDir);
        try {
            Files.copy(source.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (inspect(temp) == null) throw new IOException("Invalid workspace copy.");
            File dest = new File(workspaceDir, UUID.randomUUID() + ".zip");
            Files.move(temp.toPath(), dest.toPath());
            return dest;
        } finally { Files.deleteIfExists(temp.toPath()); }
    }
    public static List<File> list(File workspaceDir) {
        File[] files = workspaceDir.listFiles(f -> f.isFile() && f.getName().endsWith(".zip"));
        if (files == null) return Collections.emptyList();
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        return Arrays.asList(files);
    }
    public static String readDart(File archive, String path) throws IOException {
        if (!path.endsWith(".dart")) throw new IOException("Only Dart source is editable.");
        Report report = inspect(archive);
        if (report == null || !report.dartFiles.contains(path)) throw new IOException("Unknown source.");
        try (ZipFile zip = new ZipFile(archive)) { return readText(zip, zip.getEntry(path)); }
    }
    private static String readText(ZipFile zip, ZipEntry entry) throws IOException {
        if (entry == null || entry.getSize() > MAX_TEXT) throw new IOException("Text file exceeds 1 MB.");
        try (InputStream in = zip.getInputStream(entry); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() + n > MAX_TEXT) throw new IOException("Text file exceeds 1 MB.");
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
    /** Read only the selected package's pubspec, not nested dependencies. */
    public static String readPubspec(File archive) throws IOException {
        Report report = requireReport(archive);
        try (ZipFile zip = new ZipFile(archive)) {
            return readText(zip, zip.getEntry(report.root + "pubspec.yaml"));
        }
    }
    public static void writePubspec(File archive, String text) throws IOException {
        Report report = requireReport(archive);
        if (!FLUTTER.matcher(text).find()) throw new IOException("Keep the Flutter SDK dependency in pubspec.yaml.");
        rewriteText(archive, report.root + "pubspec.yaml", text, false);
    }
    /** Add a new Dart file under lib/, never overwrite an existing file. */
    public static void createDart(File archive, String relativePath, String text) throws IOException {
        Report report = requireReport(archive);
        validateName(relativePath);
        if (!relativePath.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart"))
            throw new IOException("Use a Dart path such as lib/screens/home.dart.");
        rewriteText(archive, report.root + relativePath, text, true);
    }
    /** Generate an independent Material screen, without replacing main.dart or navigation. */
    public static void createMaterialScreen(File archive, String relativePath, String className,
                                             String title, String body, String button) throws IOException {
        createDart(archive, relativePath, materialScreenSource(className, title, body, button));
    }

    public static String materialScreenSource(String className, String title, String body, String button) throws IOException {
        if (className == null || !className.matches("[A-Z][A-Za-z0-9]*") ||
                Arrays.asList("Object", "String", "Widget", "StatelessWidget", "StatefulWidget",
                        "BuildContext", "Scaffold", "AppBar", "Text", "Center", "Padding", "Column",
                        "MainAxisSize", "EdgeInsets", "SizedBox", "FilledButton", "VoidCallback", "Key",
                        "MaterialApp", "Theme", "List", "Map", "Set", "Future", "Never", "Null",
                        "Function", "Record", "Type", "Symbol", "DateTime", "Duration", "Exception",
                        "Error", "Iterable", "Enum", "Runes", "StackTrace", "RegExp", "BigInt", "Uri")
                        .contains(className))
            throw new IOException("Use a unique PascalCase screen class name, such as HomeScreen.");
        StringBuilder dart = new StringBuilder("import 'package:flutter/material.dart';\n\n");
        dart.append("class ").append(className).append(" extends StatelessWidget {\n");
        dart.append("  const ").append(className).append("({super.key");
        boolean hasButton = button != null && !button.trim().isEmpty();
        if (hasButton) dart.append(", this.onPressed");
        dart.append("});\n");
        if (hasButton) dart.append("  final VoidCallback? onPressed;\n");
        dart.append("\n  @override\n  Widget build(BuildContext context) {\n");
        dart.append("    return Scaffold(\n");
        dart.append("      appBar: AppBar(title: Text(").append(dartString(title)).append(")),\n");
        dart.append("      body: Center(\n        child: Padding(\n          padding: const EdgeInsets.all(24),\n");
        dart.append("          child: Column(\n            mainAxisSize: MainAxisSize.min,\n            children: [\n");
        dart.append("              Text(").append(dartString(body)).append("),\n");
        if (hasButton) {
            dart.append("              const SizedBox(height: 16),\n");
            dart.append("              FilledButton(onPressed: onPressed, child: Text(")
                    .append(dartString(button)).append(")),\n");
        }
        dart.append("            ],\n          ),\n        ),\n      ),\n    );\n  }\n}\n");
        return dart.toString();
    }

    /** Escape literals rather than allowing user text to inject Dart interpolation/code. */
    private static String dartString(String value) {
        if (value == null) value = "";
        StringBuilder out = new StringBuilder("'");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '\\': out.append("\\\\"); break;
                case '\'': out.append("\\'"); break;
                case '
    public static void addGitHubBuildWorkflow(File archive) throws IOException {
        Report report = requireReport(archive);
        try (ZipFile zip = new ZipFile(archive)) {
            if (zip.getEntry(report.root + "lib/main.dart") == null ||
                    (zip.getEntry(report.root + "android/app/build.gradle") == null &&
                     zip.getEntry(report.root + "android/app/build.gradle.kts") == null))
                throw new IOException("An Android Flutter app with lib/main.dart and android/app Gradle is required.");
        }
        rewriteText(archive, report.root + ".github/workflows/sketchware-flutter-build.yml",
                GITHUB_BUILD_WORKFLOW, true);
    }
    private static final String GITHUB_BUILD_WORKFLOW = """
            name: Sketchware Flutter debug APK
            on:
              workflow_dispatch:
                inputs:
                  flutter_version:
                    description: Flutter SDK version (leave blank for stable)
                    required: false
                    type: string
                    default: ''
            permissions:
              contents: read
            jobs:
              build:
                runs-on: ubuntu-latest
                timeout-minutes: 30
                steps:
                  - uses: actions/checkout@v4
                    with:
                      persist-credentials: false
                  - uses: actions/setup-java@v4
                    with:
                      distribution: temurin
                      java-version: '17'
                  - uses: subosito/flutter-action@v2
                    with:
                      channel: stable
                      flutter-version: ${{ inputs.flutter_version }}
                  - run: flutter pub get
                  - run: flutter build apk --debug
                  - uses: actions/upload-artifact@v4
                    with:
                      name: flutter-debug-apk
                      path: build/app/outputs/flutter-apk/app-debug.apk
                      if-no-files-found: error
                      retention-days: 7
            """;

    private static Report requireReport(File archive) throws IOException {
        Report report = inspect(archive);
        if (report == null) throw new IOException("Not a Flutter project.");
        return report;
    }
    /** Rewrite in a sibling temporary ZIP; the previous archive stays until replacement. */
    public static void writeDart(File archive, String path, String text) throws IOException {
        Report report = requireReport(archive);
        if (!report.dartFiles.contains(path)) throw new IOException("Unknown Dart source.");
        rewriteText(archive, path, text, false);
    }
    private static synchronized void rewriteText(File archive, String path, String text, boolean create) throws IOException {
        byte[] replacement = text.getBytes(StandardCharsets.UTF_8);
        if (replacement.length > MAX_TEXT) throw new IOException("Text file exceeds 1 MB.");
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry existing = zip.getEntry(path);
            if (create && existing != null) throw new IOException("File already exists: " + path);
            if (!create && (existing == null || existing.isDirectory())) throw new IOException("Unknown source: " + path);
            if (create) {
                // Reject parent file conflicts before writing an unusable archive.
                for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
                    ZipEntry parent = zip.getEntry(path.substring(0, slash));
                    if (parent != null && !parent.isDirectory()) throw new IOException("Parent is a file.");
                }
                if (zip.getEntry(path + "/") != null) throw new IOException("Path is a directory.");
                Enumeration<? extends ZipEntry> existingEntries = zip.entries();
                while (existingEntries.hasMoreElements())
                    if (existingEntries.nextElement().getName().startsWith(path + "/"))
                        throw new IOException("Path is a directory.");
            }
        }
        File temp = File.createTempFile("edit-", ".tmp", archive.getParentFile());
        try {
            long total = 0;
            try (ZipFile zip = new ZipFile(archive);
                 ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                byte[] buffer = new byte[16384];
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    ZipEntry copy = new ZipEntry(e.getName());
                    if (e.getTime() >= 0) copy.setTime(e.getTime());
                    out.putNextEntry(copy);
                    if (e.getName().equals(path)) {
                        total += replacement.length;
                        if (total > MAX_BYTES) throw new IOException("Workspace too large.");
                        out.write(replacement);
                    } else if (!e.isDirectory()) {
                        try (InputStream in = zip.getInputStream(e)) {
                            int n;
                            while ((n = in.read(buffer)) != -1) {
                                total += n;
                                if (total > MAX_BYTES) throw new IOException("Workspace too large.");
                                out.write(buffer, 0, n);
                            }
                        }
                    }
                    out.closeEntry();
                }
                if (create) {
                    if (total > MAX_BYTES - replacement.length) throw new IOException("Workspace too large.");
                    out.putNextEntry(new ZipEntry(path));
                    out.write(replacement);
                    out.closeEntry();
                }
            }
            if (inspect(temp) == null) throw new IOException("Edited workspace invalid.");
            // Same directory; fail rather than risk a non-atomic replacement.
            Files.move(temp.toPath(), archive.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp.toPath()); }
    }
}
: out.append("\\$"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (ch < 32 || ch == 127 || ch == 0x2028 || ch == 0x2029)
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    else out.append(ch);
            }
        }
        return out.append("'").toString();
    }

    /** Add an opt-in GitHub Actions build template; never overwrite an existing workflow. */
    public static void addGitHubBuildWorkflow(File archive) throws IOException {
        Report report = requireReport(archive);
        try (ZipFile zip = new ZipFile(archive)) {
            if (zip.getEntry(report.root + "lib/main.dart") == null ||
                    (zip.getEntry(report.root + "android/app/build.gradle") == null &&
                     zip.getEntry(report.root + "android/app/build.gradle.kts") == null))
                throw new IOException("An Android Flutter app with lib/main.dart and android/app Gradle is required.");
        }
        rewriteText(archive, report.root + ".github/workflows/sketchware-flutter-build.yml",
                GITHUB_BUILD_WORKFLOW, true);
    }
    private static final String GITHUB_BUILD_WORKFLOW = """
            name: Sketchware Flutter debug APK
            on:
              workflow_dispatch:
                inputs:
                  flutter_version:
                    description: Flutter SDK version (leave blank for stable)
                    required: false
                    type: string
                    default: ''
            permissions:
              contents: read
            jobs:
              build:
                runs-on: ubuntu-latest
                timeout-minutes: 30
                steps:
                  - uses: actions/checkout@v4
                    with:
                      persist-credentials: false
                  - uses: actions/setup-java@v4
                    with:
                      distribution: temurin
                      java-version: '17'
                  - uses: subosito/flutter-action@v2
                    with:
                      channel: stable
                      flutter-version: ${{ inputs.flutter_version }}
                  - run: flutter pub get
                  - run: flutter build apk --debug
                  - uses: actions/upload-artifact@v4
                    with:
                      name: flutter-debug-apk
                      path: build/app/outputs/flutter-apk/app-debug.apk
                      if-no-files-found: error
                      retention-days: 7
            """;

    private static Report requireReport(File archive) throws IOException {
        Report report = inspect(archive);
        if (report == null) throw new IOException("Not a Flutter project.");
        return report;
    }
    /** Rewrite in a sibling temporary ZIP; the previous archive stays until replacement. */
    public static void writeDart(File archive, String path, String text) throws IOException {
        Report report = requireReport(archive);
        if (!report.dartFiles.contains(path)) throw new IOException("Unknown Dart source.");
        rewriteText(archive, path, text, false);
    }
    private static synchronized void rewriteText(File archive, String path, String text, boolean create) throws IOException {
        byte[] replacement = text.getBytes(StandardCharsets.UTF_8);
        if (replacement.length > MAX_TEXT) throw new IOException("Text file exceeds 1 MB.");
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry existing = zip.getEntry(path);
            if (create && existing != null) throw new IOException("File already exists: " + path);
            if (!create && (existing == null || existing.isDirectory())) throw new IOException("Unknown source: " + path);
            if (create) {
                // Reject parent file conflicts before writing an unusable archive.
                for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
                    ZipEntry parent = zip.getEntry(path.substring(0, slash));
                    if (parent != null && !parent.isDirectory()) throw new IOException("Parent is a file.");
                }
                if (zip.getEntry(path + "/") != null) throw new IOException("Path is a directory.");
                Enumeration<? extends ZipEntry> existingEntries = zip.entries();
                while (existingEntries.hasMoreElements())
                    if (existingEntries.nextElement().getName().startsWith(path + "/"))
                        throw new IOException("Path is a directory.");
            }
        }
        File temp = File.createTempFile("edit-", ".tmp", archive.getParentFile());
        try {
            long total = 0;
            try (ZipFile zip = new ZipFile(archive);
                 ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                byte[] buffer = new byte[16384];
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    ZipEntry copy = new ZipEntry(e.getName());
                    if (e.getTime() >= 0) copy.setTime(e.getTime());
                    out.putNextEntry(copy);
                    if (e.getName().equals(path)) {
                        total += replacement.length;
                        if (total > MAX_BYTES) throw new IOException("Workspace too large.");
                        out.write(replacement);
                    } else if (!e.isDirectory()) {
                        try (InputStream in = zip.getInputStream(e)) {
                            int n;
                            while ((n = in.read(buffer)) != -1) {
                                total += n;
                                if (total > MAX_BYTES) throw new IOException("Workspace too large.");
                                out.write(buffer, 0, n);
                            }
                        }
                    }
                    out.closeEntry();
                }
                if (create) {
                    if (total > MAX_BYTES - replacement.length) throw new IOException("Workspace too large.");
                    out.putNextEntry(new ZipEntry(path));
                    out.write(replacement);
                    out.closeEntry();
                }
            }
            if (inspect(temp) == null) throw new IOException("Edited workspace invalid.");
            // Same directory; fail rather than risk a non-atomic replacement.
            Files.move(temp.toPath(), archive.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp.toPath()); }
    }
}
