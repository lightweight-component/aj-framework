package com.ajaxjs.framework.mvc.filter;

import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BufferedRequestWrapperTest {
    @Test
    void streamReaderAndLogHaveIndependentCursors() throws Exception {
        String json = "{\"name\":\"张三\"}";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        var request = new MockHttpServletRequest("POST", "/");
        request.setContent(bytes);
        var wrapped = new BufferedRequestWrapper(request);
        var first = wrapped.getInputStream();
        assertEquals('{', first.read());
        assertEquals(bytes.length - 1, first.available());
        assertEquals(json, BufferedRequestWrapper.cachedText(new HttpServletRequestWrapper(wrapped)));
        assertEquals(json, wrapped.getReader().readLine());
        assertArrayEquals(bytes, wrapped.getInputStream().readAllBytes());

        byte[] copy = new byte[bytes.length];
        copy[0] = '{';
        assertEquals(bytes.length - 1, first.read(copy, 1, bytes.length - 1));
        assertArrayEquals(bytes, copy);
        assertTrue(first.isFinished());
        assertEquals(-1, first.read());
    }

    @Test
    void emptyBodyIsImmediatelyFinished() throws Exception {
        var request = new MockHttpServletRequest("POST", "/");
        request.setContent(new byte[0]);
        var wrapped = new BufferedRequestWrapper(request);
        assertTrue(wrapped.getInputStream().isFinished());
        assertNull(wrapped.getReader().readLine());
        assertEquals("", BufferedRequestWrapper.cachedText(wrapped));
    }

    @Test
    void nonJsonRequestsArePassedThroughWithoutReading() throws Exception {
        for (String type : List.of("application/x-www-form-urlencoded", "multipart/form-data", "application/octet-stream",
                "text/plain", "application/jsonp", "invalid")) {
            var request = new MockHttpServletRequest("POST", "/");
            request.setContentType(type);
            byte[] original = "name=abc".getBytes(StandardCharsets.UTF_8);
            request.setContent(original);
            new TraceXFilter().doFilter(request, new MockHttpServletResponse(), (req, resp) -> {
                assertSame(request, req);
                assertEquals("", BufferedRequestWrapper.cachedText(request));
                assertArrayEquals(original, req.getInputStream().readAllBytes());
            });
        }
    }
}
