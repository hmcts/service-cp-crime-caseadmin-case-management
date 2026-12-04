package uk.gov.hmcts.cp.filters.tracing;

import java.io.IOException;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Forwards the current request's client correlation id to downstream services, such as
 * Progression, in the CPPCLIENTCORRELATIONID header, so one id links the logs of case
 * management and the services it calls. The id is the one TracingFilter put in the MDC: the
 * caller's CPPCLIENTCORRELATIONID, or a generated one. Nothing is added when there is no id
 * (for example outside a web request), when the request already has the header, or when the id
 * is not a plain token, so an unexpected inbound value is never copied into an outbound header.
 */
public class CorrelationIdForwardingInterceptor implements ClientHttpRequestInterceptor {

    // UUIDs and similar ids only: letters, digits, '-', '_' and '.', at most 64 characters
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Override
    public ClientHttpResponse intercept(final HttpRequest request, final byte[] body,
            final ClientHttpRequestExecution execution) throws IOException {
        final String correlationId = MDC.get(TracingFilter.CLIENT_CORRELATION_ID);
        if (correlationId != null && SAFE_ID.matcher(correlationId).matches()
                && !request.getHeaders().containsHeader(TracingFilter.CORRELATION_HEADER)) {
            request.getHeaders().set(TracingFilter.CORRELATION_HEADER, correlationId);
        }
        return execution.execute(request, body);
    }
}
