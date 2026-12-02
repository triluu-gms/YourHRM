package vn.yourhrm.shared.expression;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Types the AST, checks references against the host catalog, collects dependencies and compiles to closures
 * (US-PAY-002/003/005/006). Collects every independent error; a node whose children failed is not checked again, so
 * one mistake gives one diagnostic. Internal.
 */
final class Compiler {

    /** A compiled node; {@code type} null when it failed. */
    private record Typed(YflType type, Eval eval) {
        static final Typed FAILED = new Typed(null, null);

        boolean failed() {
            return type == null;
        }
    }

    private final FunctionSet functions;
    private final ReferenceCatalog catalog;
    private final String languageVersion;
    private final Limits limits;
    private final List<Diagnostic> errors = new ArrayList<>();
    private final TreeSet<Dependency> dependencies = new TreeSet<>();

    private Compiler(FunctionSet functions, ReferenceCatalog catalog, String languageVersion, Limits limits) {
        this.functions = functions;
        this.catalog = catalog;
        this.languageVersion = languageVersion;
        this.limits = limits;
    }

    static CompileResult compile(String source, FunctionSet functions, ReferenceCatalog catalog, YflType expected,
            String languageVersion, Limits limits) {
        Parsing.Result parsed = Parsing.parse(source, limits);
        if (!parsed.errors().isEmpty()) {
            return new CompileResult(null, null, List.of(), parsed.errors());
        }
        Compiler c = new Compiler(functions, catalog, languageVersion, limits);
        Typed root = c.node(parsed.ast());
        if (!root.failed() && expected != null && !expected.accepts(root.type())) {
            c.errors.add(Messages.diagnostic("YFL-TYP-005", parsed.ast().span(), expected, root.type()));
        }
        List<Dependency> deps = List.copyOf(c.dependencies);
        if (!c.errors.isEmpty() || root.failed()) {
            return new CompileResult(null, root.type(), deps, c.errors);
        }
        YflType type = root.type();
        CompiledFormula formula = new CompiledFormula(root.eval(), type, deps, languageVersion, limits,
                Ast.count(parsed.ast()));
        return new CompileResult(formula, type, deps, List.of());
    }

    private Typed node(Ast.Node n) {
        return switch (n) {
            case Ast.Num num -> number(num);
            case Ast.Str s -> text(s);
            case Ast.Bool b -> constant(YflType.BOOLEAN, b.value(), b.span());
            case Ast.Ref r -> reference(r);
            case Ast.Call c -> call(c);
            case Ast.Neg g -> negate(g);
            case Ast.Bin b -> binary(b);
        };
    }

    private Typed number(Ast.Num n) {
        if (n.value().abs().compareTo(limits.maxMagnitude()) >= 0) {
            return fail("YFL-LIM-004", n.span(), n.value().toPlainString());
        }
        return constant(n.integer() ? YflType.INTEGER : YflType.DECIMAL, n.value(), n.span());
    }

    private Typed text(Ast.Str s) {
        if (s.value().length() > limits.maxTextLength()) {
            return fail("YFL-LIM-005", s.span(), s.value().length(), limits.maxTextLength());
        }
        return constant(YflType.TEXT, s.value(), s.span());
    }

    private static Typed constant(YflType type, Object value, Span span) {
        return new Typed(type, f -> {
            f.step();
            return value;
        });
    }

    private Typed reference(Ast.Ref r) {
        String target = functions.bareReference();
        if (target == null) {
            return fail("YFL-REF-003", r.span(), r.name());
        }
        return call(new Ast.Call(target, List.of(new Ast.Str(r.name(), r.span())), r.span()));
    }

    private Typed negate(Ast.Neg g) {
        Typed operand = node(g.operand());
        if (operand.failed()) {
            return Typed.FAILED;
        }
        if (!operand.type().numeric()) {
            return fail("YFL-TYP-008", g.span(), operand.type());
        }
        Eval e = operand.eval();
        return new Typed(operand.type(), guarded(g.span(), f -> Frame.num(e.eval(f)).negate()));
    }

    /** A typed binary operation on two evaluated operands. */
    private record Op(YflType type, BinaryFn fn) {
    }

    @FunctionalInterface
    private interface BinaryFn {
        Object apply(Frame f, Object left, Object right);
    }

    /** One operator of a chain: the operation, its right operand and where it is. */
    private record Step(BinaryFn fn, Eval right, Span span) {
    }

    /**
     * A left-deep operator chain ({@code A + B - C * D ...}, left-associative as in Excel) compiled to one loop:
     * walk the left spine iteratively, type each operator against the running type, and evaluate left to right. Same
     * result and order as nested closures, without one stack frame per operator (a 2,000-term sum must neither
     * overflow at compile time nor at run time).
     */
    private Typed binary(Ast.Bin top) {
        Deque<Ast.Bin> spine = new ArrayDeque<>();
        Ast.Node cur = top;
        while (cur instanceof Ast.Bin b) {
            spine.push(b);
            cur = b.left();
        }
        Typed first = node(cur);
        boolean failed = first.failed();
        YflType type = first.type();
        List<Step> steps = new ArrayList<>();
        while (!spine.isEmpty()) {
            Ast.Bin b = spine.pop();
            Typed right = node(b.right());
            if (failed || right.failed()) {
                failed = true;
                continue;
            }
            Op op = operation(b, type, right.type());
            if (op == null) {
                failed = true;
                continue;
            }
            steps.add(new Step(op.fn(), right.eval(), b.span()));
            type = op.type();
        }
        if (failed) {
            return Typed.FAILED;
        }
        Eval head = first.eval();
        Step[] chain = steps.toArray(Step[]::new);
        return new Typed(type, f -> {
            Object value = head.eval(f);
            for (Step s : chain) {
                f.step();
                try {
                    value = s.fn().apply(f, value, s.right().eval(f));
                } catch (EvaluationException e) {
                    throw e.at(s.span());
                }
            }
            return value;
        });
    }

    private Op operation(Ast.Bin b, YflType lt, YflType rt) {
        String op = b.op();
        switch (op) {
            case "+", "-", "*", "/" -> {
                if (!lt.numeric() || !rt.numeric()) {
                    fail("YFL-TYP-001", b.span(), op, lt, rt);
                    return null;
                }
                YflType type = op.equals("/") || lt == YflType.DECIMAL || rt == YflType.DECIMAL ? YflType.DECIMAL
                        : YflType.INTEGER;
                return new Op(type, (f, x, y) -> f.checked(arithmetic(op, Frame.num(x), Frame.num(y))));
            }
            case "&" -> {
                if (lt != YflType.TEXT || rt != YflType.TEXT) {
                    fail("YFL-TYP-001", b.span(), op, lt, rt);
                    return null;
                }
                return new Op(YflType.TEXT, (f, x, y) -> f.checked(Frame.text(x) + Frame.text(y)));
            }
            default -> {
                return comparison(b, op, lt, rt);
            }
        }
    }

    private static BigDecimal arithmetic(String op, BigDecimal x, BigDecimal y) {
        return switch (op) {
            case "+" -> x.add(y, Frame.MC);
            case "-" -> x.subtract(y, Frame.MC);
            case "*" -> x.multiply(y, Frame.MC);
            default -> {
                if (y.signum() == 0) {
                    throw Messages.calc("DIV_ZERO");
                }
                yield x.divide(y, Frame.MC);
            }
        };
    }

    private Op comparison(Ast.Bin b, String op, YflType lt, YflType rt) {
        boolean ordered = op.equals("<") || op.equals("<=") || op.equals(">") || op.equals(">=");
        boolean ok = (lt.numeric() && rt.numeric()) || (lt == YflType.DATE && rt == YflType.DATE)
                || (!ordered && lt == rt && (lt == YflType.TEXT || lt == YflType.BOOLEAN));
        if (!ok) {
            fail("YFL-TYP-001", b.span(), op, lt, rt);
            return null;
        }
        return new Op(YflType.BOOLEAN, (f, x, y) -> {
            int c = compare(Frame.notBlank(x), Frame.notBlank(y));
            return switch (op) {
                case "=" -> c == 0;
                case "<>" -> c != 0;
                case "<" -> c < 0;
                case "<=" -> c <= 0;
                case ">" -> c > 0;
                default -> c >= 0;
            };
        });
    }

    /** Equality-or-order of two non-blank values of comparable types; TEXT/BOOLEAN only equality matters. */
    static int compare(Object x, Object y) {
        if (x instanceof BigDecimal a && y instanceof BigDecimal b) {
            return a.compareTo(b);
        }
        if (x instanceof LocalDate a && y instanceof LocalDate b) {
            return a.compareTo(b);
        }
        return Objects.equals(x, y) ? 0 : 1;
    }

    private Typed call(Ast.Call c) {
        FunctionDef def = functions.get(c.name()).orElse(null);
        if (def == null) {
            return fail("YFL-REF-001", c.span(), c.name());
        }
        if (compareVersions(def.since(), languageVersion) > 0) {
            return fail("YFL-REF-004", c.span(), c.name(), languageVersion);
        }
        int n = c.args().size();
        if (n < def.minArgs() || n > def.maxArgs()) {
            return fail("YFL-TYP-002", c.span(), c.name(), def.arityText(), n);
        }
        boolean failed = false;
        Typed[] args = new Typed[n];
        YflType[] referenceTypes = new YflType[n];
        String[] literals = new String[n];
        for (int i = 0; i < n; i++) {
            Ast.Node arg = c.args().get(i);
            if (arg instanceof Ast.Str s) {
                literals[i] = s.value();
            }
            if (def.literalOnly(i) && literals[i] == null) {
                errors.add(Messages.diagnostic("YFL-TYP-004", arg.span(), c.name(), i + 1));
                failed = true;
                continue;
            }
            args[i] = node(arg);
            failed |= args[i].failed();
            FunctionDef.DependencyArg dep = def.dependency(i);
            if (dep != null && literals[i] != null) {
                var type = catalog.lookup(dep.kind(), literals[i]);
                dependencies.add(new Dependency(dep.kind(), literals[i]));
                if (type.isEmpty()) {
                    errors.add(Messages.diagnostic("YFL-REF-002", arg.span(),
                            new Messages.Localized(dep.labelVi(), dep.labelEn()), literals[i]));
                    failed = true;
                } else {
                    referenceTypes[i] = type.get();
                }
            }
        }
        if (failed) {
            return Typed.FAILED;
        }
        Site site = new Site(c, args, literals, referenceTypes);
        YflType type = def.signature().check(site);
        if (type == null || site.failed) {
            if (!site.failed) {
                throw new IllegalStateException(def.name() + " signature returned null without an error");
            }
            return Typed.FAILED;
        }
        Eval[] evals = new Eval[n];
        for (int i = 0; i < n; i++) {
            evals[i] = args[i].eval();
        }
        return new Typed(type, guarded(c.span(), body(def, evals)));
    }

    private static Eval body(FunctionDef def, Eval[] evals) {
        if (def.lazy() != null) {
            FunctionDef.LazyBody lazy = def.lazy();
            return f -> lazy.apply(f, evals);
        }
        FunctionDef.StrictBody strict = def.strict();
        boolean blankOk = def.acceptsBlank();
        return f -> {
            Object[] values = new Object[evals.length];
            for (int i = 0; i < evals.length; i++) {
                values[i] = evals[i].eval(f);
                if (values[i] == null && !blankOk) {
                    throw Messages.calc("BLANK_VALUE");
                }
            }
            return strict.apply(f, values);
        };
    }

    /** Counts the step and places any calculation error at {@code span}. */
    private static Eval guarded(Span span, Eval inner) {
        return f -> {
            f.step();
            try {
                return inner.eval(f);
            } catch (EvaluationException e) {
                throw e.at(span);
            }
        };
    }

    private Typed fail(String code, Span span, Object... args) {
        errors.add(Messages.diagnostic(code, span, args));
        return Typed.FAILED;
    }

    /** "1.0" vs "1.2": numeric per part. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? Integer.parseInt(x[i]) : 0;
            int yi = i < y.length ? Integer.parseInt(y[i]) : 0;
            if (xi != yi) {
                return Integer.compare(xi, yi);
            }
        }
        return 0;
    }

    private final class Site implements CallSite {
        private final Ast.Call call;
        private final Typed[] args;
        private final String[] literals;
        private final YflType[] referenceTypes;
        private boolean failed;

        Site(Ast.Call call, Typed[] args, String[] literals, YflType[] referenceTypes) {
            this.call = call;
            this.args = args;
            this.literals = literals;
            this.referenceTypes = referenceTypes;
        }

        @Override
        public String function() {
            return call.name();
        }

        @Override
        public int argCount() {
            return args.length;
        }

        @Override
        public YflType argType(int index) {
            return args[index].type();
        }

        @Override
        public String literal(int index) {
            return literals[index];
        }

        @Override
        public YflType referenceType(int index) {
            return referenceTypes[index];
        }

        @Override
        public List<YflType> referenceParameters(int index) {
            FunctionDef.DependencyArg dep = functions.get(call.name()).map(d -> d.dependency(index)).orElse(null);
            return dep == null || literals[index] == null ? List.of()
                    : catalog.parameters(dep.kind(), literals[index]);
        }

        @Override
        public void error(int index, String code, Object... messageArgs) {
            Span at = index >= 0 && index < call.args().size() ? call.args().get(index).span() : call.span();
            errors.add(Messages.diagnostic(code, at, messageArgs));
            failed = true;
        }
    }
}
