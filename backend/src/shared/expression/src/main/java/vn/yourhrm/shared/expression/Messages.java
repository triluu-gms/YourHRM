package vn.yourhrm.shared.expression;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * The vi/en texts of the YFL codes ({@code messages_vi/en.properties}, UTF-8). Arguments are substituted per language:
 * a {@link YflType} becomes its label, a {@link Localized} its text in that language, anything else
 * {@link String#valueOf}. Plain substitution of {@code {n}}, no {@code MessageFormat} (no locale-dependent formatting).
 */
public final class Messages {

    /** A message in both languages. */
    public record Text(String vi, String en) {
    }

    /** An argument that reads differently per language (for example a reference-kind label). */
    public record Localized(String vi, String en) {
    }

    private static final Properties VI = load("messages_vi.properties");
    private static final Properties EN = load("messages_en.properties");

    private Messages() {
    }

    public static Text text(String code, Object... args) {
        return new Text(render(VI, code, true, args), render(EN, code, false, args));
    }

    /** A calculation error with the YFL text of {@code code}. */
    public static EvaluationException calc(String code, Object... args) {
        Text t = text(code, args);
        return new EvaluationException(code, Arrays.stream(args).map(String::valueOf).toList(), t.vi(), t.en(), null);
    }

    static Diagnostic diagnostic(String code, Span span, Object... args) {
        Text t = text(code, args);
        return new Diagnostic(code, span, t.vi(), t.en());
    }

    static List<String> codes(boolean vi) {
        return (vi ? VI : EN).stringPropertyNames().stream().sorted().toList();
    }

    private static String render(Properties bundle, String code, boolean vi, Object... args) {
        String s = bundle.getProperty(code, code);
        for (int i = 0; i < args.length; i++) {
            s = s.replace("{" + i + "}", arg(bundle, vi, args[i]));
        }
        return s;
    }

    private static String arg(Properties bundle, boolean vi, Object a) {
        if (a instanceof YflType t) {
            return bundle.getProperty("TYPE." + t.name(), t.name());
        }
        if (a instanceof Localized l) {
            return vi ? l.vi() : l.en();
        }
        return String.valueOf(a);
    }

    private static Properties load(String name) {
        Properties p = new Properties();
        try (InputStream in = Messages.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("missing " + name);
            }
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return p;
    }
}
