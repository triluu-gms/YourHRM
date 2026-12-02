package vn.yourhrm.shared.expression;

/**
 * A compile-time finding: a stable code ({@code YFL-SYN-*} syntax, {@code YFL-TYP-*} type, {@code YFL-REF-*}
 * reference, {@code YFL-LIM-*} limit), where it is, and the message in Vietnamese and English.
 */
public record Diagnostic(String code, Span span, String messageVi, String messageEn) {

    public String category() {
        return switch (code.length() >= 7 ? code.substring(4, 7) : "") {
            case "SYN" -> "SYNTAX";
            case "TYP" -> "TYPE";
            case "REF" -> "REFERENCE";
            case "LIM" -> "LIMIT";
            default -> "OTHER";
        };
    }
}
