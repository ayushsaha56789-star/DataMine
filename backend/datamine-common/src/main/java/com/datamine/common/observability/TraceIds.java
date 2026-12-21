package com.datamine.common.observability;

import org.slf4j.MDC;

/**
 * The id of the trace the current request or job belongs to: the same id in every service a request passes through,
 * in every log line they write for it ({@code traceId}), in error answers and in the {@value #HEADER} header. The UI
 * shows it as an error's reference; a trace collector (OTLP, such as Jaeger) finds the whole request by it.
 */
public final class TraceIds {

    /** The answer's header with the trace id. */
    public static final String HEADER = "X-Trace-Id";

    /** The property of a problem detail with the trace id. */
    public static final String PROPERTY = "traceId";

    private TraceIds() {}

    /** The current trace's id (32 hexadecimal digits), or null outside a trace. */
    public static String current() {
        String id = MDC.get(PROPERTY);
        return id == null || id.isBlank() || id.chars().allMatch(c -> c == '0') ? null : id;
    }
}
