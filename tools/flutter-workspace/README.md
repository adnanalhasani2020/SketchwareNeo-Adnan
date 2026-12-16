# Flutter workspace (phase 1)

Flutter projects use a separate archive workspace; the Android/Java blocks importer is not used for detected Flutter packages.

## Usage
1. Open the Android Studio import screen and select a ZIP, folder or Git repository.
2. A standard Flutter pubspec containing `sdk: flutter` and Dart sources under `lib/` is detected.
3. Import Flutter workspace. It is saved in the app-private files directory.
4. Use the toolbar menu **Flutter workspaces** to open saved projects, edit an existing Dart file, create a new Dart file under lib/, generate a Material screen from a class name/title/body/optional button, edit pubspec.yaml (dependencies and assets manually), or export a ZIP named after the package through Android's document picker. The editor checks that the Flutter SDK declaration remains present; it does not validate all YAML or resolve packages.

A directly selected ZIP is copied byte-for-byte on import. Saving a Dart file recreates the ZIP (entry content for other files is retained, not necessarily archive metadata). Folder/Git imports use the existing preparation pipeline, which excludes build/cache directories and may not preserve all filesystem metadata. Projects in app-private storage are removed when the app is uninstalled; export backups first. No code is executed by the importer.

Limits: 1 GB archive/uncompressed size, 50,000 entries, 1 MB editable text file. Unrelated Flutter package roots are rejected rather than guessed. This initial detector handles the usual multiline pubspec syntax, not every YAML syntax or monorepo structure.

## GitHub build preparation
Use **Prepare GitHub APK build** to add a manual GitHub Actions workflow to the Flutter package. Export the archive and upload the contents of the package folder (including .github) to the root of a repository you control. Run the workflow manually to attempt a debug APK build. No automatic upload, SDK execution on the phone, or signed release build is provided. Use trusted projects only.

## Material screen generator
**Create Material screen** writes a new independent StatelessWidget under lib/. It does not overwrite existing files or change main.dart/navigation. Import the generated Dart file and use the widget as a route or home screen yourself. The optional button takes an onPressed callback; without one it is disabled. The screen generator is a form, not a live Flutter preview or drag-and-drop editor.

## Ordered widget composer
**Compose Flutter screen** adds Text, Button, TextField, Card, Divider and Spacer items to an ordered list. Tap text to edit, use arrows to reorder, or remove an item. Generate a separate scrollable Dart widget under lib/. Buttons use an optional indexed onAction callback; they are disabled if no callback is supplied. This is a list-based composer, not an interactive Flutter runtime or drag-and-drop canvas. Existing entry points and files are unchanged.

## Reopenable screen designs
New composed screens include versioned design metadata in a Dart comment. Choose **Reopen composed screen** and select the generated Dart file to edit its widgets, app-bar title, background color, screen padding and widget spacing. Reopening is only supported for unchanged files produced with this metadata; the designer refuses manually edited or stale source instead of overwriting it. Older screens and arbitrary imported Dart remain editable as code only. Background is optional #RRGGBB, padding and spacing range from 0 to 64 logical pixels. Export retains the metadata.

## Widget properties
Tap an item in the composer to edit its text, text color (#RRGGBB), font size (8–96, or 0 for theme default) and directional alignment (full width/start/center/end for text, buttons and cards). Text fields stay full width; dividers support line color; spacers have no text styling. Styled designs use v2 metadata, while unchanged v1 designs still reopen and can be upgraded without rewriting unrelated project files. Styles are generated into Dart; no live Flutter runtime is embedded.

## Nested layouts and additional widgets
Add Begin Row or Begin Column, then child widgets, then End group. The ordered editor indents nested items. Groups must be balanced, nonempty and at most eight levels deep. Row children use Expanded for bounded horizontal layouts. Material icons are selected from a supported list. Switch and checkbox tiles are disabled in static mode. Enable Interactive form to generate local state and callbacks. Layouts containing new widgets use v3 metadata; v1 and v2 remain supported. This is a structured list editor, not yet a drag-and-drop canvas.

## Interactive forms
Interactive form is enabled by default for new composed screens and can be enabled when reopening older designs. It generates a StatefulWidget, retains text field values and checkbox/switch states while the screen is mounted, and exposes optional onAction(int index) and onSubmit(int index, Map<int, String> inputs, Map<int, bool> toggles) callbacks. Each button is enabled only when at least one callback is supplied by the host app. Callback indices are zero-based positions in the design list, including group markers; reordering changes indices. The callbacks are Dart integration points, not visual blocks or database bindings. No persistent storage or network submission is implied. Interactive layouts use v4 metadata; v1–v3 remain compatible.

## Built-in button actions
In interactive form mode, tap a button in the composer and choose App callback, Show message, Reset form or Open named route. Message uses a SnackBar; reset clears local text and toggle state; navigation uses Navigator.pushNamed with a route such as /settings. The host application must register the named route before navigation can work. Built-in actions execute without host callbacks; callback actions still require application wiring. No database submission or arbitrary code execution is generated. Action designs use v5 metadata and older formats remain readable.

## App navigation entry
Choose **Generate app navigation**, assign distinct named routes to unchanged composer-generated screens, and select a start screen. Blank routes exclude screens. The generator checks that navigation buttons reference registered routes, creates a separate entry such as lib/sketchware_app.dart and never overwrites main.dart or an existing file. The generated MaterialApp registers `/` as the start screen and the selected named routes. Run with `flutter run -t lib/sketchware_app.dart` or build with `flutter build apk -t lib/sketchware_app.dart` using an installed Flutter SDK. App callback actions still need host wiring. New GitHub build templates accept the entry_point input (for example lib/sketchware_app.dart); default is lib/main.dart. Previously exported templates are not overwritten. Arbitrary imported Dart screens are not automatically discovered.

## Dart logic composer
Choose **Compose Dart logic** to create a new standalone numeric Dart function. Add, edit, reorder or delete Parameter, Variable, Set, Add, Subtract, Multiply, If greater, If equal, Else, Repeat and End blocks. Parameters must come first; variable declarations are restricted to the outer function. Operands are numeric literals or declared variables. Repeats and nesting are bounded. Enter a return variable or number and generate a new Dart file under lib/. The generated function can be imported and called from a Flutter callback manually. This is an ordered numeric block editor, not a general Dart parser, visual event-binding system or round-trip editor for arbitrary Dart source.

## Editable logic and extended arithmetic
New logic files contain versioned block metadata in a Dart comment. Choose **Reopen Dart logic** to edit and regenerate an unchanged saved logic file; stale or manually edited Dart is rejected rather than overwritten. Files generated before metadata support remain source-only. The block set now includes Divide, Remainder, If less, If not equal, If at least and If at most. Literal zero divisors are rejected, and variable divisors have a generated runtime zero check. Function inputs, variables and return values are still numeric. The saved block representation travels with the Dart file when exported.

## Typed logic
The editor supports numeric, String and bool parameters, variables and inferred return values. Text literals use single quotes around literal text (the generator escapes embedded quotes, dollar signs and backslashes); boolean literals are true and false. Join text, AND, OR, NOT and If true blocks are available. Assignment and equality check matching operand types; ordered comparisons and arithmetic require numbers. New typed blocks use v2 metadata, and previous numeric designs remain supported. Lists, maps, JSON and direct visual event binding are not yet implemented.

## Real Flutter runtime validation
The separate `Flutter runtime and debug APK` workflow creates a disposable trusted Flutter project on GitHub, generates screens and routes with the production Java engine, runs `flutter analyze` and widget tests, then builds a debug APK and uploads it as an artifact if successful. It never builds or uploads an imported user project automatically. The fixture is not the Sketchware host APK. GitHub Actions availability and SDK downloads are required; there is no local Flutter runtime embedded in Sketchware yet.

## Offline design preview
From the screen composer choose **Preview layout (offline)** to see an approximate Android-native rendering of the current unsaved Flutter design. It respects layout groups, background, padding, spacing and supported text styles; text entry and toggles can be tried locally, and built-in reset/message actions are simulated. Navigation displays the route name only. Material icon glyphs and platform styles are approximations. It never runs Dart, calls app callbacks, uploads project data or modifies the archive. This is not a Flutter runtime or hot reload.

## Flutter package manager
Choose **Manage Flutter packages** to list dependency declarations in a conventional two-space YAML block mapping, add hosted packages to dependencies or dev_dependencies, change simple version constraints, or remove a simple package. Comments and unrelated source lines are preserved; SDK, Git, local path, overrides and complex entries are protected. Complex YAML and removal of the final entry in a section require the existing source editor. This manager edits declarations only; it does not query pub.dev, validate package availability, resolve versions, modify Dart imports or download dependencies on the phone. `flutter pub get` runs on the configured build machine. Concurrent source changes are checked before saving.

## Persistent GitHub source workspaces
The importer toolbar now offers **GitHub source workspaces**, separate from ZIP workspaces and native Sketchware projects. Clone an HTTPS GitHub repository and optionally select a branch. Git history and the working checkout remain in private app storage. Edit supported tracked UTF-8 source files (Dart, Python, KV, YAML, TOML, JSON and other listed formats) up to 1 MB. Pull requires a clean worktree and uses fast-forward-only; diverged history is rejected. Commit requires author identity and message; push is a separate confirmed, non-force operation on the current branch. Tokens are supplied per operation, not persisted. The Flutter screen designer now opens unchanged generated screens in a working tree and saves directly to tracked Dart files. New designs are staged but not committed or pushed. Original main.dart and manually edited Dart sources remain protected. ZIP and Git workspaces share the same screen generator, Android preview and navigation entry generator. In a Git workspace choose Generate Flutter navigation to stage a separate lib/sketchware_app.dart entry without replacing main.dart. Commit and push, then select that entry point in the Flutter build dialog. Only unchanged composer-generated screens are supported. Submodules, Git LFS, conflict resolution and untracked file management are not implemented here.

Prepare Flutter APK build stages the existing manual workflow; Prepare Python Android APK build stages a manual Buildozer workflow using a direct Buildozer installation on Ubuntu 24.04 (Java 17, Python 3.11, Buildozer 1.5.0). Python requires a compatible project with root main.py and buildozer.spec, SDK license settings and supported dependencies. Commit and push the workflow, then run it through GitHub Actions (manual dispatch requires the workflow on the default branch). The app supports manual dispatch and artifact downloads from its GitHub build screen, with browser access to full logs. Neither build executes on the phone. No Python APK build has been verified by this feature's local tests.

## GitHub build control
Choose **Start or monitor GitHub build** in a source workspace, then Flutter or Python. Provide a token with Actions write and Contents read access to dispatch; listing runs and downloading private artifacts requires Actions read access. The app checks that the worktree is clean and the remote branch matches local HEAD before dispatch (the branch may still advance before GitHub starts the job). The workflow must already be registered on the repository default branch. The Flutter template accepts SDK version and entry point. Older workflow templates lacking these inputs need manual updating. Refresh lists the latest 20 workflow runs for the selected branch. Successful runs show available artifacts up to 1 GB, which can be saved as ZIP or as an APK when there is exactly one APK entry. Logs open in the browser. Download redirects receive no GitHub token, and APK extraction writes only to a fixed temporary path; this does not verify APK signatures or install apps. Tokens are not persisted. Downloads report progress in MB and percent and keep partial files in private cache. Retry the same artifact to resume with a fresh signed URL; if the server ignores Range and returns the complete file, restart safely. Cache eviction, expiry, or size mismatch can prevent resume. There is no automatic polling. The local toolchain runner is separate from remote builds.

## Python Android runtime validation
The separate Python Android runtime fixture workflow compiles the trusted sample's Python syntax and attempts a real ARM64 debug APK with Buildozer and Kivy. The previous third-party Docker action failed because its Ubuntu base lacked the OpenJDK PPA Release file; the workflow now installs Java, Python and Buildozer directly on Ubuntu 24.04. On success it uploads the APK as an artifact. This validates only the fixture, not arbitrary Python projects or the Android host app. See GitHub Actions for the actual build result.

## Experimental local toolchain runner
Choose **Local toolchain / build** in a Git source workspace. Enter an absolute executable path for Flutter, Python, Buildozer or Java, with optional Android SDK and JAVA_HOME directories. Version checks and explicit trusted-project Flutter/Buildozer builds run using argument arrays, not shell interpolation. Output is captured in a private log and the last 64 KB is displayed; the runner stops the immediate process on timeout, interruption or excessive logs. Child processes may not terminate with it. It requires a compatible preinstalled executable reachable by Sketchware's Android app process. The existing terminal emulator is not a complete Termux distribution, and this feature does not access another app's private files, download SDKs, install APKs or verify generated local APK output. Flutter and Buildozer Android host compatibility has not been demonstrated on a phone. GitHub remains the proven Flutter build route.

## Not implemented
- Flutter/Dart SDK installation, pub get, analyzer/LSP, run, hot reload or local APK/AAB/Web build.
- Drag-and-drop Flutter widget editor, reverse conversion of arbitrary Dart to blocks, project creation from templates, removing or renaming source files, full YAML validation and automatic dependency resolution.
- Full Android integration and device regression tests.

## JVM smoke test
From repository root (JDK 17):
```sh
OUT=$(mktemp -d)
javac -d "$OUT" app/src/main/java/mod/sketchlibx/flutter/FlutterWorkspace.java tools/flutter-workspace/FlutterWorkspaceTest.java
java -cp "$OUT" FlutterWorkspaceTest
rm -rf "$OUT"
```

## Evaluation candidates (not bundled)
- https://github.com/iqonic-design/flutter_viz — visual Flutter UI generation
- https://pub.dev/packages/fluttercanvas_core — Dart design model and source generator
- https://github.com/lycstar/flit — Android-hosted Flutter development toolchain reference

Review licenses, integration architecture, supported ABI and maintenance before incorporating any external implementation. Prefer a separate build service/toolchain adapter and a visual-design module rather than mixing these into the Java block compiler.
