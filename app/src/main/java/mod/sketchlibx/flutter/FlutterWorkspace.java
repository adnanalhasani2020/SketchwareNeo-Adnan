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

    public enum WidgetKind { TEXT, BUTTON, INPUT, DIVIDER, SPACER, CARD, ROW_START, COLUMN_START, GROUP_END, ICON, SWITCH, CHECKBOX }
    public enum ElementAlignment { STRETCH, START, CENTER, END }
    public enum ButtonAction { CALLBACK, MESSAGE, RESET, NAVIGATE }
    public static final class ScreenElement {
        public final WidgetKind kind;
        public final String label, color;
        public final int fontSize;
        public final ElementAlignment alignment;
        public final ButtonAction action;
        public final String actionArgument;
        public ScreenElement(WidgetKind kind, String label) {
            this(kind, label, "", 0, ElementAlignment.STRETCH);
        }
        public ScreenElement(WidgetKind kind, String label, String color, int fontSize, ElementAlignment alignment) {
            this(kind, label, color, fontSize, alignment, ButtonAction.CALLBACK, "");
        }
        public ScreenElement(WidgetKind kind, String label, String color, int fontSize, ElementAlignment alignment,
                             ButtonAction action, String actionArgument) {
            this.action = Objects.requireNonNull(action);
            this.actionArgument = actionArgument == null ? "" : actionArgument;
            this.kind = Objects.requireNonNull(kind);
            this.label = label == null ? "" : label;
            this.color = color == null ? "" : color.trim().toUpperCase(Locale.ROOT);
            this.fontSize = fontSize;
            this.alignment = Objects.requireNonNull(alignment);
        }
        public boolean hasAction() { return action != ButtonAction.CALLBACK || !actionArgument.isEmpty(); }
        public boolean isStyled() {
            return !color.isEmpty() || fontSize != 0 || alignment != ElementAlignment.STRETCH;
        }
    }

    public static final class ScreenDesign {
        public final String className, title, background;
        public final int padding, spacing;
        public final boolean interactive;
        public final List<ScreenElement> elements;
        public ScreenDesign(String className, String title, String background, int padding, int spacing,
                            List<ScreenElement> elements) {
            this(className, title, background, padding, spacing, elements, false);
        }
        public ScreenDesign(String className, String title, String background, int padding, int spacing,
                            List<ScreenElement> elements, boolean interactive) {
            this.interactive = interactive;
            this.className = className;
            this.title = title == null ? "" : title;
            this.background = background == null ? "" : background.trim().toUpperCase(Locale.ROOT);
            this.padding = padding;
            this.spacing = spacing;
            this.elements = Collections.unmodifiableList(new ArrayList<>(elements));
        }
    }

    private static final String DESIGN_HEADER = "// sketchware-flutter-design-v1: ";
    private static final String DESIGN_HEADER_V2 = "// sketchware-flutter-design-v2: ";
    private static final String DESIGN_HEADER_V3 = "// sketchware-flutter-design-v3: ";
    private static final String DESIGN_HEADER_V4 = "// sketchware-flutter-design-v4: ";
    private static final String DESIGN_HEADER_V5 = "// sketchware-flutter-design-v5: ";
    public static String designSource(ScreenDesign design) throws IOException {
        if (design.padding < 0 || design.padding > 64 || design.spacing < 0 || design.spacing > 64)
            throw new IOException("Padding and spacing must be 0–64.");
        if (!design.background.isEmpty() && !design.background.matches("#[0-9A-F]{6}"))
            throw new IOException("Use a background color such as #FFFFFF, or leave blank.");
        if (design.title.length() > 8192) throw new IOException("Title is too long.");
        if (Arrays.asList("Color", "Colors").contains(design.className)) throw new IOException("Choose a different screen class name.");
        String source = composeScreenSource(design.className, design.title, design.elements, design.padding, design.spacing, design.background, design.interactive);
        boolean nested = design.elements.stream().anyMatch(e -> e.kind.ordinal() >= WidgetKind.ROW_START.ordinal());
        boolean actions = design.elements.stream().anyMatch(ScreenElement::hasAction);
        boolean styled = design.interactive || nested || design.elements.stream().anyMatch(ScreenElement::isStyled);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF(design.className);
            out.writeUTF(design.title);
            out.writeUTF(design.background);
            out.writeInt(design.padding);
            out.writeInt(design.spacing);
            out.writeInt(design.elements.size());
            for (ScreenElement e : design.elements) {
                out.writeUTF(e.kind.name());
                out.writeUTF(e.label);
                if (styled) {
                    out.writeUTF(e.color);
                    out.writeInt(e.fontSize);
                    out.writeUTF(e.alignment.name());
                }
                if (actions) {
                    out.writeUTF(e.action.name());
                    out.writeUTF(e.actionArgument);
                }
            }
        }
        return (actions ? DESIGN_HEADER_V5 : design.interactive ? DESIGN_HEADER_V4 : nested ? DESIGN_HEADER_V3 : styled ? DESIGN_HEADER_V2 : DESIGN_HEADER) + Base64.getEncoder().encodeToString(buffer.toByteArray()) + "\n" + source;
    }
    /** Only regenerate unchanged files produced by this version of the designer. */
    public static ScreenDesign parseDesign(String source) throws IOException {
        boolean actions = source.startsWith(DESIGN_HEADER_V5);
        boolean interactive = actions || source.startsWith(DESIGN_HEADER_V4);
        boolean nested = source.startsWith(DESIGN_HEADER_V3);
        boolean styled = interactive || nested || source.startsWith(DESIGN_HEADER_V2);
        String header = actions ? DESIGN_HEADER_V5 : interactive ? DESIGN_HEADER_V4 : nested ? DESIGN_HEADER_V3 : styled ? DESIGN_HEADER_V2 : DESIGN_HEADER;
        if (!source.startsWith(header)) throw new IOException("This Dart file has no editable Sketchware design.");
        if (source.length() > MAX_TEXT) throw new IOException("Design file too large.");
        int newline = source.indexOf('\n');
        if (newline < 0) throw new IOException("Invalid design header.");
        ScreenDesign design;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(
                Base64.getDecoder().decode(source.substring(header.length(), newline))))) {
            String name = in.readUTF(), title = in.readUTF(), background = in.readUTF();
            int padding = in.readInt(), spacing = in.readInt(), count = in.readInt();
            if (count < 1 || count > 100) throw new IOException("Invalid widget count.");
            List<ScreenElement> elements = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                WidgetKind kind = WidgetKind.valueOf(in.readUTF());
                String label = in.readUTF();
                if (styled) {
                    String color = in.readUTF();
                    int size = in.readInt();
                    ElementAlignment align = ElementAlignment.valueOf(in.readUTF());
                    elements.add(actions ? new ScreenElement(kind, label, color, size, align,
                            ButtonAction.valueOf(in.readUTF()), in.readUTF()) : new ScreenElement(kind, label, color, size, align));
                } else elements.add(new ScreenElement(kind, label));
            }
            if (in.read() != -1) throw new IOException("Unexpected design data.");
            design = new ScreenDesign(name, title, background, padding, spacing, elements, interactive);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid design metadata.", e);
        }
        if (!designSource(design).equals(source))
            throw new IOException("Dart code has been modified outside the designer. Open it as source to avoid losing edits.");
        return design;
    }
    public static ScreenDesign readDesign(File archive, String path) throws IOException {
        return parseDesign(readDart(archive, path));
    }
    public static synchronized void saveDesign(File archive, String path, ScreenDesign original, ScreenDesign changed) throws IOException {
        if (!readDart(archive, path).equals(designSource(original)))
            throw new IOException("The file changed since opening. Reopen it before saving.");
        writeDart(archive, path, designSource(changed));
    }
    public static void createDesign(File archive, String path, ScreenDesign design) throws IOException {
        createDart(archive, path, designSource(design));
    }

    /** Find unchanged composer-generated screens in lib/ only. */
    public static Map<String, ScreenDesign> findRouteScreens(File archive) throws IOException {
        Report report = requireReport(archive);
        Map<String, ScreenDesign> screens = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(archive)) {
            for (String path : report.dartFiles) {
                if (!path.startsWith(report.root + "lib/")) continue;
                ZipEntry entry = zip.getEntry(path);
                if (entry == null || entry.getSize() > MAX_TEXT) continue;
                // Probe the header before reading the entire source.
                try (InputStream in = zip.getInputStream(entry)) {
                    byte[] prefix = new byte[32];
                    int offset = 0;
                    while (offset < prefix.length) {
                        int n = in.read(prefix, offset, prefix.length - offset);
                        if (n < 0) break;
                        offset += n;
                    }
                    if (!new String(prefix, 0, offset, StandardCharsets.UTF_8)
                            .startsWith("// sketchware-flutter-design-")) continue;
                }
                try {
                    ScreenDesign design = parseDesign(readText(zip, entry));
                    screens.put(path.substring(report.root.length()), design);
                } catch (IOException ignored) {
                    // Modified or unsupported generated code remains source-only.
                }
            }
        }
        return Collections.unmodifiableMap(screens);
    }

    /** Generate a separate executable entry point; do not replace the original main.dart. */
    public static synchronized void createRouteEntry(File archive, String relativePath,
                    Map<String, String> routes, String homeRoute) throws IOException {
        if (relativePath == null || !relativePath.matches("lib/[a-z][a-z0-9_]*\\.dart")
                || relativePath.equals("lib/main.dart"))
            throw new IOException("Choose a new entry file directly under lib/, not main.dart.");
        createDart(archive, relativePath, routeEntrySource(findRouteScreens(archive), routes, homeRoute));
    }

    /** Shared route generator for archive and persistent Git projects. */
    public static String routeEntrySource(Map<String, ScreenDesign> available,
                    Map<String, String> routes, String homeRoute) throws IOException {
        if (available == null) throw new IOException("No available screens.");
        if (routes == null || routes.isEmpty() || routes.size() > 100 || !routes.containsKey(homeRoute))
            throw new IOException("Select 1–100 screens and a home route.");
        Set<String> usedFiles = new HashSet<>();
        for (Map.Entry<String, String> entry : routes.entrySet()) {
            String route = entry.getKey(), file = entry.getValue();
            if (route == null || !route.matches("/[A-Za-z0-9_-]{1,127}"))
                throw new IOException("Use a simple route such as /settings (slash, letters, numbers, _ or -).");
            if (file == null || !file.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart")
                    || !available.containsKey(file) || available.get(file) == null || !usedFiles.add(file))
                throw new IOException("Select an unchanged generated screen once per route.");
            designSource(available.get(file));
            for (ScreenElement e : available.get(file).elements)
                if (e.action == ButtonAction.NAVIGATE && !"/".equals(e.actionArgument)
                        && !routes.containsKey(e.actionArgument))
                    throw new IOException("Unregistered route " + e.actionArgument + " in " + file);
        }
        StringBuilder dart = new StringBuilder("import 'package:flutter/material.dart';\n");
        Map<String, String> aliases = new LinkedHashMap<>();
        int i = 0;
        for (String file : routes.values()) {
            String alias = "screen" + i++;
            aliases.put(file, alias);
            dart.append("import ").append(dartString(file.substring("lib/".length())))
                .append(" as ").append(alias).append(";\n");
        }
        dart.append("\nvoid main() => runApp(const SketchwareGeneratedApp());\n\n");
        dart.append("class SketchwareGeneratedApp extends StatelessWidget {\n")
            .append("  const SketchwareGeneratedApp({super.key});\n")
            .append("  @override\n  Widget build(BuildContext context) {\n")
            .append("    return MaterialApp(\n      initialRoute: '/',\n      routes: {\n");
        String homeFile = routes.get(homeRoute);
        dart.append("        '/': (context) => ").append(aliases.get(homeFile)).append(".")
            .append(available.get(homeFile).className).append("(),\n");
        for (Map.Entry<String, String> entry : routes.entrySet()) {
            String file = entry.getValue();
            dart.append("        ").append(dartString(entry.getKey())).append(": (context) => ")
                .append(aliases.get(file)).append(".").append(available.get(file).className).append("(),\n");
        }
        dart.append("      },\n    );\n  }\n}\n");
        return dart.toString();
    }

    /** Generate an ordered, scrollable screen. Button actions are supplied by the caller. */
    public static String composeScreenSource(String className, String title, List<ScreenElement> elements) throws IOException {
        return composeScreenSource(className, title, elements, 16, 12, "", false);
    }
    private static String composeScreenSource(String className, String title, List<ScreenElement> elements,
                                              int padding, int spacing, String background, boolean interactive) throws IOException {
        materialScreenSource(className, title, "", ""); // reuse identifier validation
        if (Arrays.asList("TextField", "InputDecoration", "Divider", "Card", "ListView",
                "CrossAxisAlignment", "SafeArea", "OutlineInputBorder").contains(className))
            throw new IOException("Choose a different screen class name.");
        if (elements == null || elements.isEmpty() || elements.size() > 100)
            throw new IOException("Add between 1 and 100 widgets.");
        boolean actions = elements.stream().anyMatch(ScreenElement::hasAction);
        boolean reset = elements.stream().anyMatch(e -> e.action == ButtonAction.RESET);
        if (actions && !interactive) throw new IOException("Enable interactive form mode to use button actions.");
        for (ScreenElement e : elements) validateAction(e);
        if (actions && Arrays.asList("Navigator", "SnackBar", "ScaffoldMessenger", "TextFormField", "ValueKey").contains(className))
            throw new IOException("Choose a different screen class name.");
        boolean structured = elements.stream().anyMatch(e -> e.kind.ordinal() >= WidgetKind.ROW_START.ordinal());
        if (structured) validateStructure(elements);
        boolean hasStyles = elements.stream().anyMatch(ScreenElement::isStyled);
        if (hasStyles && Arrays.asList("Align", "AlignmentDirectional", "TextStyle", "Color").contains(className))
            throw new IOException("Choose a different screen class name.");
        if (structured && Arrays.asList("Row", "Column", "Expanded", "Icon", "Icons", "SwitchListTile",
                "CheckboxListTile", "MainAxisAlignment").contains(className))
            throw new IOException("Choose a different screen class name.");
        if (interactive && Arrays.asList("State", "TextFormField", "Map", "ValueKey", "TextEditingController",
                "SnackBar", "ScaffoldMessenger").contains(className))
            throw new IOException("Choose a different screen class name.");
        StringBuilder dart = new StringBuilder("import 'package:flutter/material.dart';\n\n");
        dart.append("class ").append(className).append(interactive ? " extends StatefulWidget {\n" : " extends StatelessWidget {\n");
        boolean buttons = elements.stream().anyMatch(e -> e.kind == WidgetKind.BUTTON);
        dart.append("  const ").append(className).append("({super.key");
        if (buttons) dart.append(", this.onAction");
        if (interactive && buttons) dart.append(", this.onSubmit");
        dart.append("});\n");
        if (buttons) dart.append("  final void Function(int index)? onAction;\n");
        if (interactive) {
            if (buttons) dart.append("  final void Function(int index, Map<int, String> inputs, Map<int, bool> toggles)? onSubmit;\n");
            dart.append("\n  @override\n  State<").append(className).append("> createState() => _").append(className).append("State();\n}\n\n");
            dart.append("class _").append(className).append("State extends State<").append(className).append("> {\n");
            dart.append("  final Map<int, String> _inputs = {");
            for (int i = 0; i < elements.size(); i++) if (elements.get(i).kind == WidgetKind.INPUT)
                dart.append(i).append(": '', ");
            dart.append("};\n  final Map<int, bool> _toggles = {");
            for (int i = 0; i < elements.size(); i++)
                if (elements.get(i).kind == WidgetKind.SWITCH || elements.get(i).kind == WidgetKind.CHECKBOX)
                    dart.append(i).append(": false, ");
            dart.append("};\n");
            if (reset) dart.append("  int _formRevision = 0;\n");
            if (buttons) {
                dart.append("\n  void _handleAction(int index) {\n");
                if (actions) {
                    dart.append("    switch (index) {\n");
                    for (int i = 0; i < elements.size(); i++) {
                        ScreenElement e = elements.get(i);
                        if (e.action == ButtonAction.CALLBACK) continue;
                        dart.append("      case ").append(i).append(":\n");
                        switch (e.action) {
                            case MESSAGE:
                                dart.append("        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(")
                                    .append(dartString(e.actionArgument)).append(")));\n");
                                break;
                            case RESET:
                                dart.append("        setState(() {\n          _inputs.updateAll((key, value) => '');\n")
                                    .append("          _toggles.updateAll((key, value) => false);\n")
                                    .append("          _formRevision++;\n        });\n");
                                break;
                            case NAVIGATE:
                                dart.append("        Navigator.of(context).pushNamed(")
                                    .append(dartString(e.actionArgument)).append(");\n");
                                break;
                            default: break;
                        }
                        dart.append("        return;\n");
                    }
                    dart.append("    }\n");
                }
                dart.append("    widget.onAction?.call(index);\n");
                dart.append("    widget.onSubmit?.call(index, Map<int, String>.unmodifiable(_inputs), Map<int, bool>.unmodifiable(_toggles));\n");
                dart.append("  }\n");
            }
        }
        dart.append("\n  @override\n  Widget build(BuildContext context) {\n");
        dart.append("    return Scaffold(\n      appBar: AppBar(title: Text(").append(dartString(title)).append(")),\n");
        if (!background.isEmpty()) dart.append("      backgroundColor: const Color(0xFF").append(background.substring(1)).append("),\n");
        dart.append("      body: SafeArea(\n        child: ListView(\n          padding: const EdgeInsets.all(")
                .append(padding).append("),\n          children: [\n");
        Deque<WidgetKind> groups = new ArrayDeque<>();
        for (int i = 0; i < elements.size(); i++) {
            ScreenElement e = elements.get(i);
            if (e.label.length() > 8192) throw new IOException("Widget text is too long.");
            validateElementStyle(e);
            if (e.kind == WidgetKind.ROW_START || e.kind == WidgetKind.COLUMN_START) {
                if (!groups.isEmpty() && groups.peek() == WidgetKind.ROW_START) dart.append("Expanded(child: ");
                dart.append(e.kind == WidgetKind.ROW_START ? "Row(" : "Column(crossAxisAlignment: CrossAxisAlignment.stretch, ");
                dart.append("children: [\n");
                groups.push(e.kind);
                continue;
            }
            if (e.kind == WidgetKind.GROUP_END) {
                groups.pop();
                dart.append("])");
                if (!groups.isEmpty() && groups.peek() == WidgetKind.ROW_START) dart.append(")");
                dart.append(",\n");
                if (groups.isEmpty() || groups.peek() != WidgetKind.ROW_START)
                    dart.append("const SizedBox(height: ").append(spacing).append("),\n");
                continue;
            }
            boolean inRow = !groups.isEmpty() && groups.peek() == WidgetKind.ROW_START;
            dart.append("            ");
            if (inRow) dart.append("Expanded(child: ");
            if (e.alignment != ElementAlignment.STRETCH)
                dart.append("Align(alignment: AlignmentDirectional.")
                    .append(e.alignment == ElementAlignment.START ? "centerStart" :
                            e.alignment == ElementAlignment.END ? "centerEnd" : "center")
                    .append(", child: ");
            String style = elementTextStyle(e);
            switch (e.kind) {
                case TEXT:
                    dart.append("Text(").append(dartString(e.label)).append(style).append(")");
                    break;
                case BUTTON:
                    if (interactive) {
                        dart.append("FilledButton(onPressed: ");
                        if (e.action == ButtonAction.CALLBACK)
                            dart.append("widget.onAction == null && widget.onSubmit == null ? null : ");
                        dart.append("() => _handleAction(").append(i).append("), child: Text(");
                    }
                    else dart.append("FilledButton(onPressed: onAction == null ? null : () => onAction!(")
                        .append(i).append("), child: Text(");
                    dart.append(dartString(e.label)).append(style).append("))");
                    break;
                case INPUT:
                    if (interactive) {
                        dart.append("TextFormField(key: ");
                        if (reset) dart.append("ValueKey(_formRevision * 1000 + ").append(i).append(")");
                        else dart.append("const ValueKey(").append(i).append(")");
                        dart.append(", initialValue: _inputs[").append(i).append("], onChanged: (value) => _inputs[")
                            .append(i).append("] = value, ");
                    }
                    else dart.append("TextField(");
                    if (!style.isEmpty()) dart.append(style.substring(2)).append(", ");
                    dart.append("decoration: InputDecoration(labelText: ")
                        .append(dartString(e.label)).append(", border: OutlineInputBorder()))");
                    break;
                case DIVIDER:
                    dart.append("const Divider(");
                    if (!e.color.isEmpty()) dart.append("color: Color(0xFF").append(e.color.substring(1)).append(")");
                    dart.append(")");
                    break;
                case SPACER: dart.append("const SizedBox(height: 24)"); break;
                case CARD:
                    dart.append("Card(child: Padding(padding: const EdgeInsets.all(16), child: Text(")
                        .append(dartString(e.label)).append(style).append(")))");
                    break;
                case ICON:
                    dart.append("Icon(Icons.").append(e.label);
                    if (!e.color.isEmpty()) dart.append(", color: Color(0xFF").append(e.color.substring(1)).append(")");
                    if (e.fontSize != 0) dart.append(", size: ").append(e.fontSize);
                    dart.append(")");
                    break;
                case SWITCH:
                    dart.append("SwitchListTile(title: Text(").append(dartString(e.label)).append(style);
                    if (interactive) dart.append("), value: _toggles[").append(i)
                        .append("] ?? false, onChanged: (value) => setState(() { _toggles[").append(i).append("] = value; }))");
                    else dart.append("), value: false, onChanged: null)");
                    break;
                case CHECKBOX:
                    dart.append("CheckboxListTile(title: Text(").append(dartString(e.label)).append(style);
                    if (interactive) dart.append("), value: _toggles[").append(i)
                        .append("] ?? false, onChanged: (value) => setState(() { _toggles[").append(i).append("] = value ?? false; }))");
                    else dart.append("), value: false, onChanged: null)");
                    break;
                default: throw new IOException("Unexpected group marker.");
            }
            if (e.alignment != ElementAlignment.STRETCH) dart.append(")");
            if (inRow) dart.append(")");
            dart.append(",\n");
            if (!inRow) dart.append("            const SizedBox(height: ").append(spacing).append("),\n");
        }
        dart.append("          ],\n        ),\n      ),\n    );\n  }\n}\n");
        return dart.toString();
    }

    private static void validateStructure(List<ScreenElement> elements) throws IOException {
        Deque<Integer> counts = new ArrayDeque<>();
        for (ScreenElement e : elements) {
            if (e.kind == WidgetKind.ROW_START || e.kind == WidgetKind.COLUMN_START) {
                if (counts.size() >= 8) throw new IOException("Maximum group depth is 8.");
                if (!counts.isEmpty()) counts.push(counts.pop() + 1);
                counts.push(0);
            } else if (e.kind == WidgetKind.GROUP_END) {
                if (counts.isEmpty() || counts.pop() == 0) throw new IOException("Group must have a matching start and at least one child.");
            } else if (!counts.isEmpty()) counts.push(counts.pop() + 1);
        }
        if (!counts.isEmpty()) throw new IOException("Close every Row or Column with End group.");
    }
    private static void validateAction(ScreenElement e) throws IOException {
        if (e.hasAction() && e.kind != WidgetKind.BUTTON)
            throw new IOException("Only buttons can have actions.");
        if (e.actionArgument.length() > 4096) throw new IOException("Action argument is too long.");
        switch (e.action) {
            case MESSAGE:
                if (e.actionArgument.trim().isEmpty()) throw new IOException("Enter a message.");
                break;
            case NAVIGATE:
                if (!e.actionArgument.matches("/[A-Za-z0-9_/-]{0,127}"))
                    throw new IOException("Enter a named route such as /settings.");
                break;
            default:
                if (!e.actionArgument.isEmpty()) throw new IOException("This action does not accept an argument.");
        }
    }
    private static void validateElementStyle(ScreenElement e) throws IOException {
        if (e.kind == WidgetKind.ROW_START || e.kind == WidgetKind.COLUMN_START || e.kind == WidgetKind.GROUP_END) {
            if (e.isStyled() || !e.label.isEmpty()) throw new IOException("Group markers do not have text or styling.");
        }
        if (e.kind == WidgetKind.ICON && !Arrays.asList("home", "person", "settings", "search", "add", "check",
                "favorite", "shopping_cart", "phone", "email", "info", "star", "menu", "close").contains(e.label))
            throw new IOException("Choose a supported Material icon.");
        if ((e.kind == WidgetKind.SWITCH || e.kind == WidgetKind.CHECKBOX) && e.alignment != ElementAlignment.STRETCH)
            throw new IOException("Switch and checkbox tiles use full width.");
        if (!e.color.isEmpty() && !e.color.matches("#[0-9A-F]{6}"))
            throw new IOException("Widget color must be #RRGGBB or blank.");
        if (e.fontSize != 0 && (e.fontSize < 8 || e.fontSize > 96))
            throw new IOException("Font size must be 8–96 or 0 for theme default.");
        if ((e.kind == WidgetKind.DIVIDER || e.kind == WidgetKind.SPACER) && e.fontSize != 0)
            throw new IOException("Divider and spacer do not have a font size.");
        if (e.kind == WidgetKind.SPACER && !e.color.isEmpty())
            throw new IOException("Spacer does not have a color.");
        if ((e.kind == WidgetKind.INPUT || e.kind == WidgetKind.DIVIDER || e.kind == WidgetKind.SPACER)
                && e.alignment != ElementAlignment.STRETCH)
            throw new IOException("Text fields, dividers and spacers use full width.");
    }
    private static String elementTextStyle(ScreenElement e) {
        if (e.kind == WidgetKind.DIVIDER || e.kind == WidgetKind.SPACER ||
                (e.color.isEmpty() && e.fontSize == 0)) return "";
        StringBuilder style = new StringBuilder(", style: const TextStyle(");
        if (!e.color.isEmpty()) style.append("color: Color(0xFF").append(e.color.substring(1)).append("), ");
        if (e.fontSize != 0) style.append("fontSize: ").append(e.fontSize).append(", ");
        return style.append(")").toString();
    }

    public static void createComposedScreen(File archive, String path, String className,
                                            String title, List<ScreenElement> elements) throws IOException {
        createDesign(archive, path, new ScreenDesign(className, title, "", 16, 12, elements));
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
                case 36: out.append("\\$"); break;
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
    public static String githubBuildWorkflowSource() { return GITHUB_BUILD_WORKFLOW; }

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
                  entry_point:
                    description: Dart entry point under lib/
                    required: true
                    type: string
                    default: lib/main.dart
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
                  - name: Build selected Dart entry
                    env:
                      ENTRY_POINT: ${{ inputs.entry_point }}
                    run: |
                      if [[ ! "$ENTRY_POINT" =~ ^lib/([a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*[.]dart$ ]] || [[ ! -f "$ENTRY_POINT" ]]; then
                        echo "Invalid or missing Dart entry point" >&2
                        exit 1
                      fi
                      flutter build apk --debug --target "$ENTRY_POINT"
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
