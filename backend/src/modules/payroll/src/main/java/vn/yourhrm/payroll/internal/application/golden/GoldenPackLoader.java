package vn.yourhrm.payroll.internal.application.golden;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;
import vn.yourhrm.payroll.internal.application.run.RunCalculator;
import vn.yourhrm.payroll.internal.domain.golden.GoldenFormatException;
import vn.yourhrm.payroll.internal.domain.golden.GoldenPack;

/**
 * Loads the golden pack shipped with the payroll module (US-PAY-115): {@code vn/yourhrm/payroll/golden/pack.yaml} and
 * the files it lists. It ships in the application (not only in the tests) because the legal-pack publish check runs
 * it against a draft pack (US-PAY-120). YAML is read with only booleans and null resolved: numbers and dates stay text
 * and are parsed exactly, never through floating point (NFR-PAY-002).
 */
public final class GoldenPackLoader {

    /** Classpath root of the pack. */
    public static final String ROOT = "/vn/yourhrm/payroll/golden/";

    private GoldenPackLoader() {
    }

    /** The kernel version the runner compares scenario ranges with: {@code 1.0} of {@code pay-kernel/1.0+yfl/1}. */
    public static String kernelVersion() {
        String v = RunCalculator.CODE_VERSION;
        int slash = v.indexOf('/');
        int plus = v.indexOf('+');
        return v.substring(slash + 1, plus < 0 ? v.length() : plus);
    }

    public static GoldenPack load() {
        return GoldenPack.parse(read("pack.yaml"), GoldenPackLoader::read);
    }

    static Map<String, Object> read(String file) {
        if (file.contains("..")) {
            throw new GoldenFormatException("golden files stay inside the pack: " + file);
        }
        try (InputStream in = GoldenPackLoader.class.getResourceAsStream(ROOT + file)) {
            if (in == null) {
                throw new GoldenFormatException("golden file not found: " + file);
            }
            Object doc = yaml().load(in);
            if (!(doc instanceof Map<?, ?>)) {
                throw new GoldenFormatException(file + " is not a YAML mapping");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) doc;
            return m;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Yaml yaml() {
        LoaderOptions options = new LoaderOptions();
        Resolver resolver = new Resolver() {
            @Override
            protected void addImplicitResolvers() {
                addImplicitResolver(Tag.BOOL, Pattern.compile("^(?:true|True|TRUE|false|False|FALSE)$"), "tTfF");
                addImplicitResolver(Tag.NULL, NULL, "~nN\0");
                addImplicitResolver(Tag.NULL, EMPTY, null);
            }
        };
        return new Yaml(new SafeConstructor(options), new Representer(new DumperOptions()), new DumperOptions(),
                options, resolver);
    }
}
