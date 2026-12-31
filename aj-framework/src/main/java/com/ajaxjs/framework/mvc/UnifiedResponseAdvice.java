package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.annotation.BizAction;
import com.ajaxjs.framework.mvc.annotation.PureOutput;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import com.ajaxjs.util.log.Trace;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
 * 在 MVC 消息转换器写出正文前包装业务结果，并为已有包装对象核对链路标识。
 * 默认启用，设置 {@code aj.unified-response.enabled=false} 可关闭自动包装。
 * <p>通过 {@link PureOutput} 标记的接口、显式返回的 {@link HttpEntity} 及资源下载保留原有输出。
 */
@RestControllerAdvice
@ConditionalOnProperty(prefix = "aj.unified-response", name = "enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class UnifiedResponseAdvice implements ResponseBodyAdvice<Object> {
    /**
     * MVC 已选定字符串转换器时，用于将包装对象序列化为 JSON 文本。
     */
    private final JsonMapper jsonMapper;

    /**
     * 根据声明的返回类型和类、方法上的注解决定是否参与响应处理。
     *
     * @param returnType    控制器方法的返回类型信息
     * @param converterType 已选定的消息转换器类型
     * @return 是否继续检查响应正文
     */
    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        // ResponseEntity 在进入 beforeBodyWrite 前已被拆包，需检查方法声明。
        Class<?> type = returnType.getParameterType();

        return !HttpEntity.class.isAssignableFrom(type)
                && !isRawType(type)
                && !returnType.hasMethodAnnotation(PureOutput.class)
                && !AnnotatedElementUtils.hasAnnotation(returnType.getContainingClass(), PureOutput.class);
    }

    /**
     * 判断需要保留原始格式的二进制、资源和问题详情类型。
     *
     * @param type 声明类型或实际类型
     * @return 该类型是否跳过统一包装
     */
    private static boolean isRawType(Class<?> type) {
        return type == byte[].class || Resource.class.isAssignableFrom(type)
                || ResourceRegion.class.isAssignableFrom(type)
                || ProblemDetail.class.isAssignableFrom(type);
    }

    /**
     * 先排除 HEAD、已提交或无正文的响应，再处理已有包装对象和普通返回值。
     * 对需要包装的字符串提前序列化，避免将对象传给字符串转换器。
     *
     * @param body          原始正文，可为空
     * @param returnType    返回类型和业务注解信息
     * @param contentType   MVC 协商出的媒体类型
     * @param converterType 已选定的消息转换器类型
     * @param request       当前请求
     * @param response      待写入的响应
     * @return 交给转换器的正文，无须写出时返回 {@code null}
     */
    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (request.getMethod() == HttpMethod.HEAD)
            return null;

        int status = HttpStatus.OK.value();
        if (response instanceof ServletServerHttpResponse servlet) {
            status = servlet.getServletResponse().getStatus();

            if (servlet.getServletResponse().isCommitted() || status < 200 || status == HttpStatus.NO_CONTENT.value()
                    || status == HttpStatus.RESET_CONTENT.value() || status == HttpStatus.NOT_MODIFIED.value())
                return null;
        }

        // 有正文的错误响应也需要补齐 TraceId 并记录结果。
        if (body instanceof ResponseResultWrapper<?> wrapped) {
            var result = wrapped.withRequestTraceId(MDC.get(Trace.TRACE_KEY));
            saveResult(request, result);
            return result;
        }

        if (status >= 300 || status == HttpStatus.PARTIAL_CONTENT.value())
            return body;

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

    /**
     * 将 Servlet 请求的结果交给 {@link RequestLogger}，供完成日志使用。
     *
     * @param request 当前请求
     * @param result  将要写出的包装对象
     */
    private static void saveResult(ServerHttpRequest request, ResponseResultWrapper<?> result) {
        if (request instanceof ServletServerHttpRequest servlet)
            RequestLogger.saveResult(servlet.getServletRequest(), result);
    }
}
