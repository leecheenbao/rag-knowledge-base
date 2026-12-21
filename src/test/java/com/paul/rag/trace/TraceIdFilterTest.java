package com.paul.rag.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceIdFilterTest {

    private final TraceIdFilter filter = new TraceIdFilter();

    /** 為什麼重要：回應標頭與日誌必須是同一個 ID，使用者回報的 ID 才查得到當次日誌。 */
    @Test
    void sameIdInResponseHeaderAndLogsDuringRequest() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> seenInLogs = new AtomicReference<>();

        filter.doFilter(new MockHttpServletRequest(), response, (req, res) -> seenInLogs.set(MDC.get(TraceIdFilter.MDC_KEY)));

        assertThat(response.getHeader(TraceIdFilter.HEADER)).isNotBlank().isEqualTo(seenInLogs.get());
    }

    /** 為什麼重要：沿用上游的 ID，同一個請求跨服務（Gateway → 本服務）才串得起來。 */
    @Test
    void reusesUpstreamId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TraceIdFilter.HEADER, "gw-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertThat(response.getHeader(TraceIdFilter.HEADER)).isEqualTo("gw-123");
    }

    /** 為什麼重要：標頭是外部輸入，含換行的值會偽造出假的日誌行，必須換成自己產生的 ID。 */
    @Test
    void rejectsUnsafeUpstreamId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TraceIdFilter.HEADER, "x\nINFO 偽造的日誌");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertThat(response.getHeader(TraceIdFilter.HEADER)).matches("[a-f0-9]{16}");
    }

    /** 為什麼重要：執行緒會被重複使用，ID 沒清掉會讓下一個請求的日誌掛上錯的 ID。 */
    @Test
    void clearsIdAfterRequest() throws Exception {
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (req, res) -> { });

        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }
}
