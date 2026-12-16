package mod.sketchlibx.project.git;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** GitHub Actions API client; credentials are scoped to api.github.com, never artifact redirects. */
public final class GitHubBuildClient {
    private final String base;
    private final String token;
    private static final long MAX_ARTIFACT = 1024L * 1024 * 1024;
    private static final int MAX_JSON = 4 * 1024 * 1024;
    public GitHubBuildClient(String repository, String token) throws IOException {
        String url = GitSourceWorkspace.githubUrl(repository);
        if (url.endsWith(".git")) url = url.substring(0, url.length() - 4);
        base = "https://api.github.com/repos/" + url.substring("https://github.com/".length());
        this.token = token == null ? "" : token.trim();
        if (this.token.indexOf('\n') >= 0 || this.token.indexOf('\r') >= 0) throw new IOException("Invalid token.");
    }
    public static String workflow(boolean python) {
        return python ? "sketchware-python-build.yml" : "sketchware-flutter-build.yml";
    }
    private static String query(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8");
    }
    private HttpURLConnection connect(String suffix, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + suffix).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", "Sketchware-GitHub-Build");
        if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }
    private static void copy(InputStream in, OutputStream out, long max) throws IOException {
        byte[] buffer = new byte[32768];
        long count = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Operation cancelled.");
            count += n;
            if (count > max) throw new IOException("Download exceeds the size limit.");
            out.write(buffer, 0, n);
        }
    }
    private static IOException error(int status) {
        return new IOException("GitHub HTTP " + status + (status == 401 ? ": check token." :
                status == 403 ? ": check permissions or rate limits." :
                status == 404 ? ": check repository access and workflow availability." :
                status == 422 ? ": check branch, workflow inputs and default-branch registration." : ""));
    }
    private JsonElement request(String path, JsonObject body) throws IOException {
        HttpURLConnection c = connect(path, body == null ? "GET" : "POST");
        try {
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            }
            int status = c.getResponseCode();
            if (status == 204) return JsonNull.INSTANCE;
            if (status < 200 || status >= 300) throw error(status);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) { copy(in, bytes, MAX_JSON); }
            try { return JsonParser.parseString(new String(bytes.toByteArray(), StandardCharsets.UTF_8)); }
            catch (JsonParseException e) { throw new IOException("Invalid GitHub API response.", e); }
        } finally { c.disconnect(); }
    }
    public static JsonObject dispatchPayload(boolean python, String branch, String entry, String version) throws IOException {
        if (branch == null || branch.isEmpty()) throw new IOException("Choose a branch.");
        JsonObject payload = new JsonObject();
        payload.addProperty("ref", branch);
        JsonObject inputs = new JsonObject();
        if (!python) {
            if (entry == null || !entry.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart"))
                throw new IOException("Use a Dart entry under lib/.");
            if (version != null && !version.isEmpty() && !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][a-zA-Z0-9.-]+)?"))
                throw new IOException("Enter a Flutter version such as 3.38.0 or leave blank.");
            inputs.addProperty("entry_point", entry);
            inputs.addProperty("flutter_version", version == null ? "" : version);
        }
        payload.add("inputs", inputs);
        return payload;
    }
    public void dispatch(boolean python, String branch, String localSha, String entry, String version) throws IOException {
        if (token.isEmpty()) throw new IOException("An Actions write token is required.");
        JsonArray commits = request("/commits?sha=" + query(branch) + "&per_page=1", null).getAsJsonArray();
        if (commits.size() == 0 || !localSha.equals(commits.get(0).getAsJsonObject().get("sha").getAsString()))
            throw new IOException("The remote branch differs from local HEAD. Sync and push first.");
        request("/actions/workflows/" + workflow(python) + "/dispatches", dispatchPayload(python, branch, entry, version));
    }
    private static String string(JsonObject item, String key) {
        JsonElement e = item.get(key);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }
    public static final class Run {
        public final long id;
        public final String status, conclusion, sha, created;
        Run(JsonObject item) {
            id = item.get("id").getAsLong();
            status = string(item, "status"); conclusion = string(item, "conclusion");
            sha = string(item, "head_sha"); created = string(item, "created_at");
        }
        public String label() { return "#" + id + " · " + status + (conclusion.isEmpty() ? "" : " / " + conclusion)
                    + "\n" + created + " · " + sha.substring(0, Math.min(12, sha.length())); }
    }
    public List<Run> runs(boolean python, String branch) throws IOException {
        JsonArray items = request("/actions/workflows/" + workflow(python) + "/runs?branch=" + query(branch)
                + "&per_page=20", null).getAsJsonObject().getAsJsonArray("workflow_runs");
        List<Run> runs = new ArrayList<>();
        for (JsonElement item : items) runs.add(new Run(item.getAsJsonObject()));
        return runs;
    }
    public static final class Artifact {
        public final long id, size;
        public final String name;
        public final boolean expired;
        Artifact(JsonObject item) {
            id = item.get("id").getAsLong(); size = item.get("size_in_bytes").getAsLong();
            name = string(item, "name"); expired = item.get("expired").getAsBoolean();
        }
        public String label() { return name + " · " + String.format(Locale.ROOT, "%.1f MB", size / 1000000.0); }
    }
    public List<Artifact> artifacts(long runId) throws IOException {
        if (runId <= 0) throw new IOException("Invalid run.");
        JsonArray items = request("/actions/runs/" + runId + "/artifacts?per_page=100", null)
                .getAsJsonObject().getAsJsonArray("artifacts");
        List<Artifact> artifacts = new ArrayList<>();
        for (JsonElement item : items) {
            Artifact artifact = new Artifact(item.getAsJsonObject());
            if (!artifact.expired && artifact.size > 0 && artifact.size <= MAX_ARTIFACT) artifacts.add(artifact);
        }
        return artifacts;
    }
    public interface DownloadProgress {
        void update(long downloaded, long total);
    }

    /** Validates the server's response before appending to a partial file. */
    public static long rangeTotal(String contentRange, long offset) throws IOException {
        if (contentRange == null) throw new IOException("Missing Content-Range.");
        java.util.regex.Matcher match = java.util.regex.Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matcher(contentRange);
        if (!match.matches()) throw new IOException("Invalid Content-Range.");
        try {
            long start = Long.parseLong(match.group(1)), end = Long.parseLong(match.group(2)), total = Long.parseLong(match.group(3));
            if (start != offset || end < start || end >= total || total > MAX_ARTIFACT || end != total - 1)
                throw new IOException("Unexpected artifact range.");
            return total;
        } catch (NumberFormatException e) { throw new IOException("Invalid artifact range.", e); }
    }

    public void download(Artifact artifact, File destination) throws IOException {
        download(artifact, destination, (received, total) -> {});
    }

    /** Keep partial downloads for a later retry; a fresh signed URL is requested each time. */
    public void download(Artifact artifact, File destination, DownloadProgress progress) throws IOException {
        if (artifact.id <= 0 || artifact.expired || artifact.size <= 0 || artifact.size > MAX_ARTIFACT)
            throw new IOException("Artifact is expired or too large.");
        long offset = destination.isFile() ? destination.length() : 0;
        if (offset >= artifact.size) {
            if (offset == artifact.size) {
                try (ZipFile zip = new ZipFile(destination)) {
                    if (zip.size() > 0) { progress.update(offset, artifact.size); return; }
                } catch (IOException ignored) {}
            }
            if (!destination.delete()) throw new IOException("Cannot clear invalid cached artifact.");
            offset = 0;
        }
        HttpURLConnection api = connect("/actions/artifacts/" + artifact.id + "/zip", "GET");
        String location;
        try {
            int code = api.getResponseCode();
            if (code != 302) throw error(code);
            location = api.getHeaderField("Location");
        } finally { api.disconnect(); }
        URL signed = new URL(location == null ? "" : location);
        if (!"https".equalsIgnoreCase(signed.getProtocol()) || signed.getUserInfo() != null)
            throw new IOException("Unsafe artifact redirect.");
        HttpURLConnection download = (HttpURLConnection) signed.openConnection();
        download.setInstanceFollowRedirects(false);
        download.setConnectTimeout(20000);
        download.setReadTimeout(60000);
        download.setRequestProperty("Accept-Encoding", "identity");
        if (offset > 0) download.setRequestProperty("Range", "bytes=" + offset + "-");
        // No Authorization header, cookies, or API token are forwarded.
        try {
            int status = download.getResponseCode();
            long total;
            if (status == 206 && offset > 0) total = rangeTotal(download.getHeaderField("Content-Range"), offset);
            else if (status == 200) {
                offset = 0; // Range unsupported: restart rather than append duplicate data.
                total = download.getContentLengthLong();
                if (total < 0) total = artifact.size;
            } else throw error(status);
            if (total <= 0 || total > MAX_ARTIFACT || total != artifact.size)
                throw new IOException("Artifact size differs from GitHub metadata; refresh the artifact list.");
            long received = offset, lastReported = offset;
            progress.update(received, total);
            try (InputStream in = download.getInputStream(); OutputStream out = new FileOutputStream(destination, offset > 0)) {
                byte[] buffer = new byte[32768];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Download interrupted; partial file retained.");
                    if (received + n > total) throw new IOException("Artifact response exceeds expected length.");
                    out.write(buffer, 0, n);
                    received += n;
                    if (received - lastReported >= 1024 * 1024) {
                        progress.update(received, total);
                        lastReported = received;
                    }
                }
            }
            if (received != total) throw new IOException("Incomplete artifact; retry to resume.");
            try (ZipFile zip = new ZipFile(destination)) {
                if (zip.size() == 0) throw new IOException("Empty artifact.");
            } catch (IOException e) {
                destination.delete();
                throw new IOException("Invalid completed artifact; retry download.", e);
            }
            progress.update(received, total);
        } finally { download.disconnect(); }
    }
    /** Extract exactly one APK to a caller-chosen file, never trust archive paths. */
    public static void extractSingleApk(File archive, File destination) throws IOException {
        boolean success = false;
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry selected = null;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (!e.isDirectory() && e.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    if (selected != null) throw new IOException("Artifact contains multiple APKs. Export ZIP instead.");
                    selected = e;
                }
            }
            if (selected == null || selected.getSize() <= 0 || selected.getSize() > MAX_ARTIFACT)
                throw new IOException("No valid single APK found.");
            try (InputStream in = zip.getInputStream(selected); OutputStream out = new FileOutputStream(destination)) {
                copy(in, out, MAX_ARTIFACT);
            }
            try (ZipFile apk = new ZipFile(destination)) {
                if (apk.getEntry("AndroidManifest.xml") == null) throw new IOException("Artifact is not an Android APK.");
            }
            success = true;
        } finally { if (!success) destination.delete(); }
    }
}
