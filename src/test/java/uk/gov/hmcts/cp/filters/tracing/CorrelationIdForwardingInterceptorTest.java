package uk.gov.hmcts.cp.filters.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.hmcts.cp.filters.tracing.TracingFilter.CLIENT_CORRELATION_ID;
import static uk.gov.hmcts.cp.filters.tracing.TracingFilter.CORRELATION_HEADER;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

/**
 * Unit tests for {@link CorrelationIdForwardingInterceptor}.
 */
class CorrelationIdForwardingInterceptorTest {

    private static final String CORRELATION_ID = "98b2bfa4-b2e8-4317-bb07-c3f4528b1acb";

    private final CorrelationIdForwardingInterceptor interceptor = new CorrelationIdForwardingInterceptor();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    /** Runs the interceptor on a new outbound request and returns the request as it was sent. */
    private HttpRequest send(final MockClientHttpRequest request) throws IOException {
        final AtomicReference<HttpRequest> sent = new AtomicReference<>();
        interceptor.intercept(request, new byte[0], (outbound, body) -> {
            sent.set(outbound);
            return new MockClientHttpResponse(new byte[0], HttpStatus.ACCEPTED);
        });
        return sent.get();
    }

    private static MockClientHttpRequest outboundRequest() {
        return new MockClientHttpRequest(HttpMethod.POST, URI.create("http://progression/command"));
    }

    @Test
    void should_add_the_current_correlation_id() throws IOException {
        MDC.put(CLIENT_CORRELATION_ID, CORRELATION_ID);

        assertThat(send(outboundRequest()).getHeaders().getFirst(CORRELATION_HEADER)).isEqualTo(CORRELATION_ID);
    }

    @Test
    void should_add_nothing_when_there_is_no_correlation_id() throws IOException {
        assertThat(send(outboundRequest()).getHeaders().containsHeader(CORRELATION_HEADER)).isFalse();
    }

    @Test
    void should_not_forward_a_correlation_id_that_is_not_a_plain_token() throws IOException {
        MDC.put(CLIENT_CORRELATION_ID, "abc\r\nX-Injected: yes");

        assertThat(send(outboundRequest()).getHeaders().containsHeader(CORRELATION_HEADER)).isFalse();
    }

    @Test
    void should_keep_a_correlation_id_the_caller_already_set() throws IOException {
        MDC.put(CLIENT_CORRELATION_ID, CORRELATION_ID);
        final MockClientHttpRequest request = outboundRequest();
        request.getHeaders().set(CORRELATION_HEADER, "already-set");

        assertThat(send(request).getHeaders().get(CORRELATION_HEADER)).containsExactly("already-set");
    }
}
