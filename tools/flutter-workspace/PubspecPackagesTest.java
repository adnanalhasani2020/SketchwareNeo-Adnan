import mod.sketchlibx.flutter.PubspecPackages;
import java.io.IOException;

public class PubspecPackagesTest {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
    interface Checked { void run() throws IOException; }
    private static void rejects(Checked action) throws IOException {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Expected rejection");
    }
    public static void main(String[] args) throws Exception {
        String original = "name: demo\n# keep comment\ndependencies:\n  flutter:\n    sdk: flutter\n  local_package:\n    path: ../local\n  http: ^1.2.0 # keep this\nflutter:\n  assets:\n    - assets/\n";
        check(PubspecPackages.list(original).size() == 3, "list simple and protected dependencies");
        String added = PubspecPackages.put(original, "dependencies", "provider", "^6.1.0");
        check(added.replace("  provider: '^6.1.0'\n", "").equals(original), "add without altering source");
        String changed = PubspecPackages.put(added, "dependencies", "http", ">=1.0.0 <2.0.0");
        check(changed.contains("  http: '>=1.0.0 <2.0.0' # keep this"), "constraint and comment");
        String removed = PubspecPackages.remove(changed, "dependencies", "http");
        check(removed.contains("  # keep this\n") && !removed.contains("  http:"), "preserve comment");
        String dev = PubspecPackages.put(removed, "dev_dependencies", "test", "any");
        check(dev.contains("dev_dependencies:\n  test: 'any'\n"), "new dev section");
        check(dev.contains("  local_package:\n    path: ../local") && dev.contains("flutter:\n  assets:\n    - assets/"), "protected unrelated mappings");
        rejects(() -> PubspecPackages.put(original, "dependencies", "local_package", "^1.0.0"));
        rejects(() -> PubspecPackages.remove(original, "dependencies", "flutter"));
        rejects(() -> PubspecPackages.put(original, "dev_dependencies", "http", "^1.0.0"));
        rejects(() -> PubspecPackages.put(original, "dependencies", "bad", "git: evil"));
        rejects(() -> PubspecPackages.list("dependencies: {http: any}\n"));
        rejects(() -> PubspecPackages.list("dependencies:\n  http: any\n  http: any\n"));
        String crlf = original.replace("\n", "\r\n");
        String crlfAdded = PubspecPackages.put(crlf, "dependencies", "provider", "6.1.0");
        check(crlfAdded.replace("  provider: '6.1.0'\r\n", "").equals(crlf), "CRLF preserved");
        System.out.println("Pubspec package tests passed");
    }
}
