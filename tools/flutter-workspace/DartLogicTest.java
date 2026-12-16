import mod.sketchlibx.flutter.DartLogic;
import java.io.IOException;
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
        System.out.println("Dart logic tests passed");
    }
}
