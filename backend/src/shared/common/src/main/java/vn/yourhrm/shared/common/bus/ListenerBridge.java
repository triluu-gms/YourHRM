package vn.yourhrm.shared.common.bus;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Puts an existing in-process listener on the Phase-1 event bus as a safety net (ADR-0004 rev. 2, ADR-0028). Modules
 * write every domain event to their outbox AND publish it in-process; the in-process {@code AFTER_COMMIT} listener is
 * fast but is lost when the instance dies between commit and listener, and a failing handler is only parked as FAILED.
 * The bridge subscribes the same listener, under the SAME consumer name as its inbox, to the outbox copy: it reads the
 * payload back into the event record and calls the listener method for it. The inbox dedupes (an event the in-process
 * path already handled is a DUPLICATE), so the effect happens once; a missed or failed event is now delivered or
 * retried by the bus.
 *
 * <p>Only listener methods ({@link TransactionalEventListener}) whose single parameter is a record implementing an
 * outboxed event interface ({@link Source}, e.g. {@code PeopleEvent}) are bridged; the event type of each record is
 * read from its {@code eventType()} (on a record built from default values), else {@code prefix + simple name}.
 * While a bridged call runs {@link #delivering()} is true: the module's inbox must then THROW on a failed handler
 * (instead of only parking it) so the bus retries.
 */
public final class ListenerBridge implements BusConsumer {

    /** Reads a JSON payload into an event record (the module's JSON mapper). */
    @FunctionalInterface
    public interface PayloadReader {
        Object read(String json, Class<?> type) throws Exception;
    }

    private static final Logger log = LoggerFactory.getLogger(ListenerBridge.class);
    private static final ScopedValue<Boolean> DELIVERING = ScopedValue.newInstance();

    private final String name;
    private final Object listener;
    private final Map<String, Method> handlers;
    private final PayloadReader reader;

    private ListenerBridge(String name, Object listener, Map<String, Method> handlers, PayloadReader reader) {
        this.name = name;
        this.listener = listener;
        this.handlers = Map.copyOf(handlers);
        this.reader = reader;
    }

    /**
     * An outboxed event family: records implementing {@code eventInterface}, whose type is {@code prefix} + simple
     * name when it cannot be read from a record.
     */
    public record Source(Class<?> eventInterface, String prefix) {
    }

    /**
     * Bridges the listener methods of {@code listener} that take a record of one of {@code sources}.
     *
     * @param name the consumer name of the listener's inbox ({@code <module>.<Purpose>}), so both paths dedupe
     *             together
     */
    public static ListenerBridge of(String name, Object listener, PayloadReader reader, Source... sources) {
        return of(name, listener, reader, type -> true, sources);
    }

    /**
     * As {@link #of(String, Object, PayloadReader, Source...)}, limited to the event records {@code accept} takes:
     * for a listener whose methods feed several inbox consumers (one bridge per consumer).
     */
    public static ListenerBridge of(String name, Object listener, PayloadReader reader,
            java.util.function.Predicate<Class<?>> accept, Source... sources) {
        Map<String, Method> handlers = new TreeMap<>();
        for (Method m : AopUtils.getTargetClass(listener).getDeclaredMethods()) {
            if (!m.isAnnotationPresent(TransactionalEventListener.class) || m.getParameterCount() != 1) {
                continue;
            }
            Class<?> type = m.getParameterTypes()[0];
            if (!accept.test(type)) {
                continue;
            }
            for (Source source : sources) {
                if (type.isRecord() && source.eventInterface().isAssignableFrom(type)) {
                    String eventType = eventType(type, source.prefix());
                    m.setAccessible(true);
                    if (handlers.put(eventType, m) != null) {
                        throw new IllegalStateException(name + " has two listener methods for " + eventType);
                    }
                    break;
                }
            }
        }
        if (handlers.isEmpty()) {
            throw new IllegalStateException(name + ": no listener method takes an outboxed event");
        }
        return new ListenerBridge(name, listener, handlers, reader);
    }

    /** True inside a bridged delivery: a failed handler must throw so the bus retries. */
    public static boolean delivering() {
        return DELIVERING.isBound() && DELIVERING.get();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Set<String> eventTypes() {
        return handlers.keySet();
    }

    @Override
    public void handle(BusEvent event) throws Exception {
        Method m = handlers.get(event.eventType());
        if (m == null) {
            throw new IllegalArgumentException(name + " does not handle " + event.eventType());
        }
        Object record = reader.read(event.payload(), m.getParameterTypes()[0]);
        try {
            ScopedValue.where(DELIVERING, true).call(() -> m.invoke(listener, record));
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw e;
        }
    }

    static String eventType(Class<?> type, String prefix) {
        try {
            RecordComponent[] components = type.getRecordComponents();
            Class<?>[] types = new Class<?>[components.length];
            Object[] args = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                types[i] = components[i].getType();
                args[i] = defaultValue(types[i]);
            }
            var ctor = type.getDeclaredConstructor(types);
            ctor.setAccessible(true);
            Object sample = ctor.newInstance(args);
            Method eventType = type.getMethod("eventType");
            eventType.setAccessible(true);
            Object t = eventType.invoke(sample);
            if (t instanceof String s && !s.isBlank()) {
                return s;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.debug("Event type of {} from its name: {}", type.getName(), e.toString());
        }
        return prefix + type.getSimpleName();
    }

    private static Object defaultValue(Class<?> t) {
        if (!t.isPrimitive()) {
            return null;
        }
        if (t == boolean.class) {
            return false;
        }
        if (t == char.class) {
            return '\0';
        }
        if (t == long.class) {
            return 0L;
        }
        if (t == double.class) {
            return 0d;
        }
        if (t == float.class) {
            return 0f;
        }
        if (t == byte.class) {
            return (byte) 0;
        }
        if (t == short.class) {
            return (short) 0;
        }
        return 0;
    }
}
