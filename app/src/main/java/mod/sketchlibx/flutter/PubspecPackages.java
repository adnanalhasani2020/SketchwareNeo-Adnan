package mod.sketchlibx.flutter;

import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Conservative, line-preserving editor for conventional pubspec dependency mappings.
 * Complex YAML is intentionally left to the source editor. No dependency resolution here.
 */
public final class PubspecPackages {
    private PubspecPackages() {}
    private static final String NAME = "[a-z][a-z0-9_]{0,63}";
    private static final String VERSION = "[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?";
    private static final Pattern CONSTRAINT = Pattern.compile("(?:any|\\^?" + VERSION + "|(?:>=|<=|>|<)" + VERSION +
            "(?: (?:>=|<=|>|<)" + VERSION + ")?)");
    private static final Pattern TOP = Pattern.compile("^([a-zA-Z_][a-zA-Z0-9_-]*):(?:[ \\t]*(.*))?$");
    private static final Pattern ENTRY = Pattern.compile("^  (" + NAME + "):[ ]*(.*)$");
    private static final Set<String> SECTIONS = new HashSet<>(Arrays.asList("dependencies", "dev_dependencies", "dependency_overrides"));
    public static final class Package {
        public final String name, section, constraint;
        public final boolean editable;
        private final int line;
        private Package(String name, String section, String constraint, boolean editable, int line) {
            this.name = name; this.section = section; this.constraint = constraint; this.editable = editable; this.line = line;
        }
    }
    private static final class Document {
        final String newline;
        final List<String> lines;
        final Map<String,Integer> headers = new LinkedHashMap<>();
        final List<Package> packages = new ArrayList<>();
        Document(String source) throws IOException {
            newline = source.contains("\r\n") ? "\r\n" : "\n";
            String normalized = source.replace("\r\n", "\n");
            if (normalized.indexOf('\r') >= 0 || (newline.equals("\r\n") && !source.equals(normalized.replace("\n", "\r\n"))))
                throw new IOException("Mixed line endings; edit pubspec source directly.");
            lines = new ArrayList<>(Arrays.asList(normalized.split("\n", -1)));
            Set<String> rootKeys = new HashSet<>();
            String section = "";
            Package previous = null;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.trim().isEmpty() || line.trim().startsWith("#")) continue;
                if (!line.startsWith(" ")) {
                    Matcher top = TOP.matcher(line);
                    if (!top.matches() || !rootKeys.add(top.group(1)))
                        throw new IOException("Unsupported or duplicate YAML root key; use the source editor.");
                    section = SECTIONS.contains(top.group(1)) ? top.group(1) : "";
                    previous = null;
                    if (!section.isEmpty()) {
                        String tail = top.group(2) == null ? "" : top.group(2).trim();
                        if (!tail.isEmpty() && !tail.startsWith("#"))
                            throw new IOException("Dependency section must be a conventional block mapping.");
                        headers.put(section, i);
                    }
                } else if (!section.isEmpty()) {
                    if (line.indexOf('\t') >= 0) throw new IOException("Tabs in dependency mapping; use source editor.");
                    Matcher entry = ENTRY.matcher(line);
                    if (entry.matches()) {
                        String name = entry.group(1);
                        for (Package p : packages) if (p.name.equals(name) && p.section.equals(section))
                            throw new IOException("Duplicate dependency: " + name);
                        String raw = entry.group(2).trim();
                        String value = raw.split(" +#", 2)[0].trim();
                        if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'")) ||
                                (value.startsWith("\"") && value.endsWith("\""))))
                            value = value.substring(1, value.length() - 1);
                        boolean simple = CONSTRAINT.matcher(value).matches() && !name.equals("flutter")
                                && !name.equals("flutter_test") && !section.equals("dependency_overrides");
                        previous = new Package(name, section, simple ? value : raw.isEmpty() ? "(mapping)" : raw, simple, i);
                        packages.add(previous);
                    } else if (line.startsWith("    ") && previous != null && !previous.editable) {
                        // Existing SDK/path/git mappings remain untouched.
                    } else throw new IOException("Unsupported dependency layout; use the source editor.");
                }
            }
        }
        String render() { return String.join(newline, lines); }
    }
    public static List<Package> list(String source) throws IOException {
        return Collections.unmodifiableList(new Document(source).packages);
    }
    public static String put(String source, String section, String name, String constraint) throws IOException {
        if (!"dependencies".equals(section) && !"dev_dependencies".equals(section))
            throw new IOException("Choose dependencies or dev_dependencies.");
        if (name == null || !name.matches(NAME) || "flutter".equals(name) || "flutter_test".equals(name))
            throw new IOException("Enter a valid hosted package name, not an SDK dependency.");
        if (constraint == null || constraint.length() > 128 || !CONSTRAINT.matcher(constraint).matches())
            throw new IOException("Use a version such as ^1.2.3, 1.2.3, >=1.0.0 <2.0.0 or any.");
        Document doc = new Document(source);
        String value = "'" + constraint + "'";
        Package existing = null;
        for (Package p : doc.packages) {
            if (!p.name.equals(name)) continue;
            if (!p.section.equals(section) || !p.editable)
                throw new IOException("Package already exists in a different or protected dependency section.");
            existing = p;
        }
        if (existing != null) {
            String old = doc.lines.get(existing.line);
            Matcher comment = Pattern.compile(" +#.*$").matcher(old);
            String suffix = comment.find() ? comment.group() : "";
            doc.lines.set(existing.line, "  " + name + ": " + value + suffix);
        } else {
            Integer header = doc.headers.get(section);
            if (header == null) {
                // Append a new root mapping without disturbing existing keys.
                if (!doc.lines.get(doc.lines.size() - 1).isEmpty()) doc.lines.add("");
                doc.lines.add(section + ":");
                doc.lines.add("  " + name + ": " + value);
                doc.lines.add("");
            } else doc.lines.add(header + 1, "  " + name + ": " + value);
        }
        return doc.render();
    }
    public static String remove(String source, String section, String name) throws IOException {
        Document doc = new Document(source);
        for (Package p : doc.packages) if (p.section.equals(section) && p.name.equals(name)) {
            if (!p.editable) throw new IOException("Protected dependency; use source editor.");
            // Preserve an inline comment as a standalone comment.
            String old = doc.lines.get(p.line);
            Matcher comment = Pattern.compile(" +#.*$").matcher(old);
            boolean other = doc.packages.stream().anyMatch(x -> x.section.equals(section) && x != p);
            if (!other) throw new IOException("Last dependency in section; use source editor.");
            if (comment.find()) doc.lines.set(p.line, "  " + comment.group().trim());
            else doc.lines.remove(p.line);
            return doc.render();
        }
        throw new IOException("Unknown dependency.");
    }
    public static void save(File archive, String original, String updated) throws IOException {
        synchronized (FlutterWorkspace.class) {
            if (!FlutterWorkspace.readPubspec(archive).equals(original))
                throw new IOException("pubspec changed since opening. Reopen package manager.");
            FlutterWorkspace.writePubspec(archive, updated);
        }
    }
}
