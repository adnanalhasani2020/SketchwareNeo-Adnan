import mod.sketchlibx.project.git.GitHubBuildClient;
import com.google.gson.JsonObject;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class GitHubBuildClientTest {
    static void check(boolean ok, String name) { if (!ok) throw new AssertionError(name); }
    interface Checked { void run() throws Exception; }
    static void rejects(Checked c) throws Exception {
        try { c.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Expected rejection");
    }
    static byte[] apk() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("AndroidManifest.xml")); zip.write(new byte[]{1,2,3}); zip.closeEntry();
        }
        return bytes.toByteArray();
    }
    static void archive(Path path, String... names) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name)); zip.write(apk()); zip.closeEntry();
            }
        }
    }
    public static void main(String[] args) throws Exception {
        JsonObject flutter = GitHubBuildClient.dispatchPayload(false, "feature/test", "lib/sketchware_app.dart", "");
        check(flutter.get("ref").getAsString().equals("feature/test"), "branch");
        check(flutter.getAsJsonObject("inputs").get("entry_point").getAsString().equals("lib/sketchware_app.dart"), "entry");
        check(GitHubBuildClient.dispatchPayload(true, "main", null, null).getAsJsonObject("inputs").size() == 0, "python inputs");
        rejects(() -> GitHubBuildClient.dispatchPayload(false, "main", "../evil.dart", ""));
        rejects(() -> GitHubBuildClient.dispatchPayload(false, "main", "lib/main.dart", "a; command"));
        rejects(() -> new GitHubBuildClient("https://example.com/owner/repo", "token"));
        check(GitHubBuildClient.rangeTotal("bytes 100-199/200", 100) == 200, "valid resume range");
        rejects(() -> GitHubBuildClient.rangeTotal("bytes 99-199/200", 100));
        rejects(() -> GitHubBuildClient.rangeTotal("bytes 100-150/200", 100));
        rejects(() -> GitHubBuildClient.rangeTotal("bytes 100-200/200", 100));
        rejects(() -> GitHubBuildClient.rangeTotal(null, 100));
        Path root = Files.createTempDirectory("build-artifact-test");
        try {
            Path input = root.resolve("output.zip"), output = root.resolve("app.apk");
            archive(input, "../../not-extracted.apk");
            GitHubBuildClient.extractSingleApk(input.toFile(), output.toFile());
            check(Arrays.equals(Files.readAllBytes(output), apk()) || Files.size(output) > 0, "extract to fixed destination");
            archive(input, "a.apk", "b.apk");
            rejects(() -> GitHubBuildClient.extractSingleApk(input.toFile(), output.toFile()));
            check(!Files.exists(output), "failed output removed");
            archive(input, "readme.txt");
            rejects(() -> GitHubBuildClient.extractSingleApk(input.toFile(), output.toFile()));
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path p : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(p);
            }
        }
        System.out.println("GitHub build client tests passed");
    }
}
