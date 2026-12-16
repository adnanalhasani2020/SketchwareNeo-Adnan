import mod.sketchlibx.flutter.DartLogic;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import mod.sketchlibx.flutter.FlutterWorkspace;
import java.util.*;

public class DartLogicTest {
    private static DartLogic.Block b(DartLogic.Kind k, String t, String v) {
        return new DartLogic.Block(k, t, v);
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static void rejects(String name, String result, List<DartLogic.Block> blocks) throws Exception {
        try { DartLogic.generate(name, result, blocks); }
        catch (IOException expected) { return; }
        throw new AssertionError("Invalid logic accepted");
    }
    public static void main(String[] args) throws Exception {
        List<DartLogic.Block> program = Arrays.asList(
            b(DartLogic.Kind.PARAMETER, "price", ""),
            b(DartLogic.Kind.PARAMETER, "quantity", ""),
            b(DartLogic.Kind.VARIABLE, "total", "price"),
            b(DartLogic.Kind.MULTIPLY, "total", "quantity"),
            b(DartLogic.Kind.IF_GREATER, "total", "100"),
            b(DartLogic.Kind.SUBTRACT, "total", "10"),
            b(DartLogic.Kind.ELSE, "", ""),
            b(DartLogic.Kind.ADD, "total", "2"),
            b(DartLogic.Kind.END, "", ""),
            b(DartLogic.Kind.REPEAT, "", "3"),
            b(DartLogic.Kind.ADD, "total", "1"),
            b(DartLogic.Kind.END, "", "")
        );
        String code = DartLogic.generate("calculate", "total", program);
        check(code.startsWith("num calculate(num price, num quantity)"), "typed arguments");
        check(code.contains("  num total = price;") && code.contains("  total *= quantity;"), "numeric variables");
        check(code.contains("  if (total > 100) {\n    total -= 10;\n  } else {\n    total += 2;\n  }"), "condition");
        check(code.contains("for (var _i9 = 0; _i9 < 3; _i9++)"), "bounded loop");
        check(code.endsWith("  return total;\n}\n"), "return");
        rejects("class", "total", program);
        rejects("calculate", "missing", program);
        rejects("calculate", "total", program.subList(0, 6));
        rejects("calculate", "total", Arrays.asList(b(DartLogic.Kind.VARIABLE, "total", "1; print(9)")));
        rejects("calculate", "total", Arrays.asList(b(DartLogic.Kind.VARIABLE, "total", "1"),
            b(DartLogic.Kind.REPEAT, "", "1000"), b(DartLogic.Kind.REPEAT, "", "1000"),
            b(DartLogic.Kind.END, "", ""), b(DartLogic.Kind.END, "", "")));
        rejects("calculate", "total", Arrays.asList(b(DartLogic.Kind.VARIABLE, "total", "1"),
            b(DartLogic.Kind.IF_EQUAL, "total", "1"), b(DartLogic.Kind.VARIABLE, "local", "2"),
            b(DartLogic.Kind.END, "", "")));
        List<DartLogic.Block> extended = Arrays.asList(
            b(DartLogic.Kind.PARAMETER, "divisor", ""),
            b(DartLogic.Kind.VARIABLE, "total", "12"),
            b(DartLogic.Kind.DIVIDE, "total", "divisor"),
            b(DartLogic.Kind.MODULO, "total", "3"),
            b(DartLogic.Kind.IF_LESS, "total", "1"),
            b(DartLogic.Kind.SET, "total", "1"),
            b(DartLogic.Kind.ELSE, "", ""),
            b(DartLogic.Kind.IF_NOT_EQUAL, "total", "2"),
            b(DartLogic.Kind.ADD, "total", "1"),
            b(DartLogic.Kind.END, "", ""),
            b(DartLogic.Kind.END, "", ""),
            b(DartLogic.Kind.IF_AT_LEAST, "total", "4"),
            b(DartLogic.Kind.SUBTRACT, "total", "2"),
            b(DartLogic.Kind.END, "", ""),
            b(DartLogic.Kind.IF_AT_MOST, "total", "0"),
            b(DartLogic.Kind.SET, "total", "0"),
            b(DartLogic.Kind.END, "", ""));
        DartLogic.Program editable = new DartLogic.Program("calculate", "total", extended);
        String source = DartLogic.source(editable);
        check(source.contains("if (divisor == 0) { throw ArgumentError('Zero divisor'); }"), "runtime zero guard");
        check(source.contains("total /= divisor;") && source.contains("total %= 3;"), "division and modulo");
        check(source.contains("if (total < 1)") && source.contains("if (total != 2)")
            && source.contains("if (total >= 4)") && source.contains("if (total <= 0)"), "new comparisons");
        rejects("calculate", "total", Arrays.asList(b(DartLogic.Kind.VARIABLE, "total", "1"),
            b(DartLogic.Kind.DIVIDE, "total", "-0.0")));
        check(DartLogic.source(DartLogic.parse(source)).equals(source), "logic roundtrip");
        boolean edited = false;
        try { DartLogic.parse(source + "// manual edit\n"); }
        catch (IOException expected) { edited = true; }
        check(edited, "manual edit protected");
        Path folder = Files.createTempDirectory("logic-test");
        try {
            File archive = folder.resolve("project.zip").toFile();
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
                for (Map.Entry<String,String> e : Map.of("pubspec.yaml", "name: demo\ndependencies:\n  flutter:\n    sdk: flutter\n",
                        "lib/main.dart", "void main() {}").entrySet()) {
                    zip.putNextEntry(new ZipEntry(e.getKey()));
                    zip.write(e.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            DartLogic.create(archive, "lib/logic/calculate.dart", editable);
            DartLogic.Program original = DartLogic.read(archive, "lib/logic/calculate.dart");
            DartLogic.Program changed = new DartLogic.Program("calculate", "total", program);
            DartLogic.save(archive, "lib/logic/calculate.dart", original, changed);
            check(DartLogic.read(archive, "lib/logic/calculate.dart").blocks.size() == program.size(), "archive save and reopen");
            boolean stale = false;
            try { DartLogic.save(archive, "lib/logic/calculate.dart", original, editable); }
            catch (IOException expected) { stale = true; }
            check(stale, "stale editor rejected");
            check(FlutterWorkspace.readDart(archive, "lib/main.dart").equals("void main() {}"), "entry untouched");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(folder)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
            }
        }
        List<DartLogic.Block> typed = Arrays.asList(
            b(DartLogic.Kind.TEXT_PARAMETER, "name", ""),
            b(DartLogic.Kind.BOOL_PARAMETER, "active", ""),
            b(DartLogic.Kind.TEXT_VARIABLE, "message", "'مرحبا '"),
            b(DartLogic.Kind.BOOL_VARIABLE, "allowed", "true"),
            b(DartLogic.Kind.BOOL_AND, "allowed", "active"),
            b(DartLogic.Kind.IF_TRUE, "allowed", ""),
            b(DartLogic.Kind.CONCAT, "message", "name"),
            b(DartLogic.Kind.ELSE, "", ""),
            b(DartLogic.Kind.SET, "message", "'It's $5'"),
            b(DartLogic.Kind.END, "", ""));
        DartLogic.Program typedProgram = new DartLogic.Program("greet", "message", typed);
        String typedSource = DartLogic.source(typedProgram);
        check(typedSource.startsWith("// sketchware-dart-logic-v2: "), "typed metadata");
        check(typedSource.contains("String greet(String name, bool active)"), "typed parameters and return");
        check(typedSource.contains("allowed = allowed && active;") && typedSource.contains("if (allowed)"), "boolean blocks");
        check(typedSource.contains("message = message + name;") && typedSource.contains("message = 'It\\'s \\$5';"), "literal escaping");
        check(DartLogic.source(DartLogic.parse(typedSource)).equals(typedSource), "typed roundtrip");
        check(DartLogic.source(DartLogic.parse(source)).equals(source), "v1 unchanged");
        String boolCode = DartLogic.generate("isAllowed", "allowed", Arrays.asList(
            b(DartLogic.Kind.BOOL_VARIABLE, "allowed", "false"),
            b(DartLogic.Kind.BOOL_OR, "allowed", "true"),
            b(DartLogic.Kind.BOOL_NOT, "allowed", "")));
        check(boolCode.startsWith("bool isAllowed(") && boolCode.contains("allowed = !allowed;"), "boolean return and negation");
        rejects("badType", "text", Arrays.asList(b(DartLogic.Kind.TEXT_VARIABLE, "text", "123")));
        rejects("badType", "text", Arrays.asList(b(DartLogic.Kind.TEXT_VARIABLE, "text", "'hello'"),
            b(DartLogic.Kind.ADD, "text", "1")));
        rejects("badType", "flag", Arrays.asList(b(DartLogic.Kind.BOOL_VARIABLE, "flag", "true"),
            b(DartLogic.Kind.SET, "flag", "'false'")));
        System.out.println("Dart logic tests passed");
    }
}
