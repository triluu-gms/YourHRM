package vn.yourhrm.payroll.internal.domain.formula;

import java.util.ArrayList;
import java.util.List;

/**
 * Line diff of two formula texts (BR-PAY-006, version history with compare): the longest common subsequence of their
 * lines, as a list of EQUAL / REMOVED / ADDED lines in reading order with their line numbers in the old and the new
 * text. Pure and deterministic. Formulas are short (YFL node budget), so the quadratic table is fine; texts over
 * {@link #MAX_LINES} lines are compared as one block.
 */
public final class FormulaDiff {

    public static final int MAX_LINES = 2000;

    public enum Op {
        EQUAL, REMOVED, ADDED
    }

    /** @param oldLine 1-based line in the old text (null for ADDED), {@code newLine} likewise for REMOVED */
    public record Line(Op op, Integer oldLine, Integer newLine, String text) {
    }

    public record Result(List<Line> lines, int added, int removed, boolean identical) {
    }

    private FormulaDiff() {
    }

    public static Result diff(String oldText, String newText) {
        String[] a = split(oldText);
        String[] b = split(newText);
        List<Line> out = new ArrayList<>();
        if (a.length > MAX_LINES || b.length > MAX_LINES) {
            for (int i = 0; i < a.length; i++) {
                out.add(new Line(Op.REMOVED, i + 1, null, a[i]));
            }
            for (int j = 0; j < b.length; j++) {
                out.add(new Line(Op.ADDED, null, j + 1, b[j]));
            }
            return result(out);
        }
        int[][] lcs = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--) {
            for (int j = b.length - 1; j >= 0; j--) {
                lcs[i][j] = a[i].equals(b[j]) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        int i = 0;
        int j = 0;
        while (i < a.length && j < b.length) {
            if (a[i].equals(b[j])) {
                out.add(new Line(Op.EQUAL, i + 1, j + 1, a[i]));
                i++;
                j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                out.add(new Line(Op.REMOVED, i + 1, null, a[i]));
                i++;
            } else {
                out.add(new Line(Op.ADDED, null, j + 1, b[j]));
                j++;
            }
        }
        for (; i < a.length; i++) {
            out.add(new Line(Op.REMOVED, i + 1, null, a[i]));
        }
        for (; j < b.length; j++) {
            out.add(new Line(Op.ADDED, null, j + 1, b[j]));
        }
        return result(out);
    }

    private static Result result(List<Line> out) {
        int added = (int) out.stream().filter(l -> l.op() == Op.ADDED).count();
        int removed = (int) out.stream().filter(l -> l.op() == Op.REMOVED).count();
        return new Result(List.copyOf(out), added, removed, added == 0 && removed == 0);
    }

    private static String[] split(String text) {
        if (text == null || text.isEmpty()) {
            return new String[0];
        }
        String t = text.replace("\r\n", "\n").replace('\r', '\n');
        if (t.endsWith("\n")) {
            t = t.substring(0, t.length() - 1);
        }
        return t.split("\n", -1);
    }
}
