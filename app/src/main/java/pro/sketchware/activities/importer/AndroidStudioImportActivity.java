package pro.sketchware.activities.importer;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;

import com.google.android.material.chip.Chip;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.transport.TagOpt;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import mod.sketchlibx.importer.ASProjectImporter;
import mod.sketchlibx.project.git.GitSourceWorkspace;
import mod.sketchlibx.project.git.LocalSourceBuild;
import mod.sketchlibx.project.git.GitHubBuildClient;
import mod.sketchlibx.flutter.FlutterWorkspace;
import mod.sketchlibx.flutter.PubspecPackages;
import mod.sketchlibx.flutter.FlutterDesignPreview;
import mod.sketchlibx.flutter.DartLogic;
import mod.sketchlibx.importer.AndroidStudioProjectInspector;
import mod.sketchlibx.importer.ImportLogger;
import mod.sketchlibx.importer.ImportOptions;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivityAndroidStudioImportBinding;

public class AndroidStudioImportActivity extends AppCompatActivity {
    private static final int MAX_TREE_ENTRIES = 50000;
    private static final long MAX_TREE_BYTES = 1024L * 1024L * 1024L;
    private static final String[] SKIP_DIRS = {".git", ".gradle", ".idea", "build", ".cxx", "captures", "intermediates", "tmp"};

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private File sourceZip;
    private String repositoryUrl = "";
    private AndroidStudioProjectInspector.Report report;
    private boolean working;
    private FlutterWorkspace.Report flutterReport;
    private File pendingFlutterExport;
    private File pendingBuildDownload;
    private CharSequence nativeImportLabel;

    private ActivityAndroidStudioImportBinding binding;

    private final ActivityResultLauncher<Intent> zipPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null && result.getData().getData() != null) {
                    copyUriAndInspect(result.getData().getData());
                }
            });
    private final ActivityResultLauncher<Uri> folderPicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) copyTreeAndInspect(uri);
            });

    private final ActivityResultLauncher<String> flutterExportPicker = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/zip"), uri -> {
                File archive = pendingFlutterExport;
                pendingFlutterExport = null;
                if (uri == null || archive == null) return;
                runWorking("Exporting Flutter workspace…", () -> {
                    try (InputStream in = new FileInputStream(archive);
                         OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new java.io.IOException("Cannot open destination.");
                        copyStream(in, out, MAX_TREE_BYTES);
                    }
                    main.post(() -> {
                        setWorking(false);
                        if (binding != null) binding.statusText.setText("Flutter ZIP exported.");
                        toast("Flutter project exported.");
                    });
                });
            });

    private final ActivityResultLauncher<String> buildArtifactPicker = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/zip"), this::exportBuildDownload);
    private final ActivityResultLauncher<String> buildApkPicker = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/vnd.android.package-archive"), this::exportBuildDownload);

    private void exportBuildDownload(Uri uri) {
        File file = pendingBuildDownload;
        pendingBuildDownload = null;
        if (file == null) return;
        if (uri == null) { file.delete(); return; }
        runWorking("Saving build output…", () -> {
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new java.io.IOException("Cannot open destination.");
                copyStream(in, out, MAX_TREE_BYTES);
            } finally { file.delete(); }
            main.post(() -> {
                setWorking(false);
                if (binding != null && !isFinishing() && !isDestroyed()) toast("Build file saved.");
            });
        });
    }

    @Override
    public void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), true);
        binding = ActivityAndroidStudioImportBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        setupUi();
    }

    private void setupUi() {
        nativeImportLabel = binding.importButton.getText();
        binding.toolbar.getMenu().add("Flutter workspaces").setOnMenuItemClickListener(item -> {
            if (!working) showFlutterWorkspaces();
            return true;
        });
        binding.toolbar.getMenu().add("GitHub source workspaces").setOnMenuItemClickListener(item -> {
            if (!working) showGitSourceWorkspaces();
            return true;
        });
        binding.toolbar.setNavigationOnClickListener(v -> {
            if (working) toast("Please wait for the current operation to finish.");
            else finish();
        });

        binding.cardFolder.setOnClickListener(v -> {
            if (!working) folderPicker.launch(null);
        });

        binding.cardZip.setOnClickListener(v -> {
            if (!working) launchZipPicker();
        });

        binding.gitHeader.setOnClickListener(v -> {
            if (working) return;
            boolean expanded = binding.gitFields.getVisibility() == View.VISIBLE;
            binding.gitFields.setVisibility(expanded ? View.GONE : View.VISIBLE);
            binding.gitExpandIcon.animate().rotation(expanded ? 0f : 180f).setDuration(180).start();
        });

        binding.cloneButton.setOnClickListener(v -> cloneRepository());

        binding.methodsToMoreBlocks.setEnabled(binding.javaToBlocks.isChecked());
        binding.javaToBlocks.setOnCheckedChangeListener((button, checked) -> {
            binding.methodsToMoreBlocks.setEnabled(checked);
            binding.rowMethodsToMoreBlocks.setAlpha(checked ? 1f : 0.5f);
            if (!checked) binding.methodsToMoreBlocks.setChecked(false);
        });

        binding.rowJavaToBlocks.setOnClickListener(v -> {
            if (!working) binding.javaToBlocks.toggle();
        });
        binding.rowXmlToViews.setOnClickListener(v -> {
            if (!working) binding.xmlToViews.toggle();
        });
        binding.rowMethodsToMoreBlocks.setOnClickListener(v -> {
            if (!working && binding.methodsToMoreBlocks.isEnabled()) binding.methodsToMoreBlocks.toggle();
        });
        binding.rowGradleDependencies.setOnClickListener(v -> {
            if (!working) binding.gradleDependencies.toggle();
        });

        binding.importButton.setOnClickListener(v -> startImport());
    }

    private void launchZipPicker() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try {
            zipPicker.launch(pick);
        } catch (Exception e) {
            toast("No file picker is available.");
        }
    }

    private void copyUriAndInspect(Uri uri) {
        clearPreviousSelection();
        repositoryUrl = "";
        runWorking("Copying selected ZIP…", () -> {
            File dest = new File(getCacheDir(), "as_selected_" + System.nanoTime() + ".zip");
            try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(dest)) {
                if (in == null) throw new java.io.IOException("The selected file could not be opened.");
                copyStream(in, out, MAX_TREE_BYTES);
            } catch (Exception e) {
                deleteRecursively(dest);
                throw e;
            }
            try {
                inspectStagedZip(dest, queryDisplayName(uri), "ZIP archive selected");
            } catch (Exception e) {
                deleteRecursively(dest);
                throw e;
            }
        });
    }

    private void copyTreeAndInspect(Uri treeUri) {
        clearPreviousSelection();
        repositoryUrl = "";
        runWorking("Reading selected project folder…", () -> {
            File staging = new File(getCacheDir(), "as_folder_" + System.nanoTime());
            File zip = new File(getCacheDir(), "as_folder_" + System.nanoTime() + ".zip");
            if (!staging.mkdirs() && !staging.isDirectory()) throw new java.io.IOException("Cannot create temporary project directory.");
            try {
                try {
                    getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                }
                TreeCopyState state = new TreeCopyState();
                copyDocumentTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri), staging, state, 0);
                if (state.files == 0) throw new java.io.IOException("The selected folder appears to be empty.");
                zipDirectory(staging, zip);
                inspectStagedZip(zip, "Selected Folder", "Project folder selected and inspected");
            } catch (Exception e) {
                deleteRecursively(zip);
                throw e;
            } finally {
                deleteRecursively(staging);
            }
        });
    }

    private void cloneRepository() {
        if (working || binding == null) return;
        String url = value(binding.gitUrl);
        String branch = value(binding.gitBranch);
        String tag = value(binding.gitTag);
        String token = value(binding.gitToken);

        binding.gitUrlLayout.setError(null);
        binding.gitTagLayout.setError(null);

        if (url.isEmpty()) {
            binding.gitUrlLayout.setError("Repository URL is required");
            return;
        }
        if (!url.regionMatches(true, 0, "https://", 0, 8) || url.contains(" ")) {
            binding.gitUrlLayout.setError("Use a valid HTTPS repository URL");
            return;
        }
        if (url.matches("(?i)^https?://[^/]*@.*")) {
            binding.gitUrlLayout.setError("Do not embed credentials in the URL; use the token field");
            return;
        }
        if (!branch.isEmpty() && !tag.isEmpty()) {
            binding.gitTagLayout.setError("Choose a branch or tag, not both");
            return;
        }

        clearPreviousSelection();
        repositoryUrl = safeRepositoryUrl(url);
        runWorking("Cloning repository…", () -> {
            File repo = new File(getCacheDir(), "as_git_" + System.nanoTime());
            File zip = new File(getCacheDir(), "as_git_archive_" + System.nanoTime() + ".zip");
            try {
                CloneCommand command = Git.cloneRepository().setURI(url).setDirectory(repo)
                        .setTimeout(60)
                        .setCloneAllBranches(!tag.isEmpty());
                if (!branch.isEmpty()) command.setBranch(branch.startsWith("refs/heads/") ? branch : "refs/heads/" + branch);
                if (!token.isEmpty()) {
                    String authUser = url.toLowerCase(Locale.ROOT).contains("gitlab") ? "oauth2" : "x-access-token";
                    command.setCredentialsProvider(new UsernamePasswordCredentialsProvider(authUser, token));
                }
                command.setProgressMonitor(new ProgressMonitor() {
                    @Override public void start(int totalTasks) { updateStatus("Connecting to repository…"); }
                    @Override public void beginTask(String title, int totalWork) { updateStatus(title == null ? "Cloning repository…" : title); }
                    @Override public void update(int completed) { }
                    @Override public void endTask() { }
                    @Override public void showDuration(boolean enabled) { }
                    @Override public boolean isCancelled() { return cancelled.get() || Thread.currentThread().isInterrupted(); }
                });
                try (Git git = command.call()) {
                    if (!tag.isEmpty()) {
                        git.fetch().setTimeout(60).setTagOpt(TagOpt.FETCH_TAGS).call();
                        String ref = tag.startsWith("refs/tags/") ? tag : "refs/tags/" + tag;
                        if (git.getRepository().findRef(ref) == null) throw new java.io.IOException("Tag not found: " + tag);
                        git.checkout().setName(ref).setForced(true).call();
                    }
                }
                zipDirectory(repo, zip);
                String name = repositoryNameFromUrl(url);
                inspectStagedZip(zip, name, "Cloned: " + name + " (" + safeRepositoryUrl(url) + ")");
            } catch (Exception e) {
                deleteRecursively(zip);
                throw e;
            } finally {
                deleteRecursively(repo);
            }
        });
    }

    private void clearPreviousSelection() {
        File previous = sourceZip;
        sourceZip = null;
        if (previous != null) deleteRecursively(previous);
        report = null;
        flutterReport = null;
        if (binding != null) {
            binding.importButton.setText(nativeImportLabel);
            binding.importButton.setEnabled(false);
            binding.sourceStatus.setText("Preparing project…");
            binding.detailsCard.setVisibility(View.GONE);
        }
    }

    private static String safeRepositoryUrl(String url) {
        if (url == null) return "";
        int query = url.indexOf('?');
        int fragment = url.indexOf('#');
        int end = url.length();
        if (query >= 0) end = Math.min(end, query);
        if (fragment >= 0) end = Math.min(end, fragment);
        return url.substring(0, end);
    }

    private static String repositoryNameFromUrl(String url) {
        String clean = safeRepositoryUrl(url);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        int slash = clean.lastIndexOf('/');
        String name = slash >= 0 ? clean.substring(slash + 1) : "Android Studio Project";
        if (name.toLowerCase(Locale.ROOT).endsWith(".git")) name = name.substring(0, name.length() - 4);
        return name.isEmpty() ? "Android Studio Project" : name;
    }

    private void inspectStagedZip(File zip, String displayName, String status) throws Exception {
        updateStatus("Detecting project type…");
        FlutterWorkspace.Report flutter = FlutterWorkspace.inspect(zip);
        if (flutter != null) {
            sourceZip = zip;
            flutterReport = flutter;
            main.post(() -> {
                if (binding == null || isFinishing() || isDestroyed()) return;
                binding.sourceStatus.setText(status + " · Flutter");
                binding.detailsCard.setVisibility(View.GONE);
                binding.statusText.setText("Flutter package " + flutter.packageName + ": " + flutter.dartFiles.size()
                        + " Dart files. Import keeps the project as a separate editable ZIP workspace; no APK build or block conversion.");
                binding.importButton.setText("Import Flutter workspace");
                setWorking(false);
            });
            return;
        }
        updateStatus("Inspecting Android project structure…");
        AndroidStudioProjectInspector.Report result = AndroidStudioProjectInspector.inspect(getApplicationContext(), zip, displayName);
        if (!result.valid) throw new java.io.IOException(result.error);
        result.repositoryUrl = repositoryUrl;
        sourceZip = zip;
        report = result;
        main.post(() -> renderReport(status));
    }

    private void renderReport(String status) {
        if (isFinishing() || isDestroyed() || report == null || binding == null) return;
        binding.sourceStatus.setText(status);
        binding.projectName.setText(report.projectName);
        binding.projectMeta.setText(report.packageName + "\nVersion " + report.versionName + " (" + report.versionCode + ") · Compile SDK " + report.compileSdk + " · Min " + report.minSdk + " · Target " + report.targetSdk + " · Java " + report.javaVersion + " · ViewBinding " + (report.viewBinding ? "On" : "Off"));
        binding.componentChips.removeAllViews();
        addChip("Activities", report.activities);
        addChip("Layouts", report.layouts);
        addChip("Drawables", report.drawables);
        addChip("Classes", report.classes);
        addChip("Drawers", report.drawers);
        addChip("Dependencies", report.dependencies.size());
        if (report.fragments > 0) addChip("Fragments", report.fragments);
        if (report.services > 0) addChip("Services", report.services);
        if (report.receivers > 0) addChip("Receivers", report.receivers);

        StringBuilder deps = new StringBuilder("Dependencies found:\n");
        if (report.dependencies.isEmpty()) {
            deps.append("• No direct dependencies detected");
        } else {
            int limit = Math.min(report.dependencies.size(), 40);
            for (int i = 0; i < limit; i++) deps.append("• ").append(report.dependencies.get(i)).append('\n');
            if (report.dependencies.size() > limit) deps.append("• …and ").append(report.dependencies.size() - limit).append(" more");
        }
        binding.dependencyText.setText(deps.toString().trim());

        StringBuilder warnings = new StringBuilder();
        if (report.warnings.isEmpty()) {
            warnings.append("Preflight checks passed. Build compatibility still depends on third-party/native code.");
            binding.warningText.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        } else {
            warnings.append("Review before import:\n");
            for (String warning : report.warnings) warnings.append("• ").append(warning).append('\n');
            binding.warningText.setTextColor(color(R.attr.colorError));
        }
        binding.warningText.setText(warnings.toString().trim());
        binding.detailsCard.setVisibility(View.VISIBLE);
        binding.statusText.setText("Inspection complete. Unsupported source will be preserved and reported where possible.");
        setWorking(false);
    }

    private void addChip(String label, int count) {
        if (binding == null) return;
        Chip chip = new Chip(this);
        chip.setText(label + "  " + count);
        chip.setCheckable(false);
        chip.setClickable(false);
        chip.setEnsureMinTouchTargetSize(false);
        chip.setTextSize(12f);
        chip.setChipBackgroundColor(ColorStateList.valueOf(color(com.google.android.material.R.attr.colorSecondaryContainer)));
        chip.setTextColor(color(com.google.android.material.R.attr.colorOnSecondaryContainer));
        binding.componentChips.addView(chip);
    }

    private void startImport() {
        if (working || sourceZip == null || binding == null) return;
        if (flutterReport != null) {
            File selected = sourceZip;
            runWorking("Importing Flutter workspace…", () -> {
                File saved = FlutterWorkspace.importArchive(selected, flutterWorkspaceDir());
                main.post(() -> {
                    setWorking(false);
                    if (binding == null || isFinishing() || isDestroyed()) return;
                    clearPreviousSelection();
                    binding.statusText.setText("Flutter workspace saved. Open it from the toolbar menu.");
                    openFlutterWorkspace(saved);
                });
            });
            return;
        }
        if (report == null || !report.valid) return;
        ImportOptions options = new ImportOptions();
        options.convertJavaToBlocks = binding.javaToBlocks.isChecked();
        options.convertXmlLayoutsToVisualViews = binding.xmlToViews.isChecked();
        options.extractCustomMethodsToMoreBlocks = binding.methodsToMoreBlocks.isChecked();
        options.importGradleDependencies = binding.gradleDependencies.isChecked();
        setWorking(true);
        new ASProjectImporter(this, sourceZip.getAbsolutePath(), ImportLogger.create(false), options, new ASProjectImporter.Callback() {
            @Override
            public void onProgress(String message) {
                if (binding != null) {
                    binding.statusText.setText(message);
                    binding.loadingOverlayText.setText(message);
                }
            }

            @Override
            public void onSuccess(String scId) {
                setWorking(false);
                setResult(Activity.RESULT_OK, new Intent().putExtra("sc_id", scId));
                Toast.makeText(AndroidStudioImportActivity.this, "Project imported successfully", Toast.LENGTH_LONG).show();
                finish();
            }

            @Override
            public void onFailure(String reason) {
                setWorking(false);
                if (binding != null) binding.statusText.setText("Import failed.");
                new MaterialAlertDialogBuilder(AndroidStudioImportActivity.this)
                        .setTitle("Import Failed")
                        .setMessage(reason == null ? "Unknown import error." : reason)
                        .setPositiveButton("OK", null)
                        .show();
            }
        }).execute();
    }

    private File gitSourceDir() { return new File(getFilesDir(), "git_source_workspaces"); }

    private void showGitSourceWorkspaces() {
        runWorking("Reading Git workspaces…", () -> {
            List<File> repos = GitSourceWorkspace.list(gitSourceDir());
            String[] labels = new String[repos.size() + 1];
            labels[0] = "+ Clone GitHub repository";
            for (int i = 0; i < repos.size(); i++) {
                try { labels[i + 1] = GitSourceWorkspace.describe(repos.get(i)); }
                catch (Exception e) { labels[i + 1] = "Unavailable workspace: " + repos.get(i).getName(); }
            }
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle("GitHub source workspaces")
                        .setItems(labels, (d, index) -> {
                            if (index == 0) cloneGitSource();
                            else openGitSource(repos.get(index - 1));
                        }).setNegativeButton("Close", null).show();
            });
        });
    }

    private android.widget.LinearLayout gitFields() {
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        return fields;
    }

    private android.widget.EditText gitTokenField(android.widget.LinearLayout fields) {
        android.widget.EditText token = screenField(fields, "GitHub token (private repository or push)", "");
        token.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setSaveEnabled(false);
        return token;
    }

    private void cloneGitSource() {
        android.widget.LinearLayout fields = gitFields();
        android.widget.EditText url = screenField(fields, "HTTPS GitHub repository URL", "");
        android.widget.EditText branch = screenField(fields, "Branch (blank = default)", "");
        android.widget.EditText token = gitTokenField(fields);
        new MaterialAlertDialogBuilder(this).setTitle("Clone source repository")
                .setMessage("Keep a persistent checkout with Git history. A full clone can require substantial storage and data. Tokens are not saved.")
                .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Clone", (d, w) -> {
                    String address = url.getText().toString().trim(), selected = branch.getText().toString().trim();
                    String secret = token.getText().toString().trim();
                    token.setText("");
                    runWorking("Cloning GitHub source…", () -> {
                        File repo = GitSourceWorkspace.clone(gitSourceDir(), address, selected, secret);
                        main.post(() -> {
                            setWorking(false);
                            if (binding != null && !isFinishing() && !isDestroyed()) openGitSource(repo);
                        });
                    });
                }).show();
    }

    private void openGitSource(File repo) {
        runWorking("Reading Git status…", () -> {
            String status = GitSourceWorkspace.describe(repo);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle("Git source project").setMessage(status)
                        .setPositiveButton("Actions", (d, w) -> new MaterialAlertDialogBuilder(this)
                                .setTitle("Git project actions")
                                .setItems(new String[]{"Edit tracked source", "Pull updates (fast-forward only)",
                                        "Commit local changes", "Push commits", "Prepare Flutter APK build",
                                        "Prepare Python Android APK build", "Start or monitor GitHub build", "Flutter screen designer", "Generate Flutter navigation", "Local toolchain / build", "Open GitHub Actions"}, (dd, choice) -> {
                                    if (choice == 0) chooseGitSourceFile(repo);
                                    else if (choice == 1) syncGitSource(repo, false, status);
                                    else if (choice == 2) commitGitSource(repo, status);
                                    else if (choice == 3) syncGitSource(repo, true, status);
                                    else if (choice == 4 || choice == 5) prepareGitSourceBuild(repo, choice == 5);
                                    else if (choice == 6) chooseGitBuildLanguage(repo);
                                    else if (choice == 7) openGitFlutterDesigner(repo);
                                    else if (choice == 8) configureFlutterRoutes(repo, true);
                                    else if (choice == 9) chooseLocalToolchain(repo);
                                    else {
                                        String address = status.split("\n", 2)[0];
                                        if (address.endsWith(".git")) address = address.substring(0, address.length() - 4);
                                        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address + "/actions"))); }
                                        catch (android.content.ActivityNotFoundException e) { toast("No browser available."); }
                                    }
                                }).setNegativeButton("Close", null).show())
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private void openGitFlutterDesigner(File repo) {
        runWorking("Finding editable Flutter designs…", () -> {
            List<String> paths = GitSourceWorkspace.designFiles(repo);
            String[] labels = new String[paths.size() + 1];
            labels[0] = "+ Compose new Flutter screen";
            for (int i = 0; i < paths.size(); i++) labels[i + 1] = paths.get(i);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle("Flutter screens in Git")
                        .setItems(labels, (d, index) -> {
                            if (index == 0) composeFlutterScreen(repo, null, null, true);
                            else {
                                String path = paths.get(index - 1);
                                runWorking("Reading saved design…", () -> {
                                    FlutterWorkspace.ScreenDesign design = GitSourceWorkspace.readDesign(repo, path);
                                    main.post(() -> {
                                        setWorking(false);
                                        if (binding == null || isFinishing() || isDestroyed()) return;
                                        composeFlutterScreen(repo, path, design, true);
                                    });
                                });
                            }
                        }).setNegativeButton("Close", null).show();
            });
        });
    }

    private void chooseLocalToolchain(File repo) {
        LocalSourceBuild.Tool[] tools = LocalSourceBuild.Tool.values();
        new MaterialAlertDialogBuilder(this).setTitle("Local toolchain")
                .setItems(new String[]{"Flutter SDK", "Python interpreter", "Buildozer", "Java JDK"}, (d, i) -> localToolchainOptions(repo, tools[i]))
                .setNegativeButton("Close", null).show();
    }

    private void localToolchainOptions(File repo, LocalSourceBuild.Tool tool) {
        android.widget.LinearLayout fields = gitFields();
        android.widget.EditText executable = screenField(fields, "Absolute executable path", "");
        android.widget.EditText sdk = screenField(fields, "Android SDK path (optional)", "");
        android.widget.EditText javaHome = screenField(fields, "JAVA_HOME (optional)", "");
        android.widget.EditText entry = screenField(fields, "Flutter entry point", "lib/main.dart");
        if (tool != LocalSourceBuild.Tool.FLUTTER) {
            fields.getChildAt(fields.getChildCount() - 2).setVisibility(View.GONE);
            entry.setVisibility(View.GONE);
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(fields);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle("Local " + tool.name())
                .setMessage("Requires an installed executable compatible with this Android app's process and CPU. This does not install SDKs or access a separate Termux app. GitHub build remains available.")
                .setView(scroll).setNegativeButton("Cancel", null)
                .setNeutralButton("Check version", (d, w) -> runLocalToolchain(repo, tool,
                        executable.getText().toString().trim(), sdk.getText().toString().trim(),
                        javaHome.getText().toString().trim(), entry.getText().toString().trim(), false));
        if (tool == LocalSourceBuild.Tool.FLUTTER || tool == LocalSourceBuild.Tool.BUILDOZER) {
            builder.setPositiveButton("Build APK", (d, w) ->
                    new MaterialAlertDialogBuilder(this).setTitle("Run local project build?")
                            .setMessage("Only build a trusted repository. Build scripts can execute code with Sketchware's permissions, use storage and download dependencies. Local Android host compatibility is experimental.")
                            .setNegativeButton("Cancel", null).setPositiveButton("Run", (dd, ww) ->
                                    runLocalToolchain(repo, tool, executable.getText().toString().trim(),
                                            sdk.getText().toString().trim(), javaHome.getText().toString().trim(),
                                            entry.getText().toString().trim(), true)).show());
        }
        builder.show();
    }

    private void runLocalToolchain(File repo, LocalSourceBuild.Tool tool, String executable,
                                   String sdk, String javaHome, String entry, boolean build) {
        runWorking(build ? "Starting local build…" : "Checking toolchain…", () -> {
            File home = new File(getFilesDir(), "local_toolchain_home");
            File log = File.createTempFile("local-build-", ".log", getCacheDir());
            String title;
            try {
                LocalSourceBuild.Result result = LocalSourceBuild.run(repo, home, log, tool, executable, sdk, javaHome,
                        build, entry, this::updateStatus);
                title = result.summary;
            } catch (Exception e) {
                title = "Local tool stopped: " + e.getMessage();
            }
            String outcome = title;
            String tail = LocalSourceBuild.logTail(log);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                android.widget.TextView output = new android.widget.TextView(this);
                output.setTextIsSelectable(true);
                output.setTypeface(android.graphics.Typeface.MONOSPACE);
                output.setText(tail);
                output.setPadding(20, 16, 20, 16);
                android.widget.ScrollView scroll = new android.widget.ScrollView(this);
                scroll.addView(output);
                new MaterialAlertDialogBuilder(this).setTitle(outcome).setView(scroll)
                        .setMessage(build ? "Check the output for the APK path. A zero exit code alone does not verify an APK." : "Version check only.")
                        .setPositiveButton("Close", null).show();
            });
        });
    }

    private void chooseGitBuildLanguage(File repo) {
        new MaterialAlertDialogBuilder(this).setTitle("GitHub build")
                .setItems(new String[]{"Flutter Android", "Python Android (Buildozer)"}, (d, i) -> gitBuildOptions(repo, i == 1))
                .setNegativeButton("Close", null).show();
    }

    private void gitBuildOptions(File repo, boolean python) {
        android.widget.LinearLayout fields = gitFields();
        android.widget.EditText token = gitTokenField(fields);
        android.widget.EditText entry = screenField(fields, "Flutter entry point", "lib/main.dart");
        android.widget.EditText version = screenField(fields, "Flutter SDK version (blank = stable)", "");
        if (python) {
            for (int i = 2; i < fields.getChildCount(); i++) fields.getChildAt(i).setVisibility(View.GONE);
        }
        new MaterialAlertDialogBuilder(this).setTitle(python ? "Python GitHub build" : "Flutter GitHub build")
                .setMessage("Start requires a GitHub token with Actions write access and a pushed workflow registered on the default branch. Builds may use GitHub minutes. View runs requires repository read access. Tokens are not saved.")
                .setView(fields).setNegativeButton("Cancel", null)
                .setNeutralButton("View runs", (d, w) -> {
                    String secret = token.getText().toString().trim();
                    token.setText("");
                    loadGitBuildRuns(repo, python, secret);
                }).setPositiveButton("Start build", (d, w) -> {
                    String secret = token.getText().toString().trim();
                    String target = entry.getText().toString().trim(), sdk = version.getText().toString().trim();
                    token.setText("");
                    runWorking("Requesting GitHub build…", () -> {
                        GitSourceWorkspace.BuildRef ref = GitSourceWorkspace.buildRef(repo, true);
                        GitHubBuildClient client = new GitHubBuildClient(ref.repository, secret);
                        client.dispatch(python, ref.branch, ref.sha, target, sdk);
                        main.post(() -> {
                            setWorking(false);
                            if (binding == null || isFinishing() || isDestroyed()) return;
                            new MaterialAlertDialogBuilder(this).setTitle("Build requested")
                                    .setMessage("GitHub accepted the dispatch for " + ref.branch + ". A run can take time to appear. No APK is available until the build succeeds.")
                                    .setPositiveButton("View runs", (dd, ww) -> loadGitBuildRuns(repo, python, secret))
                                    .setNegativeButton("Close", null).show();
                        });
                    });
                }).show();
    }

    private void loadGitBuildRuns(File repo, boolean python, String token) {
        runWorking("Reading GitHub build runs…", () -> {
            GitSourceWorkspace.BuildRef ref = GitSourceWorkspace.buildRef(repo, false);
            GitHubBuildClient client = new GitHubBuildClient(ref.repository, token);
            java.util.List<GitHubBuildClient.Run> runs = client.runs(python, ref.branch);
            String[] labels = new String[runs.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = runs.get(i).label();
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                        .setTitle("Build runs — " + ref.branch)
                        .setNeutralButton("Refresh", (d, w) -> loadGitBuildRuns(repo, python, token))
                        .setNegativeButton("Close", null);
                if (runs.isEmpty()) builder.setMessage("No runs returned for this branch and workflow.");
                else builder.setItems(labels, (d, i) -> showGitBuildRun(repo, python, token, ref, runs.get(i)));
                builder.show();
            });
        });
    }

    private void showGitBuildRun(File repo, boolean python, String token,
                                 GitSourceWorkspace.BuildRef ref, GitHubBuildClient.Run run) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle("Build #" + run.id).setMessage(run.label())
                .setNeutralButton("Open logs in browser", (d, w) -> {
                    String address = ref.repository;
                    if (address.endsWith(".git")) address = address.substring(0, address.length() - 4);
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address + "/actions/runs/" + run.id))); }
                    catch (android.content.ActivityNotFoundException e) { toast("No browser available."); }
                }).setNegativeButton("Close", null);
        if ("success".equals(run.conclusion)) builder.setPositiveButton("Build files", (d, w) ->
                loadGitBuildArtifacts(ref, run, token));
        else builder.setPositiveButton("Refresh", (d, w) -> loadGitBuildRuns(repo, python, token));
        builder.show();
    }

    private void loadGitBuildArtifacts(GitSourceWorkspace.BuildRef ref, GitHubBuildClient.Run run, String token) {
        runWorking("Reading build artifacts…", () -> {
            GitHubBuildClient client = new GitHubBuildClient(ref.repository, token);
            java.util.List<GitHubBuildClient.Artifact> artifacts = client.artifacts(run.id);
            String[] labels = new String[artifacts.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = artifacts.get(i).label();
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                if (artifacts.isEmpty()) { toast("No available artifacts up to 1 GB."); return; }
                new MaterialAlertDialogBuilder(this).setTitle("Build artifacts")
                        .setItems(labels, (d, i) -> chooseBuildDownload(client, artifacts.get(i)))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private void chooseBuildDownload(GitHubBuildClient client, GitHubBuildClient.Artifact artifact) {
        new MaterialAlertDialogBuilder(this).setTitle(artifact.label())
                .setMessage("Download from GitHub to a temporary private file, then choose where to save it. APK export requires exactly one APK. Only install apps you trust.")
                .setNeutralButton("Save ZIP", (d, w) -> downloadGitBuild(client, artifact, false))
                .setPositiveButton("Save APK", (d, w) -> downloadGitBuild(client, artifact, true))
                .setNegativeButton("Cancel", null).show();
    }

    private void downloadGitBuild(GitHubBuildClient client, GitHubBuildClient.Artifact artifact, boolean apk) {
        runWorking("Downloading GitHub artifact…", () -> {
            // Artifact IDs are immutable; keep one private partial file per artifact for retries.
            File zip = new File(getCacheDir(), "github-artifact-" + artifact.id + ".part");
            File output = null;
            boolean handedOff = false;
            try {
                client.download(artifact, zip, (received, total) -> updateStatus(String.format(Locale.ROOT,
                        "Downloading %.1f / %.1f MB (%d%%)", received / 1000000.0, total / 1000000.0,
                        total > 0 ? received * 100 / total : 0)));
                output = File.createTempFile("build-", apk ? ".apk" : ".zip", getCacheDir());
                if (apk) GitHubBuildClient.extractSingleApk(zip, output);
                else try (InputStream in = new FileInputStream(zip); OutputStream out = new FileOutputStream(output)) {
                    copyStream(in, out, MAX_TREE_BYTES);
                }
                zip.delete();
                File downloaded = output;
                main.post(() -> {
                    setWorking(false);
                    if (binding == null || isFinishing() || isDestroyed()) { downloaded.delete(); return; }
                    if (pendingBuildDownload != null) pendingBuildDownload.delete();
                    pendingBuildDownload = downloaded;
                    String name = "github-build-" + artifact.id + (apk ? ".apk" : ".zip");
                    if (apk) buildApkPicker.launch(name);
                    else buildArtifactPicker.launch(name);
                });
                handedOff = true;
            } finally {
                // Keep the artifact cache if interrupted; only discard the temporary export.
                if (!handedOff && output != null) output.delete();
            }
        });
    }

    private void syncGitSource(File repo, boolean push, String status) {
        android.widget.LinearLayout fields = gitFields();
        android.widget.EditText token = gitTokenField(fields);
        new MaterialAlertDialogBuilder(this).setTitle(push ? "Push commits to GitHub?" : "Pull from GitHub?")
                .setMessage(status + (push ? "\n\nPush this branch without force. Review commits before pushing." :
                        "\n\nOnly a clean working tree can be fast-forwarded. Diverged history is not overwritten."))
                .setView(fields).setNegativeButton("Cancel", null).setPositiveButton(push ? "Push" : "Pull", (d, w) -> {
                    String secret = token.getText().toString().trim();
                    token.setText("");
                    runWorking(push ? "Pushing commits…" : "Pulling updates…", () -> {
                        if (push) GitSourceWorkspace.push(repo, secret);
                        else GitSourceWorkspace.pull(repo, secret);
                        main.post(() -> {
                            setWorking(false);
                            if (binding != null && !isFinishing() && !isDestroyed()) openGitSource(repo);
                        });
                    });
                }).show();
    }

    private void commitGitSource(File repo, String status) {
        android.widget.LinearLayout fields = gitFields();
        android.widget.EditText message = screenField(fields, "Commit message", "");
        android.widget.EditText author = screenField(fields, "Author name", "");
        android.widget.EditText email = screenField(fields, "Author email", "");
        new MaterialAlertDialogBuilder(this).setTitle("Commit local changes")
                .setMessage(status + "\n\nCommit all tracked changes and explicitly staged build templates. No upload yet.")
                .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Commit", (d, w) -> {
                    String m = message.getText().toString(), a = author.getText().toString(), e = email.getText().toString();
                    runWorking("Committing changes…", () -> {
                        GitSourceWorkspace.commit(repo, m, a, e);
                        main.post(() -> {
                            setWorking(false);
                            if (binding != null && !isFinishing() && !isDestroyed()) openGitSource(repo);
                        });
                    });
                }).show();
    }

    private void chooseGitSourceFile(File repo) {
        runWorking("Listing tracked source files…", () -> {
            String[] paths = GitSourceWorkspace.sourceFiles(repo).toArray(new String[0]);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                if (paths.length == 0) { toast("No supported tracked text files."); return; }
                new MaterialAlertDialogBuilder(this).setTitle("Choose source file")
                        .setItems(paths, (d, index) -> editGitSourceFile(repo, paths[index]))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private void editGitSourceFile(File repo, String path) {
        runWorking("Reading source…", () -> {
            String original = GitSourceWorkspace.read(repo, path);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                android.widget.EditText editor = new android.widget.EditText(this);
                editor.setTypeface(android.graphics.Typeface.MONOSPACE);
                editor.setText(original);
                editor.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
                editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editor.setMinLines(12);
                editor.setMaxLines(22);
                new MaterialAlertDialogBuilder(this).setTitle(path).setView(editor)
                        .setNegativeButton("Cancel", null).setPositiveButton("Save locally", (d, w) -> {
                            String updated = editor.getText().toString();
                            runWorking("Saving source…", () -> {
                                GitSourceWorkspace.save(repo, path, original, updated);
                                main.post(() -> {
                                    setWorking(false);
                                    if (binding != null && !isFinishing() && !isDestroyed()) openGitSource(repo);
                                });
                            });
                        }).show();
            });
        });
    }

    private void prepareGitSourceBuild(File repo, boolean python) {
        new MaterialAlertDialogBuilder(this).setTitle(python ? "Python Android APK" : "Flutter Android APK")
                .setMessage((python ? "Requires a Buildozer-compatible Python app with main.py and buildozer.spec." :
                        "Requires an Android Flutter app with pubspec.yaml and Android Gradle files.")
                        + "\n\nAdd and stage a manual GitHub Actions workflow. Commit and push separately, then run it from GitHub Actions. Only build trusted projects; runner limits apply.")
                .setNegativeButton("Cancel", null).setPositiveButton("Prepare", (d, w) -> runWorking("Preparing build workflow…", () -> {
                    GitSourceWorkspace.prepareBuild(repo, python);
                    main.post(() -> {
                        setWorking(false);
                        if (binding != null && !isFinishing() && !isDestroyed()) openGitSource(repo);
                    });
                })).show();
    }

    private File flutterWorkspaceDir() {
        return new File(getFilesDir(), "flutter_workspaces");
    }

    private void showFlutterWorkspaces() {
        List<File> archives = FlutterWorkspace.list(flutterWorkspaceDir());
        if (archives.isEmpty()) {
            toast("No Flutter workspaces yet. Select a Flutter ZIP, folder or Git repository.");
            return;
        }
        runWorking("Reading Flutter workspaces…", () -> {
            String[] names = new String[archives.size()];
            for (int i = 0; i < names.length; i++) {
                File archive = archives.get(i);
                String name = "Unreadable workspace";
                try {
                    FlutterWorkspace.Report info = FlutterWorkspace.inspect(archive);
                    if (info != null) name = info.packageName;
                } catch (java.io.IOException ignored) { }
                names[i] = name + " · " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                        .format(new java.util.Date(archive.lastModified()));
            }
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle("Flutter workspaces")
                        .setItems(names, (d, i) -> openFlutterWorkspace(archives.get(i)))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private void openFlutterWorkspace(File archive) {
        runWorking("Reading project…", () -> {
            FlutterWorkspace.Report info = FlutterWorkspace.inspect(archive);
            if (info == null) throw new java.io.IOException("Invalid Flutter workspace.");
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle(info.packageName)
                        .setItems(new String[]{"Edit Dart source", "Create Dart file", "Create Material screen", "Compose Flutter screen", "Reopen composed screen", "Generate app navigation", "Compose Dart logic", "Reopen Dart logic", "Manage Flutter packages", "Edit pubspec.yaml (packages/assets)", "Prepare GitHub APK build", "Export Flutter ZIP"}, (d, choice) -> {
                            if (choice == 0) selectDartFile(archive);
                            else if (choice == 1) createDartFile(archive);
                            else if (choice == 2) createMaterialScreen(archive);
                            else if (choice == 3) composeFlutterScreen(archive, null, null);
                            else if (choice == 4) reopenFlutterDesign(archive);
                            else if (choice == 5) configureFlutterRoutes(archive);
                            else if (choice == 6) composeDartLogic(archive, null, null);
                            else if (choice == 7) reopenDartLogic(archive);
                            else if (choice == 8) openFlutterPackages(archive);
                            else if (choice == 9) editDartFile(archive, null);
                            else if (choice == 10) prepareGitHubBuild(archive);
                            else {
                                pendingFlutterExport = archive;
                                flutterExportPicker.launch(info.packageName + ".zip");
                            }
                        }).setNegativeButton("Close", null).show();
            });
        });
    }

    private void openFlutterPackages(File archive) {
        runWorking("Reading Flutter dependencies…", () -> {
            String source = FlutterWorkspace.readPubspec(archive);
            java.util.List<PubspecPackages.Package> packages = PubspecPackages.list(source);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                String[] labels = new String[packages.size() + 1];
                labels[0] = "+ Add hosted package";
                for (int i = 0; i < packages.size(); i++) {
                    PubspecPackages.Package p = packages.get(i);
                    labels[i + 1] = p.name + " — " + p.constraint + " (" + p.section + ")"
                            + (p.editable ? "" : " · protected");
                }
                new MaterialAlertDialogBuilder(this).setTitle("Flutter packages")
                        .setItems(labels, (d, index) -> {
                            if (index == 0) editFlutterPackage(archive, source, null);
                            else editFlutterPackage(archive, source, packages.get(index - 1));
                        }).setNeutralButton("Edit YAML", (d, w) -> editDartFile(archive, null))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private void editFlutterPackage(File archive, String source, PubspecPackages.Package existing) {
        if (existing != null && !existing.editable) {
            new MaterialAlertDialogBuilder(this).setTitle(existing.name)
                    .setMessage("SDK, path, git, override or complex constraints are protected. Use the YAML source editor.")
                    .setPositiveButton("Edit YAML", (d, w) -> editDartFile(archive, null))
                    .setNegativeButton("Close", null).show();
            return;
        }
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        android.widget.EditText name = screenField(fields, "Package name", existing == null ? "" : existing.name);
        name.setEnabled(existing == null);
        android.widget.EditText constraint = screenField(fields, "Version constraint (e.g. ^1.2.3)", existing == null ? "" : existing.constraint);
        android.widget.Spinner section = new android.widget.Spinner(this);
        String[] sections = {"dependencies", "dev_dependencies"};
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, sections);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        section.setAdapter(adapter);
        section.setSelection(existing != null && "dev_dependencies".equals(existing.section) ? 1 : 0);
        section.setEnabled(existing == null);
        fields.addView(section);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(existing == null ? "Add package" : "Edit package")
                .setMessage("Updates pubspec only. Dependencies download when Flutter pub get runs on the build machine.")
                .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Save", null);
        if (existing != null) builder.setNeutralButton("Remove", (d, w) ->
                new MaterialAlertDialogBuilder(this).setTitle("Remove " + existing.name + "?")
                        .setMessage("Existing Dart imports are not changed.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Remove", (dd, ww) -> {
                            try {
                                saveFlutterPackages(archive, source, PubspecPackages.remove(source, existing.section, existing.name));
                            } catch (java.io.IOException e) {
                                android.widget.Toast.makeText(this, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                            }
                        }).show());
        androidx.appcompat.app.AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String updated = PubspecPackages.put(source, sections[section.getSelectedItemPosition()],
                        name.getText().toString().trim(), constraint.getText().toString().trim());
                dialog.dismiss();
                saveFlutterPackages(archive, source, updated);
            } catch (java.io.IOException e) {
                android.widget.Toast.makeText(this, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            }
        }));
        dialog.show();
    }

    private void saveFlutterPackages(File archive, String original, String updated) {
        runWorking("Saving dependencies…", () -> {
            PubspecPackages.save(archive, original, updated);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                openFlutterPackages(archive);
            });
        });
    }

    private void reopenDartLogic(File archive) {
        runWorking("Finding Dart files…", () -> {
            FlutterWorkspace.Report report = FlutterWorkspace.inspect(archive);
            if (report == null) throw new java.io.IOException("Invalid Flutter workspace.");
            String[] paths = report.dartFiles.toArray(new String[0]);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle("Select saved logic")
                        .setItems(paths, (d, index) -> runWorking("Reading saved blocks…", () -> {
                            DartLogic.Program program = DartLogic.read(archive, paths[index]);
                            main.post(() -> {
                                setWorking(false);
                                if (binding == null || isFinishing() || isDestroyed()) return;
                                composeDartLogic(archive, paths[index], program);
                            });
                        })).setNegativeButton("Close", null).show();
            });
        });
    }

    private void composeDartLogic(File archive, String existingPath, DartLogic.Program original) {
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        android.widget.EditText path = screenField(fields, "Dart file", existingPath == null ? "lib/logic/calculate.dart" : existingPath);
        path.setEnabled(existingPath == null);
        android.widget.EditText name = screenField(fields, "Function name", original == null ? "calculate" : original.name);
        name.setEnabled(original == null);
        android.widget.EditText result = screenField(fields, "Return variable or literal", original == null ? "total" : original.result);
        java.util.List<DartLogic.Block> blocks = new java.util.ArrayList<>();
        if (original != null) blocks.addAll(original.blocks);
        else {
            blocks.add(new DartLogic.Block(DartLogic.Kind.PARAMETER, "price", ""));
            blocks.add(new DartLogic.Block(DartLogic.Kind.PARAMETER, "quantity", ""));
            blocks.add(new DartLogic.Block(DartLogic.Kind.VARIABLE, "total", "price"));
            blocks.add(new DartLogic.Block(DartLogic.Kind.MULTIPLY, "total", "quantity"));
        }
        android.widget.LinearLayout rows = new android.widget.LinearLayout(this);
        rows.setOrientation(android.widget.LinearLayout.VERTICAL);
        fields.addView(rows);
        android.widget.Button add = new android.widget.Button(this);
        add.setText("Add logic block");
        fields.addView(add);
        add.setOnClickListener(v -> {
            if (blocks.size() >= 100) {
                android.widget.Toast.makeText(this, "Maximum 100 blocks", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            editDartBlock(null, block -> {
                blocks.add(block);
                renderDartBlocks(rows, blocks);
            });
        });
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(fields);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Compose Dart logic")
                .setMessage("Typed function builder: numbers, text and booleans. Parameters first; variables outside groups. Put text literals in single quotes. Close conditions and loops with End.")
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Generate", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String relative = path.getText().toString().trim();
            if (existingPath == null && !relative.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart")) {
                path.setError("Use a new path under lib/.");
                return;
            }
            DartLogic.Program program;
            try {
                program = new DartLogic.Program(name.getText().toString().trim(), result.getText().toString(), blocks);
                DartLogic.source(program);
            } catch (java.io.IOException e) {
                android.widget.Toast.makeText(this, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            dialog.dismiss();
            runWorking("Generating Dart function…", () -> {
                if (original == null) DartLogic.create(archive, relative, program);
                else DartLogic.save(archive, existingPath, original, program);
                FlutterWorkspace.Report info = FlutterWorkspace.inspect(archive);
                main.post(() -> {
                    setWorking(false);
                    if (binding == null || isFinishing() || isDestroyed()) return;
                    editDartFile(archive, existingPath == null ? info.root + relative : existingPath);
                });
            });
        }));
        renderDartBlocks(rows, blocks);
        dialog.show();
    }

    private void editDartBlock(DartLogic.Block old, java.util.function.Consumer<DartLogic.Block> onSave) {
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        android.widget.Spinner type = new android.widget.Spinner(this);
        DartLogic.Kind[] kinds = DartLogic.Kind.values();
        String[] labels = {"Parameter", "Declare variable", "Set variable", "Add", "Subtract", "Multiply",
                "If greater", "If equal", "Else", "Repeat", "End", "Divide", "Remainder",
                "If less", "If not equal", "If at least", "If at most", "Text parameter", "Boolean parameter",
                "Text variable", "Boolean variable", "Join text", "Boolean AND", "Boolean OR", "Boolean NOT", "If true"};
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        type.setAdapter(adapter);
        type.setSelection(old == null ? DartLogic.Kind.VARIABLE.ordinal() : old.kind.ordinal());
        fields.addView(type);
        android.widget.EditText target = screenField(fields, "Variable / left operand", old == null ? "" : old.target);
        android.widget.EditText value = screenField(fields, "Value / right operand / repeat count", old == null ? "" : old.value);
        android.widget.TextView help = new android.widget.TextView(this);
        fields.addView(help);
        type.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                DartLogic.Kind kind = kinds[position];
                target.setEnabled(kind != DartLogic.Kind.REPEAT && kind != DartLogic.Kind.ELSE && kind != DartLogic.Kind.END);
                value.setEnabled(!logicNoValue(kind));
                help.setText(kind == DartLogic.Kind.REPEAT ? "Repeat: whole number 0–1000 in Value."
                        : kind == DartLogic.Kind.IF_TRUE ? "Use true, false or a boolean variable in the first field."
                        : kind == DartLogic.Kind.BOOL_NOT ? "Enter a boolean variable to invert."
                        : DartLogic.isCondition(kind) ? "Compare same-type operands; ordered comparisons require numbers."
                        : kind == DartLogic.Kind.PARAMETER || kind == DartLogic.Kind.TEXT_PARAMETER || kind == DartLogic.Kind.BOOL_PARAMETER
                        ? "Declare typed arguments before all other blocks."
                        : kind == DartLogic.Kind.ELSE || kind == DartLogic.Kind.END ? "No operands needed."
                        : kind == DartLogic.Kind.TEXT_VARIABLE || kind == DartLogic.Kind.CONCAT ? "Use text in single quotes, for example 'Hello', or a text variable."
                        : kind == DartLogic.Kind.BOOL_VARIABLE || kind == DartLogic.Kind.BOOL_AND || kind == DartLogic.Kind.BOOL_OR
                        ? "Use true, false or a boolean variable."
                        : "Use a declared variable name and a matching literal or variable.");
            }
        });
        new MaterialAlertDialogBuilder(this).setTitle("Dart logic block").setView(fields)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) -> {
                    DartLogic.Kind kind = kinds[type.getSelectedItemPosition()];
                    boolean noTarget = kind == DartLogic.Kind.REPEAT || kind == DartLogic.Kind.ELSE || kind == DartLogic.Kind.END;
                    boolean noValue = logicNoValue(kind);
                    onSave.accept(new DartLogic.Block(kind, noTarget ? "" : target.getText().toString(),
                            noValue ? "" : value.getText().toString()));
                }).show();
    }

    private boolean logicNoValue(DartLogic.Kind kind) {
        return kind == DartLogic.Kind.PARAMETER || kind == DartLogic.Kind.TEXT_PARAMETER || kind == DartLogic.Kind.BOOL_PARAMETER
                || kind == DartLogic.Kind.ELSE || kind == DartLogic.Kind.END || kind == DartLogic.Kind.BOOL_NOT || kind == DartLogic.Kind.IF_TRUE;
    }

    private void renderDartBlocks(android.widget.LinearLayout rows, java.util.List<DartLogic.Block> blocks) {
        rows.removeAllViews();
        int depth = 0;
        for (int i = 0; i < blocks.size(); i++) {
            final int index = i;
            DartLogic.Block block = blocks.get(i);
            android.widget.LinearLayout row = new android.widget.LinearLayout(this);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.TextView label = new android.widget.TextView(this);
            if (block.kind == DartLogic.Kind.END || block.kind == DartLogic.Kind.ELSE) depth = Math.max(0, depth - 1);
            label.setPadding((int) (Math.min(depth, 4) * 10 * getResources().getDisplayMetrics().density), 0, 0, 0);
            label.setText(block.kind.name() + " " + block.target + " " + block.value);
            label.setMaxLines(3);
            row.addView(label, new android.widget.LinearLayout.LayoutParams(0, -2, 1));
            if (DartLogic.isCondition(block.kind)
                    || block.kind == DartLogic.Kind.REPEAT || block.kind == DartLogic.Kind.ELSE) depth++;
            label.setOnClickListener(v -> editDartBlock(block, updated -> {
                blocks.set(index, updated);
                renderDartBlocks(rows, blocks);
            }));
            android.widget.Button up = composerButton("↑", "Move block up");
            up.setEnabled(index > 0);
            up.setOnClickListener(v -> {
                java.util.Collections.swap(blocks, index, index - 1);
                renderDartBlocks(rows, blocks);
            });
            row.addView(up);
            android.widget.Button down = composerButton("↓", "Move block down");
            down.setEnabled(index < blocks.size() - 1);
            down.setOnClickListener(v -> {
                java.util.Collections.swap(blocks, index, index + 1);
                renderDartBlocks(rows, blocks);
            });
            row.addView(down);
            android.widget.Button remove = composerButton("×", "Delete block");
            remove.setOnClickListener(v -> {
                blocks.remove(index);
                renderDartBlocks(rows, blocks);
            });
            row.addView(remove);
            rows.addView(row);
        }
    }

    private void configureFlutterRoutes(File archive) {
        configureFlutterRoutes(archive, false);
    }

    private void configureFlutterRoutes(File archive, boolean gitCheckout) {
        runWorking("Finding generated screens…", () -> {
            java.util.Map<String, FlutterWorkspace.ScreenDesign> screens = gitCheckout
                    ? GitSourceWorkspace.routeScreens(archive) : FlutterWorkspace.findRouteScreens(archive);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                if (screens.isEmpty()) {
                    android.widget.Toast.makeText(this, "Create a composed screen first.", android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                showFlutterRouteEditor(archive, screens, gitCheckout);
            });
        });
    }

    private void showFlutterRouteEditor(File archive, java.util.Map<String, FlutterWorkspace.ScreenDesign> screens, boolean gitCheckout) {
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        android.widget.EditText destination = screenField(fields, "New Dart entry file", "lib/sketchware_app.dart");
        android.widget.RadioGroup homes = new android.widget.RadioGroup(this);
        homes.setOrientation(android.widget.RadioGroup.VERTICAL);
        java.util.List<android.widget.EditText> routeInputs = new java.util.ArrayList<>();
        java.util.List<String> paths = new java.util.ArrayList<>(screens.keySet());
        java.util.List<Integer> homeIds = new java.util.ArrayList<>();
        for (int i = 0; i < paths.size(); i++) {
            String file = paths.get(i);
            String simpleName = file.substring(file.lastIndexOf('/') + 1, file.length() - 5);
            routeInputs.add(screenField(fields, screens.get(file).className + " — " + file + " (blank = exclude)", "/" + simpleName));
        }
        android.widget.TextView homeLabel = new android.widget.TextView(this);
        homeLabel.setText("Start screen");
        fields.addView(homeLabel);
        for (String file : paths) {
            android.widget.RadioButton home = new android.widget.RadioButton(this);
            home.setId(android.view.View.generateViewId());
            home.setText(screens.get(file).className + " — " + file);
            homeIds.add(home.getId());
            homes.addView(home);
        }
        homes.check(homeIds.get(0));
        fields.addView(homes);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(fields);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Generate app navigation")
                .setMessage("Register named routes for generated screens. A new main entry is created; your original main.dart is not changed.")
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Generate", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            java.util.Map<String, String> routes = new java.util.LinkedHashMap<>();
            String homeRoute = null;
            for (int i = 0; i < paths.size(); i++) {
                String route = routeInputs.get(i).getText().toString().trim();
                if (route.isEmpty()) continue;
                if (!route.matches("/[A-Za-z0-9_-]{1,127}")) {
                    routeInputs.get(i).setError("Use a route such as /settings.");
                    return;
                }
                if (routes.containsKey(route)) {
                    routeInputs.get(i).setError("Duplicate route.");
                    return;
                }
                routes.put(route, paths.get(i));
                if (homeIds.get(i) == homes.getCheckedRadioButtonId()) homeRoute = route;
            }
            if (homeRoute == null) {
                android.widget.Toast.makeText(this, "The start screen needs a route.", android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            String target = destination.getText().toString().trim();
            if (!target.matches("lib/[a-z][a-z0-9_]*\\.dart") || target.equals("lib/main.dart")) {
                destination.setError("Choose a new file directly under lib/, not main.dart.");
                return;
            }
            for (String file : routes.values()) {
                for (FlutterWorkspace.ScreenElement item : screens.get(file).elements) {
                    if (item.action == FlutterWorkspace.ButtonAction.NAVIGATE
                            && !"/".equals(item.actionArgument) && !routes.containsKey(item.actionArgument)) {
                        android.widget.Toast.makeText(this, "Missing route " + item.actionArgument + " in " + file,
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                }
            }
            String selectedHome = homeRoute;
            dialog.dismiss();
            runWorking("Generating Flutter app entry…", () -> {
                if (gitCheckout) {
                    GitSourceWorkspace.createRouteEntry(archive, target, routes, selectedHome);
                    main.post(() -> {
                        setWorking(false);
                        if (binding == null || isFinishing() || isDestroyed()) return;
                        new MaterialAlertDialogBuilder(this).setTitle("Navigation generated")
                                .setMessage(target + " is staged in Git. Commit and push it, then select this entry point in Flutter GitHub build. Original main.dart is unchanged.")
                                .setPositiveButton("Git workspace", (d, w) -> openGitSource(archive))
                                .setNegativeButton("Close", null).show();
                    });
                    return;
                }
                FlutterWorkspace.createRouteEntry(archive, target, routes, selectedHome);
                FlutterWorkspace.Report info = FlutterWorkspace.inspect(archive);
                main.post(() -> {
                    setWorking(false);
                    if (binding == null || isFinishing() || isDestroyed()) return;
                    new MaterialAlertDialogBuilder(this).setTitle("Navigation generated")
                            .setMessage("Use flutter run -t " + target + " or flutter build apk -t " + target
                                    + " on a configured Flutter SDK. Your original main.dart is unchanged.")
                            .setPositiveButton("Open Dart", (d, w) -> editDartFile(archive, info.root + target))
                            .setNegativeButton("Close", null).show();
                });
            });
        }));
        dialog.show();
    }

    private void reopenFlutterDesign(File archive) {
        runWorking("Reading project sources…", () -> {
            FlutterWorkspace.Report report = FlutterWorkspace.inspect(archive);
            if (report == null) throw new java.io.IOException("Invalid Flutter workspace.");
            String[] paths = report.dartFiles.toArray(new String[0]);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle("Select a generated design")
                        .setItems(paths, (d, which) -> {
                            String selected = paths[which];
                            runWorking("Reading saved design…", () -> {
                                FlutterWorkspace.ScreenDesign design = FlutterWorkspace.readDesign(archive, selected);
                                main.post(() -> {
                                    setWorking(false);
                                    if (binding == null || isFinishing() || isDestroyed()) return;
                                    composeFlutterScreen(archive, selected, design);
                                });
                            });
                        }).setNegativeButton("Cancel", null).show();
            });
        });
    }

    private void composeFlutterScreen(File archive, String existingPath, FlutterWorkspace.ScreenDesign original) {
        composeFlutterScreen(archive, existingPath, original, false);
    }

    private void composeFlutterScreen(File archive, String existingPath, FlutterWorkspace.ScreenDesign original, boolean gitCheckout) {
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        android.widget.EditText path = screenField(fields, "Dart file path", existingPath == null ? "lib/screens/composed_screen.dart" : existingPath);
        path.setEnabled(existingPath == null);
        android.widget.EditText className = screenField(fields, "Widget class", original == null ? "ComposedScreen" : original.className);
        className.setEnabled(original == null);
        android.widget.EditText title = screenField(fields, "App bar title", original == null ? "Home" : original.title);
        android.widget.EditText background = screenField(fields, "Background (#RRGGBB, blank = theme)", original == null ? "" : original.background);
        android.widget.EditText padding = screenField(fields, "Screen padding (0–64)", original == null ? "16" : String.valueOf(original.padding));
        android.widget.EditText spacing = screenField(fields, "Widget spacing (0–64)", original == null ? "12" : String.valueOf(original.spacing));
        padding.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        spacing.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        android.widget.CheckBox interactive = new android.widget.CheckBox(this);
        interactive.setText("Interactive form: retain input and toggle values");
        interactive.setChecked(original == null || original.interactive);
        fields.addView(interactive);
        java.util.ArrayList<FlutterWorkspace.ScreenElement> elements = new java.util.ArrayList<>();
        if (original != null) elements.addAll(original.elements);
        android.widget.LinearLayout rows = new android.widget.LinearLayout(this);
        rows.setOrientation(android.widget.LinearLayout.VERTICAL);
        fields.addView(rows);
        android.widget.Button add = new android.widget.Button(this);
        add.setText("Add widget");
        fields.addView(add);
        Runnable refresh = () -> refreshComposerRows(rows, elements);
        android.widget.Button preview = new android.widget.Button(this);
        preview.setText("Preview layout (offline)");
        fields.addView(preview);
        preview.setOnClickListener(v -> {
            try {
                FlutterWorkspace.ScreenDesign design = new FlutterWorkspace.ScreenDesign(
                        className.getText().toString().trim(), title.getText().toString(),
                        background.getText().toString(), Integer.parseInt(padding.getText().toString().trim()),
                        Integer.parseInt(spacing.getText().toString().trim()),
                        new java.util.ArrayList<>(elements), interactive.isChecked());
                android.view.View content = FlutterDesignPreview.create(this, design);
                new MaterialAlertDialogBuilder(this).setTitle("Flutter layout preview")
                        .setView(content).setPositiveButton("Close", null).show();
            } catch (NumberFormatException e) {
                android.widget.Toast.makeText(this, "Enter valid padding and spacing numbers.", android.widget.Toast.LENGTH_LONG).show();
            } catch (java.io.IOException e) {
                android.widget.Toast.makeText(this, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            }
        });
        add.setOnClickListener(v -> {
            if (elements.size() >= 100) {
                android.widget.Toast.makeText(this, "Maximum 100 widgets", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            FlutterWorkspace.WidgetKind[] kinds = FlutterWorkspace.WidgetKind.values();
            String[] names = new String[kinds.length];
            for (int i = 0; i < kinds.length; i++) names[i] = widgetLabel(kinds[i]);
            new MaterialAlertDialogBuilder(this).setTitle("Add widget")
                    .setItems(names, (d, which) -> {
                        FlutterWorkspace.WidgetKind kind = kinds[which];
                        if (kind == FlutterWorkspace.WidgetKind.DIVIDER || kind == FlutterWorkspace.WidgetKind.SPACER || isGroupMarker(kind)) {
                            elements.add(new FlutterWorkspace.ScreenElement(kind, ""));
                            refresh.run();
                        } else if (kind == FlutterWorkspace.WidgetKind.ICON) {
                            String[] icons = {"home", "person", "settings", "search", "add", "check", "favorite", "shopping_cart", "phone", "email", "info", "star", "menu", "close"};
                            new MaterialAlertDialogBuilder(this).setTitle("Material icon")
                                    .setItems(icons, (di, ix) -> {
                                        elements.add(new FlutterWorkspace.ScreenElement(kind, icons[ix]));
                                        refresh.run();
                                    }).show();
                        } else {
                            editComposerLabel(kind, "", label -> {
                                elements.add(new FlutterWorkspace.ScreenElement(kind, label));
                                refresh.run();
                            });
                        }
                    }).show();
        });
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(fields);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Compose Flutter screen")
                .setMessage("Add, edit and reorder widgets. Close each Row or Column with End group. Interactive form mode generates local state and optional submit callbacks; connect callbacks in Dart.")
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Generate", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String relative = path.getText().toString().trim();
            String name = className.getText().toString().trim();
            String heading = title.getText().toString();
            java.util.List<FlutterWorkspace.ScreenElement> snapshot = new java.util.ArrayList<>(elements);
            FlutterWorkspace.ScreenDesign design;
            try {
                design = new FlutterWorkspace.ScreenDesign(name, heading, background.getText().toString(),
                        Integer.parseInt(padding.getText().toString().trim()),
                        Integer.parseInt(spacing.getText().toString().trim()), snapshot, interactive.isChecked());
                FlutterWorkspace.designSource(design);
            } catch (NumberFormatException e) {
                android.widget.Toast.makeText(this, "Enter valid padding and spacing numbers.", android.widget.Toast.LENGTH_LONG).show();
                return;
            } catch (java.io.IOException e) {
                android.widget.Toast.makeText(this, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            if (existingPath == null && !relative.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart")) {
                path.setError("Use a Dart file path under lib/");
                return;
            }
            dialog.dismiss();
            runWorking("Saving Flutter design…", () -> {
                if (gitCheckout) {
                    if (existingPath == null) GitSourceWorkspace.createDesign(archive, relative, design);
                    else GitSourceWorkspace.saveDesign(archive, existingPath, original, design);
                    main.post(() -> {
                        setWorking(false);
                        if (binding == null || isFinishing() || isDestroyed()) return;
                        openGitSource(archive);
                    });
                    return;
                }
                if (existingPath == null) FlutterWorkspace.createDesign(archive, relative, design);
                else FlutterWorkspace.saveDesign(archive, existingPath, original, design);
                FlutterWorkspace.Report info = FlutterWorkspace.inspect(archive);
                main.post(() -> {
                    setWorking(false);
                    if (binding == null || isFinishing() || isDestroyed()) return;
                    editDartFile(archive, existingPath == null ? info.root + relative : existingPath);
                });
            });
        }));
        refresh.run();
        dialog.show();
    }

    private boolean isGroupMarker(FlutterWorkspace.WidgetKind kind) {
        return kind == FlutterWorkspace.WidgetKind.ROW_START || kind == FlutterWorkspace.WidgetKind.COLUMN_START
                || kind == FlutterWorkspace.WidgetKind.GROUP_END;
    }

    private String widgetLabel(FlutterWorkspace.WidgetKind kind) {
        switch (kind) {
            case TEXT: return "Text";
            case BUTTON: return "Button";
            case INPUT: return "Text field";
            case DIVIDER: return "Divider";
            case SPACER: return "Space";
            case CARD: return "Card";
            case ROW_START: return "Begin Row";
            case COLUMN_START: return "Begin Column";
            case GROUP_END: return "End group";
            case ICON: return "Material icon";
            case SWITCH: return "Switch";
            case CHECKBOX: return "Checkbox";
            default: return kind.name();
        }
    }

    private void editComposerLabel(FlutterWorkspace.WidgetKind kind, String existing,
                                   java.util.function.Consumer<String> onSave) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setText(existing);
        input.setHint("Text or label");
        new MaterialAlertDialogBuilder(this).setTitle(widgetLabel(kind)).setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> onSave.accept(input.getText().toString())).show();
    }

    private void editComposerProperties(FlutterWorkspace.ScreenElement element,
                                          java.util.function.Consumer<FlutterWorkspace.ScreenElement> onSave) {
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        boolean text = element.kind != FlutterWorkspace.WidgetKind.SPACER
                && element.kind != FlutterWorkspace.WidgetKind.DIVIDER;
        boolean alignable = element.kind == FlutterWorkspace.WidgetKind.TEXT
                || element.kind == FlutterWorkspace.WidgetKind.BUTTON
                || element.kind == FlutterWorkspace.WidgetKind.CARD
                || element.kind == FlutterWorkspace.WidgetKind.ICON;
        android.widget.EditText label = screenField(fields,
                element.kind == FlutterWorkspace.WidgetKind.ICON ? "Material icon name" : "Text / label", element.label);
        label.setEnabled(text);
        android.widget.EditText color = screenField(fields,
                element.kind == FlutterWorkspace.WidgetKind.DIVIDER ? "Line color (#RRGGBB)" :
                element.kind == FlutterWorkspace.WidgetKind.ICON ? "Icon color (#RRGGBB)" : "Text color (#RRGGBB, blank = theme)",
                element.color);
        color.setEnabled(element.kind != FlutterWorkspace.WidgetKind.SPACER);
        android.widget.EditText size = screenField(fields,
                element.kind == FlutterWorkspace.WidgetKind.ICON ? "Icon size (8–96, 0 = theme)" : "Font size (8–96, 0 = theme)", String.valueOf(element.fontSize));
        size.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        size.setEnabled(text);
        android.widget.TextView alignLabel = new android.widget.TextView(this);
        alignLabel.setText("Alignment");
        fields.addView(alignLabel);
        android.widget.Spinner align = new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, new String[]{"Full width", "Start", "Center", "End"});
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        align.setAdapter(adapter);
        align.setSelection(element.alignment.ordinal());
        align.setEnabled(alignable);
        fields.addView(align);
        boolean isButton = element.kind == FlutterWorkspace.WidgetKind.BUTTON;
        android.widget.TextView actionLabel = new android.widget.TextView(this);
        actionLabel.setText("Button action (interactive form mode)");
        android.widget.Spinner action = new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> actionAdapter = new android.widget.ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, new String[]{"App callback", "Show message", "Reset form", "Open named route"});
        actionAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        action.setAdapter(actionAdapter);
        action.setSelection(element.action.ordinal());
        if (isButton) {
            fields.addView(actionLabel);
            fields.addView(action);
        }
        android.widget.EditText argument = screenField(fields, "Message or route (e.g. /settings)", element.actionArgument);
        if (!isButton) {
            fields.getChildAt(fields.getChildCount() - 2).setVisibility(android.view.View.GONE);
            argument.setVisibility(android.view.View.GONE);
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(fields);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(widgetLabel(element.kind) + " properties")
                .setView(scroll).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            int fontSize;
            try { fontSize = Integer.parseInt(size.getText().toString().trim()); }
            catch (NumberFormatException e) { size.setError("Enter a number."); return; }
            FlutterWorkspace.ButtonAction selectedAction = isButton
                    ? FlutterWorkspace.ButtonAction.values()[action.getSelectedItemPosition()] : FlutterWorkspace.ButtonAction.CALLBACK;
            String actionArgument = selectedAction == FlutterWorkspace.ButtonAction.MESSAGE || selectedAction == FlutterWorkspace.ButtonAction.NAVIGATE
                    ? argument.getText().toString().trim() : "";
            FlutterWorkspace.ScreenElement updated = new FlutterWorkspace.ScreenElement(element.kind,
                    label.getText().toString(), color.getText().toString(), fontSize,
                    FlutterWorkspace.ElementAlignment.values()[align.getSelectedItemPosition()], selectedAction, actionArgument);
            try {
                FlutterWorkspace.designSource(new FlutterWorkspace.ScreenDesign("PropertiesPreviewScreen", "", "", 16, 12,
                        java.util.Collections.singletonList(updated), true));
            } catch (java.io.IOException e) {
                android.widget.Toast.makeText(this, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            dialog.dismiss();
            onSave.accept(updated);
        }));
        dialog.show();
    }

    private void refreshComposerRows(android.widget.LinearLayout rows,
                                     java.util.ArrayList<FlutterWorkspace.ScreenElement> elements) {
        rows.removeAllViews();
        if (elements.isEmpty()) {
            android.widget.TextView empty = new android.widget.TextView(this);
            empty.setText("No widgets yet.");
            rows.addView(empty);
        }
        int depth = 0;
        for (int i = 0; i < elements.size(); i++) {
            final int index = i;
            FlutterWorkspace.ScreenElement element = elements.get(i);
            android.widget.LinearLayout row = new android.widget.LinearLayout(this);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.TextView label = new android.widget.TextView(this);
            label.setText(widgetLabel(element.kind) + (element.label.isEmpty() ? "" : ": " + element.label)
                    + (element.isStyled() ? " · Styled" : "") + (element.hasAction() ? " · " + element.action.name() : ""));
            if (element.kind == FlutterWorkspace.WidgetKind.GROUP_END) depth = Math.max(0, depth - 1);
            label.setPadding((int) (Math.min(depth, 4) * 10 * getResources().getDisplayMetrics().density), 0, 0, 0);
            if (element.kind == FlutterWorkspace.WidgetKind.ROW_START || element.kind == FlutterWorkspace.WidgetKind.COLUMN_START) depth++;
            label.setMaxLines(2);
            row.addView(label, new android.widget.LinearLayout.LayoutParams(0, -2, 1));
            label.setOnClickListener(v -> {
                if (isGroupMarker(element.kind)) return;
                editComposerProperties(element, value -> {
                    elements.set(index, value);
                    refreshComposerRows(rows, elements);
                });
            });
            android.widget.Button up = composerButton("↑", "Move up");
            up.setEnabled(index > 0);
            up.setOnClickListener(v -> {
                java.util.Collections.swap(elements, index, index - 1);
                refreshComposerRows(rows, elements);
            });
            row.addView(up);
            android.widget.Button down = composerButton("↓", "Move down");
            down.setEnabled(index < elements.size() - 1);
            down.setOnClickListener(v -> {
                java.util.Collections.swap(elements, index, index + 1);
                refreshComposerRows(rows, elements);
            });
            row.addView(down);
            android.widget.Button remove = composerButton("×", "Remove widget");
            remove.setOnClickListener(v -> {
                elements.remove(index);
                refreshComposerRows(rows, elements);
            });
            row.addView(remove);
            rows.addView(row);
        }
    }

    private android.widget.Button composerButton(String text, String description) {
        android.widget.Button button = new android.widget.Button(this);
        button.setText(text);
        button.setContentDescription(description);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        int width = (int) (48 * getResources().getDisplayMetrics().density);
        button.setLayoutParams(new android.widget.LinearLayout.LayoutParams(width, -2));
        return button;
    }

    private void createMaterialScreen(File archive) {
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        android.widget.EditText path = screenField(fields, "Dart file path", "lib/screens/home_screen.dart");
        android.widget.EditText className = screenField(fields, "Widget class", "HomeScreen");
        android.widget.EditText title = screenField(fields, "App bar title", "Home");
        android.widget.EditText body = screenField(fields, "Body text", "Welcome");
        android.widget.EditText button = screenField(fields, "Optional button label", "Continue");
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(fields);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Create Flutter Material screen")
                .setMessage("Creates a new Dart widget. The existing app entry point and navigation are not changed.")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String relative = path.getText().toString().trim();
            String name = className.getText().toString().trim();
            String screenTitle = title.getText().toString();
            String screenBody = body.getText().toString();
            String screenButton = button.getText().toString();
            try {
                FlutterWorkspace.materialScreenSource(name, screenTitle, screenBody, screenButton);
            } catch (java.io.IOException e) {
                className.setError(e.getMessage());
                return;
            }
            if (!relative.matches("lib/(?:[a-z][a-z0-9_]*/)*[a-z][a-z0-9_]*\\.dart")) {
                path.setError("Use a Dart file path under lib/");
                return;
            }
            dialog.dismiss();
            runWorking("Generating Flutter screen…", () -> {
                FlutterWorkspace.createMaterialScreen(archive, relative, name, screenTitle, screenBody, screenButton);
                FlutterWorkspace.Report info = FlutterWorkspace.inspect(archive);
                main.post(() -> {
                    setWorking(false);
                    if (binding == null || isFinishing() || isDestroyed()) return;
                    editDartFile(archive, info.root + relative);
                });
            });
        }));
        dialog.show();
    }

    private android.widget.EditText screenField(android.widget.LinearLayout fields, String label, String value) {
        android.widget.TextView caption = new android.widget.TextView(this);
        caption.setText(label);
        fields.addView(caption);
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(value);
        fields.addView(input);
        return input;
    }

    private void selectDartFile(File archive) {
        runWorking("Reading Dart sources…", () -> {
            FlutterWorkspace.Report flutter = FlutterWorkspace.inspect(archive);
            if (flutter == null) throw new java.io.IOException("Invalid Flutter workspace.");
            String[] paths = flutter.dartFiles.toArray(new String[0]);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this).setTitle("Dart files")
                        .setItems(paths, (d, i) -> editDartFile(archive, paths[i]))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private void prepareGitHubBuild(File archive) {
        new MaterialAlertDialogBuilder(this).setTitle("GitHub APK build")
                .setMessage("Add a manual GitHub Actions workflow to this project? It will not upload or execute code. Export the ZIP, place the Flutter project folder contents at the root of your GitHub repository, then run the workflow from Actions. Only build projects you trust; GitHub usage limits may apply.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Add workflow", (d, w) -> runWorking("Preparing GitHub build…", () -> {
                    FlutterWorkspace.addGitHubBuildWorkflow(archive);
                    main.post(() -> {
                        setWorking(false);
                        if (binding == null || isFinishing() || isDestroyed()) return;
                        new MaterialAlertDialogBuilder(this).setTitle("Build workflow added")
                                .setMessage("Export the project ZIP and upload its contents (including .github) to your GitHub repository root. In Actions, choose Sketchware Flutter debug APK and Run workflow. Download flutter-debug-apk from the successful run. This is a debug APK; no signing keys are needed.")
                                .setPositiveButton("OK", null).show();
                    });
                })).show();
    }

    private void createDartFile(File archive) {
        android.widget.EditText pathInput = new android.widget.EditText(this);
        pathInput.setSingleLine(true);
        pathInput.setText("lib/new_file.dart");
        new MaterialAlertDialogBuilder(this).setTitle("Create Dart file")
                .setMessage("Enter a path under lib/. Existing files will not be overwritten.")
                .setView(pathInput).setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (d, w) -> {
                    String relative = pathInput.getText().toString().trim();
                    runWorking("Creating Dart file…", () -> {
                        FlutterWorkspace.createDart(archive, relative, "// New Dart source\n");
                        FlutterWorkspace.Report info = FlutterWorkspace.inspect(archive);
                        String fullPath = info.root + relative;
                        main.post(() -> {
                            setWorking(false);
                            if (binding == null || isFinishing() || isDestroyed()) return;
                            editDartFile(archive, fullPath);
                        });
                    });
                }).show();
    }

    private void editDartFile(File archive, String path) {
        runWorking("Reading source…", () -> {
            boolean pubspec = path == null;
            String source = pubspec ? FlutterWorkspace.readPubspec(archive) : FlutterWorkspace.readDart(archive, path);
            main.post(() -> {
                setWorking(false);
                if (binding == null || isFinishing() || isDestroyed()) return;
                android.widget.EditText editor = new android.widget.EditText(this);
                editor.setTypeface(android.graphics.Typeface.MONOSPACE);
                editor.setTextSize(13);
                editor.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
                editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editor.setMinLines(12);
                editor.setMaxLines(20);
                editor.setText(source);
                new MaterialAlertDialogBuilder(this).setTitle(pubspec ? "pubspec.yaml" : path).setView(editor)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save", (d, w) -> {
                            String edited = editor.getText().toString();
                            runWorking("Saving project file…", () -> {
                                if (pubspec) FlutterWorkspace.writePubspec(archive, edited);
                                else FlutterWorkspace.writeDart(archive, path, edited);
                                main.post(() -> {
                                    setWorking(false);
                                    if (binding != null) binding.statusText.setText("Project file saved.");
                                    toast("Project file saved.");
                                });
                            });
                        }).show();
            });
        });
    }

    private void runWorking(String message, RunnableWithException job) {
        if (working) return;
        setWorking(true);
        updateStatus(message);
        io.execute(() -> {
            try {
                job.run();
            } catch (Exception e) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        setWorking(false);
                        return;
                    }
                    setWorking(false);
                    String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    if (binding != null) binding.statusText.setText("Could not prepare project.");
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("Project Preparation Failed")
                            .setMessage(msg)
                            .setPositiveButton("OK", null)
                            .show();
                });
            }
        });
    }

    private void setWorking(boolean active) {
        working = active;
        if (binding == null) return;
        binding.progress.setVisibility(active ? View.VISIBLE : View.GONE);
        binding.spinner.setVisibility(active ? View.VISIBLE : View.GONE);
        binding.loadingOverlay.setVisibility(active ? View.VISIBLE : View.GONE);
        binding.importButton.setEnabled(!active && sourceZip != null && (flutterReport != null || (report != null && report.valid)));
        binding.cloneButton.setEnabled(!active);
        if (active) {
            String message = "Working… Please keep this screen open.";
            binding.statusText.setText(message);
            binding.loadingOverlayText.setText(message);
        }
    }

    private void updateStatus(String text) {
        main.post(() -> {
            if (!isFinishing() && !isDestroyed() && binding != null) {
                binding.statusText.setText(text);
                binding.loadingOverlayText.setText(text);
            }
        });
    }

    private void copyDocumentTree(Uri treeUri, String documentId, File dest, TreeCopyState state, int depth) throws Exception {
        if (depth > 80) throw new java.io.IOException("Folder nesting is too deep; stopped for safety.");
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = getContentResolver().query(childrenUri, columns, null, null, null)) {
            if (cursor == null) throw new java.io.IOException("Could not list this folder. Try another file provider.");
            while (cursor.moveToNext()) {
                if (++state.entries > MAX_TREE_ENTRIES) throw new java.io.IOException("Folder contains too many entries (limit " + MAX_TREE_ENTRIES + ").");
                String id = cursor.getString(0);
                String name = safeName(cursor.getString(1));
                String mime = cursor.getString(2);
                if (name.isEmpty() || ".".equals(name) || "..".equals(name)) continue;
                boolean directory = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                if (directory && shouldSkipDirectory(name)) continue;
                Uri childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                File out = new File(dest, name);
                String base = dest.getCanonicalPath() + File.separator;
                if (!out.getCanonicalPath().startsWith(base)) throw new java.io.IOException("Unsafe path in selected folder.");
                if (directory) {
                    if (!out.mkdirs() && !out.isDirectory()) throw new java.io.IOException("Could not create folder " + name);
                    copyDocumentTree(treeUri, id, out, state, depth + 1);
                } else {
                    try (InputStream in = getContentResolver().openInputStream(childUri); OutputStream output = new FileOutputStream(out)) {
                        if (in == null) throw new java.io.IOException("Cannot read " + name);
                        state.bytes += copyStream(in, output, MAX_TREE_BYTES - state.bytes);
                    }
                    state.files++;
                }
            }
        }
    }

    private File zipDirectory(File folder, File zipFile) throws Exception {
        String root = folder.getCanonicalPath() + File.separator;
        byte[] buffer = new byte[16384];
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zipFile))) {
            List<File> files = new ArrayList<>();
            gatherFiles(folder, files);
            if (files.size() > MAX_TREE_ENTRIES) throw new java.io.IOException("Project contains too many files (limit " + MAX_TREE_ENTRIES + ").");
            long rawBytes = 0;
            for (File file : files) {
                long length = file.length();
                if (length < 0 || rawBytes > MAX_TREE_BYTES - length) throw new java.io.IOException("Project exceeds the 1 GB preparation limit.");
                rawBytes += length;
            }
            Collections.sort(files, (a, b) -> a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath()));
            for (File file : files) {
                String relative = file.getCanonicalPath().substring(root.length()).replace(File.separatorChar, '/');
                if (relative.isEmpty() || relative.startsWith("../")) continue;
                out.putNextEntry(new ZipEntry(relative));
                try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
                out.closeEntry();
            }
        }
        if (!zipFile.isFile() || zipFile.length() == 0) throw new java.io.IOException("Prepared project archive is empty.");
        return zipFile;
    }

    private void gatherFiles(File dir, List<File> files) throws java.io.IOException {
        File[] children = dir.listFiles();
        if (children == null) throw new java.io.IOException("Cannot read project directory " + dir.getName());
        for (File child : children) {
            if (child.isDirectory()) {
                if (!shouldSkipDirectory(child.getName())) gatherFiles(child, files);
            } else if (child.isFile()) {
                files.add(child);
            }
        }
    }

    private static boolean shouldSkipDirectory(String name) {
        for (String skip : SKIP_DIRS) if (skip.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static String safeName(String name) {
        return name == null ? "" : name.replace("/", "_").replace("\\", "_").replace(String.valueOf((char) 0), "").trim();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{"_display_name"}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0);
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "Project ZIP" : last;
    }

    private long copyStream(InputStream in, OutputStream out, long maxBytes) throws Exception {
        byte[] buffer = new byte[16384];
        long total = 0;
        int count;
        while ((count = in.read(buffer)) != -1) {
            total += count;
            if (total > maxBytes) throw new java.io.IOException("Project exceeds the 1 GB preparation limit.");
            out.write(buffer, 0, count);
        }
        return total;
    }

    private String value(TextInputEditText edit) {
        return edit == null || edit.getText() == null ? "" : edit.getText().toString().trim();
    }

    private int color(int attr) {
        return MaterialColors.getColor(getWindow().getDecorView(), attr);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onBackPressed() {
        if (working) {
            toast("Please wait for the current operation to finish.");
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onDestroy() {
        cancelled.set(true);
        io.shutdownNow();
        if (!working && sourceZip != null) deleteRecursively(sourceZip);
        if (pendingBuildDownload != null) pendingBuildDownload.delete();
        binding = null;
        super.onDestroy();
    }

    private static boolean deleteRecursively(File target) {
        if (target == null || !target.exists()) return true;
        boolean success = true;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children == null) {
                success = false;
            } else {
                for (File child : children) {
                    if (!deleteRecursively(child)) success = false;
                }
            }
        }
        if (target.exists() && !target.delete()) success = false;
        return success;
    }

    private interface RunnableWithException {
        void run() throws Exception;
    }

    private static final class TreeCopyState {
        int entries;
        int files;
        long bytes;
    }
}
