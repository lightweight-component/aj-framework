package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.filter.RequestLogger;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ResponseLogAdviceTest {
    private final ResponseLogAdvice advice = new ResponseLogAdvice();
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/test");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private Object collect(Object body, MediaType type) {
        Object returned = advice.beforeBodyWrite(body, null, type, StringHttpMessageConverter.class,
                new ServletServerHttpRequest(request), new ServletServerHttpResponse(response));
        assertSame(body, returned);
        return request.getAttribute(RequestLogger.RESPONSE_RESULT_ATTRIBUTE);
    }

    @Test
    void capturesOnlyTimedRequestsWithoutChangingBody() {
        var body = Map.of("id", 1);
        assertNull(collect(body, MediaType.APPLICATION_JSON));
        request.setAttribute(RequestLogger.START_TIME_ATTRIBUTE, 1L);
        assertSame(body, collect(body, MediaType.parseMediaType("application/vnd.ajaxjs+json")));
        for (Object value : List.of(List.of(1), new int[]{1, 2}, true, 42, ResponseResultWrapper.success(body)))
            assertSame(value, collect(value, MediaType.APPLICATION_JSON));
        assertSame("plain", collect("plain", MediaType.TEXT_PLAIN));
        assertNull(collect(null, MediaType.APPLICATION_JSON));
    }

    @Test
    void skipsHeadCommittedPartialAndBodylessResponses() {
        request.setAttribute(RequestLogger.START_TIME_ATTRIBUTE, 1L);
        request.setMethod("HEAD");
        assertNull(collect("head", MediaType.TEXT_PLAIN));
        request.setMethod("GET");
        for (int status : List.of(103, 204, 205, 206, 304)) {
            response.setStatus(status);
            assertNull(collect("ignored", MediaType.APPLICATION_JSON));
        }
        response.setStatus(200);
        response.setCommitted(true);
        assertNull(collect("ignored", MediaType.APPLICATION_JSON));
    }

    @Test
    void skipsAttachmentsAndDoesNotConsumeStreams() throws Exception {
        request.setAttribute(RequestLogger.START_TIME_ATTRIBUTE, 1L);
        assertNull(collect(new byte[]{1}, MediaType.APPLICATION_JSON));
        assertNull(collect(new ByteArrayResource(new byte[]{1}), MediaType.APPLICATION_JSON));
        assertNull(collect("event", MediaType.TEXT_EVENT_STREAM));
        assertNull(collect("file", MediaType.APPLICATION_OCTET_STREAM));
        try (var stream = Stream.of(1, 2)) {
            assertNull(collect(stream, MediaType.APPLICATION_JSON));
            assertEquals(2, stream.count());
        }
        response.setHeader("Content-Disposition", "attachment; filename=data.json");
        assertNull(collect("download", MediaType.APPLICATION_JSON));
        var method = ResponseLogAdviceTest.class.getDeclaredMethod("events");
        assertFalse(advice.supports(new MethodParameter(method, -1), StringHttpMessageConverter.class));
    }

    private SseEmitter events() {
        return new SseEmitter();
    }

    @Test
    void errorReplacesEarlierCandidateAndCompletionRemovesAttribute() {
        request.setAttribute(RequestLogger.START_TIME_ATTRIBUTE, System.nanoTime());
        collect("first", MediaType.TEXT_PLAIN);
        response.setStatus(400);
        var error = ResponseResultWrapper.fail("400", "invalid");
        assertSame(error, collect(error, MediaType.APPLICATION_JSON));
        new RequestLogger().afterCompletion(request, response, this, null);
        assertNull(request.getAttribute(RequestLogger.RESPONSE_RESULT_ATTRIBUTE));
    }
}
