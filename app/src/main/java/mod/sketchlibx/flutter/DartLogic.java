package mod.sketchlibx.flutter;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Small typed Dart logic generator. No arbitrary source fragments are accepted. */
public final class DartLogic {
    private DartLogic() {}
    public enum Kind { PARAMETER, VARIABLE, SET, ADD, SUBTRACT, MULTIPLY, IF_GREATER, IF_EQUAL, ELSE, REPEAT, END }
    public static final class Block {
        public final Kind kind;
        public final String target, value;
        public Block(Kind kind, String target, String value) {
            this.kind = Objects.requireNonNull(kind);
            this.target = target == null ? "" : target.trim();
            this.value = value == null ? "" : value.trim();
        }
    }
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-zA-Z0-9_]{0,63}");
    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]{0,11})(?:\\.[0-9]{1,8})?");
    private static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
            "abstract","as","assert","async","await","base","break","case","catch","class","const","continue",
            "covariant","default","deferred","do","dynamic","else","enum","export","extends","extension",
            "external","factory","false","final","finally","for","function","get","hide","if","implements",
            "import","in","interface","is","late","library","mixin","new","null","of","on","operator","part",
            "required","rethrow","return","sealed","set","show","static","super","switch","sync","this","throw",
            "true","try","typedef","var","void","when","while","with","yield","num","int","double","bool","main"));
    private static void identifier(String name) throws IOException {
        if (name == null || !IDENTIFIER.matcher(name).matches() || RESERVED.contains(name))
            throw new IOException("Use a non-reserved lowerCamelCase identifier: " + name);
    }
    private static String operand(String value, Set<String> variables) throws IOException {
        if (NUMBER.matcher(value).matches()) return value;
        if (variables.contains(value)) return value;
        throw new IOException("Use a number or a declared variable: " + value);
    }
    private static final class Frame {
        final Kind kind;
        final long repeatFactor;
        boolean hasElse;
        Frame(Kind kind, long repeatFactor) { this.kind = kind; this.repeatFactor = repeatFactor; }
    }
    private static void line(StringBuilder code, int depth, String text) {
        for (int i = 0; i < depth; i++) code.append("  ");
        code.append(text).append('\n');
    }
    public static String generate(String functionName, String result, List<Block> blocks) throws IOException {
        identifier(functionName);
        if (blocks == null || blocks.isEmpty() || blocks.size() > 100)
            throw new IOException("Add 1–100 logic blocks.");
        Set<String> variables = new LinkedHashSet<>();
        List<String> parameters = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        Deque<Frame> frames = new ArrayDeque<>();
        boolean parametersClosed = false;
        long repeatProduct = 1;
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            int depth = frames.size() + 1;
            switch (b.kind) {
                case PARAMETER:
                    if (parametersClosed || !b.value.isEmpty()) throw new IOException("Parameters must come first and have no value.");
                    identifier(b.target);
                    if (b.target.equals(functionName) || !variables.add(b.target)) throw new IOException("Duplicate variable: " + b.target);
                    parameters.add("num " + b.target);
                    break;
                case VARIABLE:
                    parametersClosed = true;
                    if (!frames.isEmpty()) throw new IOException("Declare variables outside conditions and loops.");
                    identifier(b.target);
                    if (b.target.equals(functionName) || variables.contains(b.target)) throw new IOException("Duplicate variable: " + b.target);
                    String initial = operand(b.value, variables);
                    variables.add(b.target);
                    line(body, depth, "num " + b.target + " = " + initial + ";");
                    break;
                case SET: case ADD: case SUBTRACT: case MULTIPLY:
                    parametersClosed = true;
                    if (!variables.contains(b.target)) throw new IOException("Undeclared variable: " + b.target);
                    String op = b.kind == Kind.SET ? "=" : b.kind == Kind.ADD ? "+=" : b.kind == Kind.SUBTRACT ? "-=" : "*=";
                    line(body, depth, b.target + " " + op + " " + operand(b.value, variables) + ";");
                    break;
                case IF_GREATER: case IF_EQUAL:
                    parametersClosed = true;
                    if (frames.size() >= 6) throw new IOException("Maximum block nesting is 6.");
                    line(body, depth, "if (" + operand(b.target, variables)
                            + (b.kind == Kind.IF_GREATER ? " > " : " == ") + operand(b.value, variables) + ") {");
                    frames.push(new Frame(b.kind, 1));
                    break;
                case ELSE:
                    if (!b.target.isEmpty() || !b.value.isEmpty() || frames.isEmpty()
                            || (frames.peek().kind != Kind.IF_GREATER && frames.peek().kind != Kind.IF_EQUAL)
                            || frames.peek().hasElse) throw new IOException("Else must follow an open condition, once.");
                    frames.peek().hasElse = true;
                    line(body, depth - 1, "} else {");
                    break;
                case REPEAT:
                    parametersClosed = true;
                    if (!b.target.isEmpty() || !b.value.matches("0|[1-9][0-9]{0,3}"))
                        throw new IOException("Repeat takes a whole number in Value only.");
                    int count = Integer.parseInt(b.value);
                    long factor = Math.max(1, count);
                    if (count > 1000 || frames.size() >= 6 || repeatProduct * factor > 10000)
                        throw new IOException("Loop count or nested loop limit exceeded.");
                    repeatProduct *= factor;
                    line(body, depth, "for (var _i" + i + " = 0; _i" + i + " < " + count + "; _i" + i + "++) {");
                    frames.push(new Frame(b.kind, factor));
                    break;
                case END:
                    if (!b.target.isEmpty() || !b.value.isEmpty() || frames.isEmpty()) throw new IOException("End must close an open condition or loop.");
                    repeatProduct /= frames.pop().repeatFactor;
                    line(body, depth - 1, "}");
                    break;
            }
        }
        if (!frames.isEmpty()) throw new IOException("Close every condition and loop with End.");
        if (variables.isEmpty()) throw new IOException("Declare at least one parameter or variable.");
        line(body, 1, "return " + operand(result == null ? "" : result.trim(), variables) + ";");
        return "num " + functionName + "(" + String.join(", ", parameters) + ") {\n" + body + "}\n";
    }
}
