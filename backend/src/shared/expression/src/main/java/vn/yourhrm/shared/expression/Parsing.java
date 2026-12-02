package vn.yourhrm.shared.expression;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.TerminalNode;
import vn.yourhrm.shared.expression.internal.grammar.YflBaseVisitor;
import vn.yourhrm.shared.expression.internal.grammar.YflLexer;
import vn.yourhrm.shared.expression.internal.grammar.YflParser;

/**
 * Source text to {@link Ast} (US-PAY-001). Order of checks: empty, length, lexical problems (unknown character,
 * unclosed text, ";" per decision P9-02), nesting depth on the token stream (before the recursive parser runs, so
 * hostile nesting cannot exhaust the stack), parse (first syntax error only; later ones are usually echoes), then AST
 * size and depth. ANTLR's own English messages are never shown: each problem maps to a stable code with vi/en text.
 */
final class Parsing {

    record Result(Ast.Node ast, List<Diagnostic> errors) {
    }

    private Parsing() {
    }

    static Result parse(String source, Limits limits) {
        if (source == null || source.isBlank()) {
            return fail(Messages.diagnostic("YFL-SYN-006", Span.NONE));
        }
        if (source.length() > limits.maxSourceLength()) {
            return fail(Messages.diagnostic("YFL-LIM-001", Span.NONE, source.length(), limits.maxSourceLength()));
        }
        YflLexer lexer = new YflLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        List<? extends Token> tokens = lexer.getAllTokens();

        Diagnostic lexical = lexical(tokens);
        if (lexical != null) {
            return fail(lexical);
        }
        Diagnostic nesting = nesting(tokens, limits);
        if (nesting != null) {
            return fail(nesting);
        }

        lexer.reset();
        YflParser parser = new YflParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        FirstError listener = new FirstError(tokens);
        parser.addErrorListener(listener);
        YflParser.FormulaContext tree;
        try {
            tree = parser.formula();
        } catch (StackOverflowError e) {
            return fail(Messages.diagnostic("YFL-LIM-003", Span.NONE, limits.maxDepth()));
        }
        if (listener.error != null) {
            return fail(listener.error);
        }

        Ast.Node ast = new Builder().visit(tree.expr());
        int nodes = Ast.count(ast);
        if (nodes > limits.maxNodes()) {
            return fail(Messages.diagnostic("YFL-LIM-002", Span.NONE, nodes, limits.maxNodes()));
        }
        if (Ast.depth(ast) > limits.maxDepth()) {
            return fail(Messages.diagnostic("YFL-LIM-003", Span.NONE, limits.maxDepth()));
        }
        return new Result(ast, List.of());
    }

    private static Result fail(Diagnostic d) {
        return new Result(null, List.of(d));
    }

    private static Diagnostic lexical(List<? extends Token> tokens) {
        for (Token t : tokens) {
            if (t.getType() == YflLexer.SEMI) {
                return Messages.diagnostic("YFL-SYN-004", span(t));
            }
            if (t.getType() == YflLexer.UNKNOWN) {
                return "\"".equals(t.getText()) ? Messages.diagnostic("YFL-SYN-007", span(t))
                        : Messages.diagnostic("YFL-SYN-003", span(t), t.getText());
            }
        }
        return null;
    }

    /** Parenthesis depth and runs of unary minus, both of which recurse in the parser. */
    private static Diagnostic nesting(List<? extends Token> tokens, Limits limits) {
        int depth = 0;
        int minusRun = 0;
        for (Token t : tokens) {
            switch (t.getType()) {
                case YflLexer.LPAREN -> depth++;
                case YflLexer.RPAREN -> depth--;
                default -> {
                }
            }
            minusRun = t.getType() == YflLexer.MINUS ? minusRun + 1 : 0;
            if (depth > limits.maxDepth() || minusRun > limits.maxDepth()) {
                return Messages.diagnostic("YFL-LIM-003", span(t), limits.maxDepth());
            }
        }
        return null;
    }

    static Span span(Token t) {
        int length = t.getStopIndex() >= t.getStartIndex() ? t.getStopIndex() - t.getStartIndex() + 1 : 0;
        return new Span(t.getLine(), t.getCharPositionInLine() + 1, Math.max(t.getStartIndex(), 0), length);
    }

    static Span span(ParserRuleContext ctx) {
        Token start = ctx.getStart();
        Token stop = ctx.getStop() == null ? start : ctx.getStop();
        int length = Math.max(stop.getStopIndex() - start.getStartIndex() + 1, 0);
        return new Span(start.getLine(), start.getCharPositionInLine() + 1, start.getStartIndex(), length);
    }

    /** Keeps the first syntax error, as a coded diagnostic. */
    private static final class FirstError extends BaseErrorListener {
        private final List<? extends Token> tokens;
        private Diagnostic error;

        FirstError(List<? extends Token> tokens) {
            this.tokens = tokens;
        }

        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int column,
                String msg, RecognitionException e) {
            if (error != null) {
                return;
            }
            Token t = offendingSymbol instanceof Token tok ? tok : null;
            if (t == null || t.getType() == Token.EOF) {
                long open = tokens.stream().filter(x -> x.getType() == YflLexer.LPAREN).count();
                long close = tokens.stream().filter(x -> x.getType() == YflLexer.RPAREN).count();
                Token last = tokens.isEmpty() ? null : tokens.get(tokens.size() - 1);
                Span at = last == null ? Span.NONE : span(last);
                error = open > close ? Messages.diagnostic("YFL-SYN-005", at)
                        : Messages.diagnostic("YFL-SYN-002", at, last == null ? "" : last.getText());
                return;
            }
            error = Messages.diagnostic("YFL-SYN-001", span(t), t.getText());
        }
    }

    /** Parse tree to AST. */
    private static final class Builder extends YflBaseVisitor<Ast.Node> {

        @Override
        public Ast.Node visitNegate(YflParser.NegateContext ctx) {
            return new Ast.Neg(visit(ctx.expr()), span(ctx));
        }

        @Override
        public Ast.Node visitMultiplicative(YflParser.MultiplicativeContext ctx) {
            return chain(ctx);
        }

        @Override
        public Ast.Node visitAdditive(YflParser.AdditiveContext ctx) {
            return chain(ctx);
        }

        @Override
        public Ast.Node visitConcat(YflParser.ConcatContext ctx) {
            return chain(ctx);
        }

        @Override
        public Ast.Node visitComparison(YflParser.ComparisonContext ctx) {
            return chain(ctx);
        }

        /**
         * A left-deep operator chain ({@code A + B + C ...}) built iteratively: walk down the left spine, then fold
         * back up. Recursing per operator would overflow the stack on a long flat sum.
         */
        private Ast.Node chain(YflParser.ExprContext top) {
            Deque<YflParser.ExprContext> spine = new ArrayDeque<>();
            YflParser.ExprContext cur = top;
            while (operator(cur) != null) {
                spine.push(cur);
                cur = cur.getRuleContext(YflParser.ExprContext.class, 0);
            }
            Ast.Node acc = visit(cur);
            while (!spine.isEmpty()) {
                YflParser.ExprContext c = spine.pop();
                acc = new Ast.Bin(operator(c), acc, visit(c.getRuleContext(YflParser.ExprContext.class, 1)), span(c));
            }
            return acc;
        }

        private static String operator(YflParser.ExprContext ctx) {
            return switch (ctx) {
                case YflParser.MultiplicativeContext m -> m.op.getText();
                case YflParser.AdditiveContext a -> a.op.getText();
                case YflParser.ComparisonContext c -> c.op.getText();
                case YflParser.ConcatContext c -> "&";
                default -> null;
            };
        }

        @Override
        public Ast.Node visitAtom(YflParser.AtomContext ctx) {
            return visit(ctx.primary());
        }

        @Override
        public Ast.Node visitNumberLiteral(YflParser.NumberLiteralContext ctx) {
            String text = ctx.NUMBER().getText();
            return new Ast.Num(new BigDecimal(text), text.indexOf('.') < 0, span(ctx));
        }

        @Override
        public Ast.Node visitStringLiteral(YflParser.StringLiteralContext ctx) {
            String raw = ctx.STRING().getText();
            return new Ast.Str(raw.substring(1, raw.length() - 1).replace("\"\"", "\""), span(ctx));
        }

        @Override
        public Ast.Node visitBooleanLiteral(YflParser.BooleanLiteralContext ctx) {
            return new Ast.Bool(ctx.TRUE() != null, span(ctx));
        }

        @Override
        public Ast.Node visitCall(YflParser.CallContext ctx) {
            List<Ast.Node> args = new ArrayList<>();
            ctx.expr().forEach(e -> args.add(visit(e)));
            return new Ast.Call(upper(ctx.IDENT()), args, span(ctx));
        }

        @Override
        public Ast.Node visitReference(YflParser.ReferenceContext ctx) {
            return new Ast.Ref(upper(ctx.IDENT()), span(ctx));
        }

        @Override
        public Ast.Node visitParens(YflParser.ParensContext ctx) {
            return visit(ctx.expr());
        }

        private static String upper(TerminalNode n) {
            return n.getText().toUpperCase(Locale.ROOT);
        }
    }
}
