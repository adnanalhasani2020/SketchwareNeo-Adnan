package mod.sketchlibx.project.git;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Runs explicitly selected, already installed toolchains; does not install or emulate SDKs. */
public final class LocalSourceBuild {
    private LocalSourceBuild() {}
    public enum Tool { FLUTTER, PYTHON, BUILDOZER, JAVA }
    private static final long MAX_LOG = 8L * 1024 * 1024;
    public static List<String> command(Tool tool, String executable, boolean build, String entry) throws IOException {
        if (tool == null || executable == null || !new File(executable).isAbsolute()
                || executable.indexOf('\n') >= 0 || executable.indexOf('\r') >= 0 || executable.indexOf(0) >= 0)
            throw new IOException("Select an absolute path to an installed executable.");
        if (!build) return Arrays.asList(executable, tool == Tool.JAVA ? "-version" : "--version");
        if (tool == Tool.FLUTTER) {
            if (entry == null || !entry.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart"))
                throw new IOException("Choose a Dart entry point under lib/.");
            return Arrays.asList(executable, "build", "apk", "--debug", "--target", entry);
        }
        if (tool == Tool.BUILDOZER) return Arrays.asList(executable, "android", "debug");
        throw new IOException("Choose Flutter or Buildozer to build an APK.");
    }
    public static final class Result {
        public final int exitCode;
        public final File log;
        public final String summary;
        Result(int exitCode, File log, String summary) {
            this.exitCode = exitCode; this.log = log; this.summary = summary;
        }
    }
    public interface Progress { void update(String text); }
    private static void requireFile(File repo, String relative) throws IOException {
        File file = new File(repo, relative);
        if (!file.isFile() || !file.getCanonicalPath().startsWith(repo.getCanonicalPath() + File.separator))
            throw new IOException("Required project file missing: " + relative);
    }
    public static Result run(File repo, File privateHome, File log, Tool tool, String executable,
                             String sdk, String javaHome, boolean build, String entry, Progress progress) throws Exception {
        List<String> args = command(tool, executable, build, entry);
        File binary = new File(executable);
        if (!binary.isFile() || !binary.canExecute())
            throw new IOException("Tool is not executable by Sketchware. A separate Termux installation is not accessible automatically.");
        if (!privateHome.isDirectory() && !privateHome.mkdirs()) throw new IOException("Cannot create toolchain home.");
        if (build) {
            if (tool == Tool.FLUTTER) {
                GitSourceWorkspace.requireFlutterProject(repo);
                requireFile(repo, entry);
                if (!new File(repo, "android/app/build.gradle").isFile() && !new File(repo, "android/app/build.gradle.kts").isFile())
                    throw new IOException("Android Gradle project is missing.");
            } else {
                requireFile(repo, "main.py");
                requireFile(repo, "buildozer.spec");
            }
        }
        ProcessBuilder builder = new ProcessBuilder(args);
        builder.directory(build ? repo : privateHome);
        builder.redirectErrorStream(true);
        builder.redirectOutput(log);
        Map<String,String> env = builder.environment();
        env.put("HOME", privateHome.getAbsolutePath());
        env.put("TMPDIR", privateHome.getAbsolutePath());
        String path = binary.getParent() + File.pathSeparator + env.getOrDefault("PATH", "/system/bin");
        if (javaHome != null && !javaHome.isEmpty()) {
            File java = new File(javaHome, "bin/java");
            if (!java.isFile() || !java.canExecute()) throw new IOException("JAVA_HOME does not contain executable bin/java.");
            env.put("JAVA_HOME", javaHome);
            path = java.getParent() + File.pathSeparator + path;
        }
        if (sdk != null && !sdk.isEmpty()) {
            if (!new File(sdk).isDirectory()) throw new IOException("Android SDK directory does not exist.");
            env.put("ANDROID_HOME", sdk);
            env.put("ANDROID_SDK_ROOT", sdk);
        }
        env.put("PATH", path);
        Process process;
        try { process = builder.start(); }
        catch (IOException e) { throw new IOException("Cannot launch this tool in Android's app environment: " + e.getMessage(), e); }
        long start = System.nanoTime();
        long deadline = TimeUnit.MINUTES.toNanos(build ? 90 : 2);
        try {
            process.getOutputStream().close();
            while (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Local tool interrupted.");
                if (System.nanoTime() - start > deadline) throw new IOException("Local tool timed out.");
                if (log.length() > MAX_LOG) throw new IOException("Local build log exceeded 8 MB.");
                progress.update((build ? "Local build" : "Tool check") + " · " + TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) + "s");
            }
            if (log.length() > MAX_LOG) throw new IOException("Local build log exceeded 8 MB.");
            int code = process.exitValue();
            return new Result(code, log, code == 0 ? "Tool completed successfully." : "Tool returned exit code " + code + ".");
        } finally {
            if (process.isAlive()) {
                process.destroy();
                if (process.isAlive()) process.destroyForcibly();
            }
        }
    }
    public static String logTail(File log) throws IOException {
        if (!log.isFile()) return "No output.";
        try (RandomAccessFile in = new RandomAccessFile(log, "r")) {
            long offset = Math.max(0, in.length() - 65536);
            in.seek(offset);
            byte[] bytes = new byte[(int)(in.length() - offset)];
            in.readFully(bytes);
            return (offset > 0 ? "[Last 64 KB]\n" : "") + new String(bytes, StandardCharsets.UTF_8);
        }
    }
}
