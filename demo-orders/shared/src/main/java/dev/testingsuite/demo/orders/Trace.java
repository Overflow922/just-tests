package dev.testingsuite.demo.orders;

/**
 * The trace context of the work running on this thread, by hand. A real service would use Micrometer Tracing or
 * OpenTelemetry for this; what matters for the tests is only that the W3C {@code traceparent} header travels with
 * the work: in on a request or a record, out on every call and every record.
 */
final class Trace {
    static final String HEADER = "traceparent";

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private Trace() {
    }

    /** The traceparent of the current work, or null if there is none. */
    static String current() {
        return CURRENT.get();
    }

    static void set(String traceparent) {
        if (traceparent == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(traceparent);
        }
    }

    static void clear() {
        CURRENT.remove();
    }
}
