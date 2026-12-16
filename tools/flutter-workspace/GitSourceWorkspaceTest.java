import mod.sketchlibx.project.git.GitSourceWorkspace;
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
                Files.writeString(root.resolve("pubspec.yaml"), "name: demo\n");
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
