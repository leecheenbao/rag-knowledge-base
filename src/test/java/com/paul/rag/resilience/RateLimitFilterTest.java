package com.paul.rag.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private final RateLimitFilter filter = new RateLimitFilter(2, Duration.ofMinutes(1));

    /** 為什麼重要：一次問答佔用 GPU 數秒，單一用戶端狂送請求會讓所有人排隊；超量要回 429 並告知何時可重試。 */
    @Test
    void rejectsClientOverLimitWithRetryAfter() throws Exception {
        call("/api/chat", "10.0.0.1");
        call("/api/chat", "10.0.0.1");

        MockHttpServletResponse third = call("/api/chat", "10.0.0.1");

        assertThat(third.getStatus()).isEqualTo(429);
        assertThat(third.getHeader("Retry-After")).isEqualTo("60");
        assertThat(third.getContentAsString()).contains("RATE_LIMITED");
    }

    /** 為什麼重要：配額要依用戶端分開計算，一個人用完不能害其他人也被擋。 */
    @Test
    void limitsEachClientSeparately() throws Exception {
        call("/api/assistant", "10.0.0.1");
        call("/api/assistant", "10.0.0.1");
        call("/api/assistant", "10.0.0.1");

        assertThat(call("/api/assistant", "10.0.0.2").getStatus()).isEqualTo(200);
    }

    /** 為什麼重要：只有會呼叫模型的端點需要限流，查詢文件清單等輕量操作不該被擋。 */
    @Test
    void doesNotLimitNonModelEndpoints() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(call("/api/documents", "10.0.0.1").getStatus()).isEqualTo(200);
        }
    }

    private MockHttpServletResponse call(String path, String ip) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
