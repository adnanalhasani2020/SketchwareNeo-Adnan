import mod.sketchlibx.project.git.LocalSourceBuild;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class LocalSourceBuildTest {
    static void check(boolean ok, String name) { if (!ok) throw new AssertionError(name); }
    interface Checked { void run() throws Exception; }
    static void reject(Checked c) throws Exception {
        try { c.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Expected rejection");
    }
    public static void main(String[] args) throws Exception {
        check(LocalSourceBuild.command(LocalSourceBuild.Tool.FLUTTER, "/opt/flutter/bin/flutter", true,
                "lib/screens/main.dart").equals(Arrays.asList("/opt/flutter/bin/flutter", "build", "apk", "--debug", "--target", "lib/screens/main.dart")), "Flutter build args");
        check(LocalSourceBuild.command(LocalSourceBuild.Tool.BUILDOZER, "/opt/bin/buildozer", true, "").equals(
                Arrays.asList("/opt/bin/buildozer", "android", "debug")), "Python build args");
        reject(() -> LocalSourceBuild.command(LocalSourceBuild.Tool.FLUTTER, "/opt/flutter", true, "../bad.dart"));
        reject(() -> LocalSourceBuild.command(LocalSourceBuild.Tool.PYTHON, "/opt/python", true, ""));
        reject(() -> LocalSourceBuild.command(LocalSourceBuild.Tool.JAVA, "java", false, ""));
        Path root = Files.createTempDirectory("local-tool-test");
        try {
            File tool = new File(System.getProperty("java.home"), "bin/java");
            File log = root.resolve("version.log").toFile();
            LocalSourceBuild.Result result = LocalSourceBuild.run(root.toFile(), root.resolve("home").toFile(),
                    log, LocalSourceBuild.Tool.JAVA, tool.getAbsolutePath(), "", "", false, "", s -> {});
            check(result.exitCode == 0, "real Java version command");
            check(LocalSourceBuild.logTail(log).toLowerCase(Locale.ROOT).contains("version"), "version output");
            reject(() -> LocalSourceBuild.run(root.toFile(), root.resolve("home").toFile(), log,
                    LocalSourceBuild.Tool.PYTHON, "/missing/tool", "", "", false, "", s -> {}));
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                for (Path p : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(p);
            }
        }
        System.out.println("Local toolchain tests passed");
    }
}
