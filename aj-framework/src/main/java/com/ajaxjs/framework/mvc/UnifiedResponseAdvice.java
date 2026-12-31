package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.annotation.BizAction;
import com.ajaxjs.framework.mvc.annotation.PureOutput;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourceRegion;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import tools.jackson.databind.json.JsonMapper;

/**
 * 在 MVC 写出 JSON 前统一包装业务数据。显式指定响应的接口保留原始输出。
 */
@RestControllerAdvice
@RequiredArgsConstructor
public class UnifiedResponseAdvice implements ResponseBodyAdvice<Object> {
    private final JsonMapper jsonMapper;

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        // ResponseEntity 在进入 beforeBodyWrite 前已被拆包，需检查方法声明。
        Class<?> type = returnType.getParameterType();

        return !HttpEntity.class.isAssignableFrom(type)
                && !isRawType(type)
                && !returnType.hasMethodAnnotation(PureOutput.class)
                && !AnnotatedElementUtils.hasAnnotation(returnType.getContainingClass(), PureOutput.class);
    }

    private static boolean isRawType(Class<?> type) {
        return type == byte[].class || Resource.class.isAssignableFrom(type)
                || ResourceRegion.class.isAssignableFrom(type)
                || ProblemDetail.class.isAssignableFrom(type);
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (request.getMethod() == HttpMethod.HEAD)
            return null;

        if (body instanceof ResponseResultWrapper<?> wrapped) {
            // 手动构造或在无 MDC 的异步线程中创建的响应，写出前补齐链路标识。
            wrapped.fillTraceIdIfAbsent();
            saveResult(request, wrapped);
            return body;
        }

        if (response instanceof ServletServerHttpResponse servlet) {
            int status = servlet.getServletResponse().getStatus();

            if (status < 200 || status == HttpStatus.NO_CONTENT.value() || status == HttpStatus.RESET_CONTENT.value()
                    || status == HttpStatus.NOT_MODIFIED.value() || servlet.getServletResponse().isCommitted())
                return null;

            if (status >= 300 || status == HttpStatus.PARTIAL_CONTENT.value())
                return body;
        }

        if ((body != null && isRawType(body.getClass())) || response.getHeaders().getContentDisposition().isAttachment())
            return body;

        boolean stringConverter = StringHttpMessageConverter.class.isAssignableFrom(converterType);
        boolean json = MediaType.APPLICATION_JSON.isCompatibleWith(contentType) || contentType.getSubtype().endsWith("+json");

        if (!json) {
            if (!stringConverter || !MediaType.TEXT_PLAIN.isCompatibleWith(contentType))
                return body;

            // 区分字符串转换器的默认 text/plain 和接口显式声明的纯文本协议。
            if (response.getHeaders().getContentType() != null || (request instanceof ServletServerHttpRequest servlet
                    && servlet.getServletRequest().getAttribute(HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE) != null))
                return body;

            var accepted = request.getHeaders().getAccept();

            if (!accepted.isEmpty() && accepted.stream().noneMatch(type ->
                    type.getQualityValue() > 0 && type.isCompatibleWith(MediaType.APPLICATION_JSON)))
                return body;
        }

        BizAction action = returnType.getMethodAnnotation(BizAction.class);
        ResponseResultWrapper<?> result = action != null && StringUtils.hasText(action.value())
                ? ResponseResultWrapper.success(body, action.value()) : ResponseResultWrapper.success(body);

        saveResult(request, result);

        // MVC 已选定字符串转换器，只能交给它序列化后的 JSON 文本。
        if (stringConverter) {
            response.getHeaders().setContentType(json ? contentType : MediaType.APPLICATION_JSON);

            return jsonMapper.writeValueAsString(result);
        }

        return result;
    }

    private static void saveResult(ServerHttpRequest request, ResponseResultWrapper<?> result) {
        if (request instanceof ServletServerHttpRequest servlet)
            RequestLogger.saveResult(servlet.getServletRequest(), result);
    }
}
