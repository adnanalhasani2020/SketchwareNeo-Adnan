package mod.sketchlibx.project.git;

import mod.sketchlibx.flutter.FlutterWorkspace;
import org.eclipse.jgit.api.*;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.transport.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Persistent source checkout, independent of the native Sketchware project model. */
public final class GitSourceWorkspace {
    private GitSourceWorkspace() {}
    private static final long MAX_TEXT = 1024 * 1024;
    public static final String FLUTTER_WORKFLOW = ".github/workflows/sketchware-flutter-build.yml";
    public static final String PYTHON_WORKFLOW = ".github/workflows/sketchware-python-build.yml";

    public static String githubUrl(String url) throws IOException {
        if (url == null || !url.matches("https://github\\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/?"))
            throw new IOException("Use an HTTPS GitHub repository URL without credentials or query parameters.");
        String canonical = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        String[] parts = canonical.substring("https://github.com/".length()).split("/");
        if (parts[0].equals(".") || parts[0].equals("..") || parts[1].equals(".") || parts[1].equals(".."))
            throw new IOException("Invalid repository path.");
        return canonical;
    }
    private static CredentialsProvider credentials(String token) {
        return token == null || token.isEmpty() ? null : new UsernamePasswordCredentialsProvider("x-access-token", token);
    }
    public static File clone(File directory, String url, String branch, String token) throws Exception {
        url = githubUrl(url);
        if (branch != null && !branch.isEmpty() && !Repository.isValidRefName("refs/heads/" + branch))
            throw new IOException("Invalid branch name.");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create workspace directory.");
        File target = new File(directory, UUID.randomUUID().toString());
        boolean success = false;
        try {
            CloneCommand command = Git.cloneRepository().setURI(url).setDirectory(target).setTimeout(120);
            if (branch != null && !branch.isEmpty()) command.setBranch("refs/heads/" + branch);
            if (credentials(token) != null) command.setCredentialsProvider(credentials(token));
            try (Git git = command.call()) {
                checkedBranch(git);
                success = true;
                return target;
            }
        } finally {
            if (!success && target.exists()) {
                try (java.util.stream.Stream<Path> paths = Files.walk(target.toPath())) {
                    for (Path p : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(p);
                }
            }
        }
    }
    public static List<File> list(File directory) {
        File[] files = directory.listFiles(f -> f.isDirectory() && new File(f, ".git").isDirectory());
        if (files == null) return Collections.emptyList();
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        return Arrays.asList(files);
    }
    private static String checkedBranch(Git git) throws IOException {
        String ref = git.getRepository().getFullBranch();
        if (ref == null || !ref.startsWith("refs/heads/")) throw new IOException("A checked-out local branch is required.");
        return ref;
    }
    private static String remote(Git git) throws IOException {
        String url = git.getRepository().getConfig().getString("remote", "origin", "url");
        String push = git.getRepository().getConfig().getString("remote", "origin", "pushurl");
        String canonical = githubUrl(url);
        if (push != null && !githubUrl(push).equals(canonical)) throw new IOException("Unexpected push URL.");
        return canonical;
    }
    public static final class BuildRef {
        public final String repository, branch, sha;
        BuildRef(String repository, String branch, String sha) {
            this.repository = repository; this.branch = branch; this.sha = sha;
        }
    }
    public static BuildRef buildRef(File directory, boolean requireClean) throws Exception {
        try (Git git = Git.open(directory)) {
            if (requireClean && !git.status().call().isClean())
                throw new IOException("Commit and push local changes before starting a build.");
            ObjectId head = git.getRepository().resolve("HEAD");
            if (head == null) throw new IOException("No commit to build.");
            return new BuildRef(remote(git), checkedBranch(git).substring("refs/heads/".length()), head.name());
        }
    }

    public static String describe(File directory) throws Exception {
        try (Git git = Git.open(directory)) {
            ObjectId head = git.getRepository().resolve("HEAD");
            return remote(git) + "\nBranch: " + checkedBranch(git).substring("refs/heads/".length())
                    + "\nCommit: " + (head == null ? "none" : head.name().substring(0, 12))
                    + "\n" + changes(git);
        }
    }
    private static String changes(Git git) throws Exception {
        Status status = git.status().call();
        if (status.isClean()) return "Working tree clean";
        TreeSet<String> names = new TreeSet<>();
        names.addAll(status.getAdded()); names.addAll(status.getChanged()); names.addAll(status.getModified());
        names.addAll(status.getRemoved()); names.addAll(status.getMissing()); names.addAll(status.getUntracked());
        names.addAll(status.getConflicting());
        return "Local changes (" + names.size() + "):\n" + String.join("\n", names);
    }
    public static String pull(File directory, String token) throws Exception {
        try (Git git = Git.open(directory)) {
            remote(git);
            String ref = checkedBranch(git);
            if (!git.status().call().isClean()) throw new IOException("Commit local edits before pulling. Nothing was overwritten.");
            PullCommand command = git.pull().setRemote("origin").setRemoteBranchName(ref.substring("refs/heads/".length()))
                    .setRebase(false).setFastForward(MergeCommand.FastForwardMode.FF_ONLY).setTimeout(120);
            if (credentials(token) != null) command.setCredentialsProvider(credentials(token));
            PullResult result = command.call();
            if (!result.isSuccessful()) throw new IOException("Fast-forward pull refused; remote history diverged. Resolve externally.");
            return describe(directory);
        }
    }
    public static String commit(File directory, String message, String name, String email) throws Exception {
        if (message.trim().isEmpty() || name.trim().isEmpty() || email.trim().isEmpty())
            throw new IOException("Commit message, author name and email are required.");
        try (Git git = Git.open(directory)) {
            checkedBranch(git);
            Status status = git.status().call();
            if (!status.getConflicting().isEmpty()) throw new IOException("Resolve conflicts before committing.");
            if (!status.getUntracked().isEmpty()) throw new IOException("Untracked files exist. Review externally before committing.");
            if (status.isClean()) throw new IOException("No local changes.");
            return git.commit().setAll(true).setMessage(message.trim()).setAuthor(name.trim(), email.trim())
                    .setCommitter(name.trim(), email.trim()).call().name();
        }
    }
    public static String push(File directory, String token) throws Exception {
        try (Git git = Git.open(directory)) {
            remote(git);
            String ref = checkedBranch(git);
            if (!git.status().call().isClean()) throw new IOException("Commit local edits before pushing.");
            PushCommand command = git.push().setRemote("origin").setRefSpecs(new RefSpec(ref + ":" + ref))
                    .setForce(false).setTimeout(120);
            if (credentials(token) != null) command.setCredentialsProvider(credentials(token));
            boolean received = false;
            for (PushResult result : command.call()) {
                for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                    received = true;
                    if (update.getStatus() != RemoteRefUpdate.Status.OK && update.getStatus() != RemoteRefUpdate.Status.UP_TO_DATE)
                        throw new IOException("Push refused: " + update.getStatus() + ". No force push was attempted.");
                }
            }
            if (!received) throw new IOException("No push result returned.");
            return describe(directory);
        }
    }
    private static Path safePath(File directory, String relative) throws IOException {
        if (relative == null || relative.isEmpty() || relative.contains("\\") || relative.startsWith("/"))
            throw new IOException("Invalid source path.");
        Path root = directory.toPath().toRealPath();
        Path path = root;
        for (String component : relative.split("/", -1)) {
            if (component.isEmpty() || component.equals(".") || component.equals("..") || component.equalsIgnoreCase(".git"))
                throw new IOException("Invalid source path.");
            path = path.resolve(component);
            if (Files.isSymbolicLink(path)) throw new IOException("Symbolic links are not editable.");
        }
        if (!path.normalize().startsWith(root)) throw new IOException("Path escapes workspace.");
        return path;
    }
    private static boolean supported(String path) {
        return path.matches("(?i).+\\.(dart|py|kv|yaml|yml|toml|json|txt|md|spec|ini|gradle|kts)$");
    }
    public static List<String> sourceFiles(File directory) throws Exception {
        List<String> files = new ArrayList<>();
        try (Git git = Git.open(directory)) {
            DirCache index = git.getRepository().readDirCache();
            for (int i = 0; i < index.getEntryCount(); i++) {
                String path = index.getEntry(i).getPathString();
                FileMode mode = index.getEntry(i).getFileMode();
                if ((!FileMode.REGULAR_FILE.equals(mode) && !FileMode.EXECUTABLE_FILE.equals(mode)) || !supported(path)) continue;
                try {
                    Path file = safePath(directory, path);
                    if (Files.isRegularFile(file) && Files.size(file) <= MAX_TEXT) files.add(path);
                } catch (IOException ignored) { }
            }
        }
        return files;
    }
    public static String read(File directory, String relative) throws Exception {
        if (!sourceFiles(directory).contains(relative)) throw new IOException("Choose a tracked supported text file.");
        byte[] bytes = Files.readAllBytes(safePath(directory, relative));
        if (bytes.length > MAX_TEXT) throw new IOException("Text file exceeds 1 MB.");
        String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        if (text.indexOf(0) >= 0) throw new IOException("Binary source is not editable.");
        return text;
    }
    public static void save(File directory, String relative, String original, String changed) throws Exception {
        if (!read(directory, relative).equals(original)) throw new IOException("Source changed. Reopen before saving.");
        byte[] bytes = changed.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT) throw new IOException("Text file exceeds 1 MB.");
        Path path = safePath(directory, relative);
        Path temp = Files.createTempFile(path.getParent(), ".sketchware-", ".tmp");
        try {
            Files.write(temp, bytes);
            try { Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(path)); }
            catch (UnsupportedOperationException ignored) { }
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temp); }
    }
    public static void requireFlutterProject(File directory) throws Exception {
        String pubspec = read(directory, "pubspec.yaml");
        if (!java.util.regex.Pattern.compile("(?m)^\\s*sdk\\s*:\\s*['\"]?flutter['\"]?\\s*(?:#.*)?$").matcher(pubspec).find())
            throw new IOException("A Flutter SDK dependency in the root pubspec.yaml is required.");
    }

    private static void validateDesignPath(String relative) throws IOException {
        if (relative == null || !relative.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart")
                || "lib/main.dart".equals(relative))
            throw new IOException("Choose a Dart screen under lib/, not main.dart.");
    }

    public static List<String> designFiles(File directory) throws Exception {
        requireFlutterProject(directory);
        List<String> designs = new ArrayList<>();
        for (String path : sourceFiles(directory)) {
            if (!path.startsWith("lib/") || !path.endsWith(".dart") || path.equals("lib/main.dart")) continue;
            try {
                Path file = safePath(directory, path);
                try (InputStream in = Files.newInputStream(file)) {
                    byte[] prefix = new byte[32];
                    int count = 0;
                    while (count < prefix.length) {
                        int n = in.read(prefix, count, prefix.length - count);
                        if (n < 0) break;
                        count += n;
                    }
                    if (!new String(prefix, 0, count, StandardCharsets.UTF_8)
                            .startsWith("// sketchware-flutter-design-")) continue;
                }
                validateDesignPath(path);
                FlutterWorkspace.parseDesign(read(directory, path));
                designs.add(path);
            } catch (IOException ignored) { }
        }
        return designs;
    }
    public static FlutterWorkspace.ScreenDesign readDesign(File directory, String path) throws Exception {
        requireFlutterProject(directory);
        validateDesignPath(path);
        return FlutterWorkspace.parseDesign(read(directory, path));
    }
    public static void saveDesign(File directory, String path, FlutterWorkspace.ScreenDesign original,
                                  FlutterWorkspace.ScreenDesign changed) throws Exception {
        requireFlutterProject(directory);
        validateDesignPath(path);
        save(directory, path, FlutterWorkspace.designSource(original), FlutterWorkspace.designSource(changed));
    }
    /** Stage only the new generated screen, without committing or pushing anything. */
    public static void createDesign(File directory, String relative, FlutterWorkspace.ScreenDesign design) throws Exception {
        requireFlutterProject(directory);
        validateDesignPath(relative);
        createTrackedSource(directory, relative, FlutterWorkspace.designSource(design));
    }

    public static Map<String, FlutterWorkspace.ScreenDesign> routeScreens(File directory) throws Exception {
        Map<String, FlutterWorkspace.ScreenDesign> available = new LinkedHashMap<>();
        for (String path : designFiles(directory)) available.put(path, readDesign(directory, path));
        return available;
    }
    public static void createRouteEntry(File directory, String relative, Map<String,String> routes,
                                         String homeRoute) throws Exception {
        requireFlutterProject(directory);
        if (relative == null || !relative.matches("lib/[a-z][a-z0-9_]*\\.dart") || "lib/main.dart".equals(relative))
            throw new IOException("Choose a new entry file directly under lib/, not main.dart.");
        createTrackedSource(directory, relative, FlutterWorkspace.routeEntrySource(routeScreens(directory), routes, homeRoute));
    }

    private static void createTrackedSource(File directory, String relative, String source) throws Exception {
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT) throw new IOException("Source exceeds 1 MB.");
        Path path = safePath(directory, relative);
        try (Git git = Git.open(directory)) {
            if (git.getRepository().readDirCache().getEntry(relative) != null)
                throw new IOException("This path is already tracked.");
            Files.createDirectories(path.getParent());
            Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                DirCache index = git.add().addFilepattern(relative).call();
                if (index.getEntry(relative) == null) throw new IOException("Generated file is ignored by Git.");
            } catch (Exception e) {
                Files.deleteIfExists(path);
                throw e;
            }
        }
    }

    public static void prepareBuild(File directory, boolean python) throws Exception {
        String relative = python ? PYTHON_WORKFLOW : FLUTTER_WORKFLOW;
        if (python) {
            if (!Files.isRegularFile(safePath(directory, "buildozer.spec")) ||
                    !Files.isRegularFile(safePath(directory, "main.py")))
                throw new IOException("Python Android build requires root buildozer.spec and main.py.");
        } else if (!Files.isRegularFile(safePath(directory, "pubspec.yaml")) ||
                !Files.isRegularFile(safePath(directory, "lib/main.dart")) ||
                (!Files.isRegularFile(safePath(directory, "android/app/build.gradle")) &&
                 !Files.isRegularFile(safePath(directory, "android/app/build.gradle.kts"))))
            throw new IOException("Flutter Android build requires root pubspec.yaml, lib/main.dart and Android Gradle files.");
        Path path = safePath(directory, relative);
        Files.createDirectories(path.getParent());
        try (Git git = Git.open(directory)) {
            Files.write(path, (python ? PYTHON_BUILD : FlutterWorkspace.githubBuildWorkflowSource()).getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try { git.add().addFilepattern(relative).call(); }
            catch (Exception e) { Files.deleteIfExists(path); throw e; }
        }
    }
    private static final String PYTHON_BUILD = """
            name: Sketchware Python Android debug APK
            on:
              workflow_dispatch:
            permissions:
              contents: read
            jobs:
              build:
                runs-on: ubuntu-24.04
                timeout-minutes: 90
                steps:
                  - uses: actions/checkout@v4
                    with:
                      persist-credentials: false
                  - name: Check Python project
                    run: |
                      test -f buildozer.spec
                      test -f main.py
                  - uses: actions/setup-java@v4
                    with:
                      distribution: temurin
                      java-version: '17'
                  - uses: actions/setup-python@v5
                    with:
                      python-version: '3.11'
                  - name: Install Android build dependencies
                    run: |
                      sudo apt-get update
                      sudo apt-get install -y git zip unzip autoconf automake libtool pkg-config zlib1g-dev libncurses-dev cmake libffi-dev libssl-dev libltdl-dev
                      python -m pip install "buildozer==1.5.0" "Cython==0.29.36" virtualenv setuptools
                  - name: Build Python Android APK using Buildozer
                    run: buildozer android debug
                  - uses: actions/upload-artifact@v4
                    with:
                      name: python-debug-apk
                      path: bin/*.apk
                      if-no-files-found: error
                      retention-days: 7
            """;
}
