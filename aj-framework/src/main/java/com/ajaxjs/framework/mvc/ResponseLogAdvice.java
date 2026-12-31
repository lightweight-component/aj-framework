package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.filter.RequestLogger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourceRegion;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.InputStream;
import java.util.stream.BaseStream;

/**
 * 随 {@link RequestLogger} 启用，在其他响应处理器之后采集即将交给消息转换器的正文。
 * 只在请求范围内保存引用，由完成日志统一脱敏和截断，不修改响应或读取输出流。
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnProperty(prefix = "aj.request-log", name = "enabled", havingValue = "true")
public class ResponseLogAdvice implements ResponseBodyAdvice<Object> {
    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return !isStreamingOrBinary(returnType.getParameterType());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (!(request instanceof ServletServerHttpRequest servlet) || request.getMethod() == HttpMethod.HEAD)
            return body;

        var req = servlet.getServletRequest();
        if (req.getAttribute(RequestLogger.START_TIME_ATTRIBUTE) == null)
            return body;

        // 写出失败后 MVC 可能改写为错误响应，不能保留上一次的候选正文。
        req.removeAttribute(RequestLogger.RESPONSE_RESULT_ATTRIBUTE);
        if (body == null || isStreamingOrBinary(body.getClass()))
            return body;

        if (response instanceof ServletServerHttpResponse server) {
            var resp = server.getServletResponse();
            int status = resp.getStatus();
            if (resp.isCommitted() || status < 200 || status == 204 || status == 205 || status == 206 || status == 304)
                return body;
        }

        String disposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        if (disposition != null && disposition.stripLeading().regionMatches(true, 0, "attachment", 0, 10))
            return body;

        if (MediaType.APPLICATION_JSON.includes(contentType) || contentType.getSubtype().endsWith("+json")
                || MediaType.TEXT_PLAIN.includes(contentType))
            RequestLogger.saveResult(req, body);

        return body;
    }

    /** 同时检查声明类型和实际对象，覆盖 ResponseEntity 拆包及 Object 返回值。 */
    private static boolean isStreamingOrBinary(Class<?> type) {
        return type == byte[].class || Resource.class.isAssignableFrom(type) || ResourceRegion.class.isAssignableFrom(type)
                || InputStream.class.isAssignableFrom(type) || BaseStream.class.isAssignableFrom(type)
                || ResponseBodyEmitter.class.isAssignableFrom(type) || StreamingResponseBody.class.isAssignableFrom(type);
    }
}
