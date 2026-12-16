import mod.sketchlibx.project.git.GitSourceWorkspace;
import mod.sketchlibx.flutter.FlutterWorkspace;
import org.eclipse.jgit.api.Git;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class GitSourceWorkspaceTest {
    static void check(boolean value, String name) { if (!value) throw new AssertionError(name); }
    interface Checked { void run() throws Exception; }
    static void reject(Checked action) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Expected rejection");
    }
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("source-workspace-test");
        File dir = root.toFile();
        try {
            reject(() -> GitSourceWorkspace.githubUrl("https://user:token@github.com/owner/repo"));
            reject(() -> GitSourceWorkspace.githubUrl("https://github.com/owner/repo?token=abc"));
            check(GitSourceWorkspace.githubUrl("https://github.com/owner/repo.git/").equals("https://github.com/owner/repo.git"), "URL normalization");
            try (Git git = Git.init().setDirectory(dir).call()) {
                git.getRepository().getConfig().setString("remote", "origin", "url", "https://github.com/owner/repo.git");
                git.getRepository().getConfig().save();
                Files.writeString(root.resolve("main.py"), "print('hello')\n");
                Files.writeString(root.resolve("buildozer.spec"), "[app]\ntitle = Test\n");
                Files.createDirectories(root.resolve("lib"));
                Files.writeString(root.resolve("lib/main.dart"), "void main() {}\n");
                Files.writeString(root.resolve("pubspec.yaml"), "name: demo\ndependencies:\n  flutter:\n    sdk: flutter\n");
                Files.createDirectories(root.resolve("android/app"));
                Files.writeString(root.resolve("android/app/build.gradle"), "android {}\n");
                git.add().addFilepattern(".").call();
                git.commit().setMessage("fixture").setAuthor("Test", "test@example.com").setCommitter("Test", "test@example.com").call();
            }
            check(GitSourceWorkspace.sourceFiles(dir).containsAll(Arrays.asList("main.py", "lib/main.dart", "buildozer.spec")), "source list");
            check(GitSourceWorkspace.describe(dir).contains("Working tree clean"), "clean tree");
            String original = GitSourceWorkspace.read(dir, "main.py");
            GitSourceWorkspace.save(dir, "main.py", original, "print('changed')\n");
            reject(() -> GitSourceWorkspace.save(dir, "main.py", original, "stale"));
            reject(() -> GitSourceWorkspace.read(dir, "../main.py"));
            reject(() -> GitSourceWorkspace.pull(dir, ""));
            reject(() -> GitSourceWorkspace.push(dir, ""));
            GitSourceWorkspace.prepareBuild(dir, true);
            GitSourceWorkspace.prepareBuild(dir, false);
            check(Files.readString(root.resolve(GitSourceWorkspace.PYTHON_WORKFLOW)).contains("buildozer android debug"), "Python template");
            check(Files.readString(root.resolve(GitSourceWorkspace.FLUTTER_WORKFLOW)).contains("flutter build apk --debug"), "Flutter template");
            reject(() -> GitSourceWorkspace.prepareBuild(dir, false));
            FlutterWorkspace.ScreenDesign design = new FlutterWorkspace.ScreenDesign("HomeScreen", "Home", "", 16, 8,
                    Collections.singletonList(new FlutterWorkspace.ScreenElement(FlutterWorkspace.WidgetKind.TEXT, "Hello")));
            String screen = "lib/screens/home_screen.dart";
            GitSourceWorkspace.createDesign(dir, screen, design);
            check(GitSourceWorkspace.designFiles(dir).equals(Collections.singletonList(screen)), "discover generated design");
            check(GitSourceWorkspace.readDesign(dir, screen).title.equals("Home"), "read design");
            reject(() -> GitSourceWorkspace.createDesign(dir, screen, design));
            reject(() -> GitSourceWorkspace.createDesign(dir, "lib/main.dart", design));
            FlutterWorkspace.ScreenDesign updated = new FlutterWorkspace.ScreenDesign("HomeScreen", "Updated", "", 16, 8, design.elements);
            GitSourceWorkspace.saveDesign(dir, screen, design, updated);
            check(GitSourceWorkspace.readDesign(dir, screen).title.equals("Updated"), "save generated design");
            reject(() -> GitSourceWorkspace.saveDesign(dir, screen, design, updated));
            Map<String,String> routes = new LinkedHashMap<>();
            routes.put("/home", screen);
            String entry = "lib/sketchware_app.dart";
            GitSourceWorkspace.createRouteEntry(dir, entry, routes, "/home");
            String generated = GitSourceWorkspace.read(dir, entry);
            check(generated.contains("import 'screens/home_screen.dart' as screen0;"), "relative Git route import");
            check(generated.contains("'/': (context) => screen0.HomeScreen()"), "Git start route");
            check(generated.equals(FlutterWorkspace.routeEntrySource(GitSourceWorkspace.routeScreens(dir), routes, "/home")), "shared route generator");
            reject(() -> GitSourceWorkspace.createRouteEntry(dir, entry, routes, "/home"));
            reject(() -> GitSourceWorkspace.createRouteEntry(dir, "lib/main.dart", routes, "/home"));
            reject(() -> GitSourceWorkspace.createRouteEntry(dir, "lib/invalid.dart", routes, "/missing"));
            String source = GitSourceWorkspace.read(dir, screen);
            GitSourceWorkspace.save(dir, screen, source, source + "// manual edit\n");
            check(GitSourceWorkspace.designFiles(dir).isEmpty(), "exclude manually edited design");
            reject(() -> GitSourceWorkspace.readDesign(dir, screen));
            check(GitSourceWorkspace.read(dir, "lib/main.dart").equals("void main() {}\n"), "original main untouched");
            String commit = GitSourceWorkspace.commit(dir, "Edit and prepare builds", "Test", "test@example.com");
            check(commit.matches("[a-f0-9]{40}"), "commit hash");
            check(GitSourceWorkspace.describe(dir).contains("Working tree clean"), "committed changes clean");
            try (Git git = Git.open(dir)) {
                check(git.log().call().iterator().next().name().equals(commit), "commit persisted");
                check(git.getRepository().readDirCache().getEntry(GitSourceWorkspace.PYTHON_WORKFLOW) != null, "workflow tracked");
            }
            System.out.println("Git source workspace tests passed");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(path);
            }
        }
    }
}
