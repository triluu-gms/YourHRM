package vn.yourhrm.shared.expression;

import java.math.BigDecimal;
import java.util.List;

/** The untyped AST the parser builds; the {@link Compiler} types and compiles it. Internal. */
final class Ast {

    private Ast() {
    }

    sealed interface Node permits Num, Str, Bool, Ref, Call, Neg, Bin {
        Span span();
    }

    /** {@code integer}: written without a decimal point. */
    record Num(BigDecimal value, boolean integer, Span span) implements Node {
    }

    record Str(String value, Span span) implements Node {
    }

    record Bool(boolean value, Span span) implements Node {
    }

    /** A bare identifier, upper-cased. */
    record Ref(String name, Span span) implements Node {
    }

    /** A function call; {@code name} upper-cased. */
    record Call(String name, List<Node> args, Span span) implements Node {
        Call {
            args = List.copyOf(args);
        }
    }

    record Neg(Node operand, Span span) implements Node {
    }

    /** {@code op}: one of + - * / & = <> < <= > >=. */
    record Bin(String op, Node left, Node right, Span span) implements Node {
    }

    /** Node count; walks left-deep operator chains iteratively (a flat sum of 2,000 terms must not recurse). */
    static int count(Node n) {
        int total = 0;
        Node cur = n;
        while (cur instanceof Bin b) {
            total += 1 + count(b.right());
            cur = b.left();
        }
        return total + switch (cur) {
            case Call c -> 1 + c.args().stream().mapToInt(Ast::count).sum();
            case Neg g -> 1 + count(g.operand());
            default -> 1;
        };
    }

    /**
     * Nesting depth: calls and unary minus add a level, a binary operator does not, so a long flat sum
     * ({@code A + B + ... + Z}, 60 components) is not "deep". Parenthesis nesting is limited on the token stream
     * before parsing ({@link Parsing}); the AST size is limited by the node count.
     */
    static int depth(Node n) {
        int max = 0;
        Node cur = n;
        while (cur instanceof Bin b) {
            max = Math.max(max, depth(b.right()));
            cur = b.left();
        }
        return Math.max(max, switch (cur) {
            case Call c -> 1 + c.args().stream().mapToInt(Ast::depth).max().orElse(0);
            case Neg g -> 1 + depth(g.operand());
            default -> 1;
        });
    }
}
