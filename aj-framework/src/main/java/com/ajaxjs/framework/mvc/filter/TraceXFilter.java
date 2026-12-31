package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.framework.mvc.GlobalExceptionHandler;
import com.ajaxjs.util.CommonConstant;
import com.ajaxjs.util.ObjectHelper;
import com.ajaxjs.util.RandomTools;
import com.ajaxjs.util.log.Trace;
import jakarta.servlet.*;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 管理请求线程的 MDC 和异常上下文，按需缓存请求体。
 */
@WebFilter("/**")
@Component
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE + 1)  // 比最高优先级稍低，避免冲突
public class TraceXFilter implements Filter {
    private final static String X_TRACE = "x-trace";
    private static final String TRACE_ATTRIBUTE = TraceXFilter.class.getName() + ".traceId";

    private final static String CONTENT_TYPE_JSON = "application/json";

    private final static String CONTENT_TYPE_FORM = "application/x-www-form-urlencoded";

    private final static String GET = "GET";

    private final static String POST = "POST";

    private final static String OPTIONS = "OPTIONS";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        Map<String, String> previous = MDC.getCopyOfContextMap();
        try {
            filterRequest(req, response, chain);
        } finally {
            GlobalExceptionHandler.EXCEPTION_HOLDER.remove();
            if (previous == null)
                MDC.clear();
            else
                MDC.setContextMap(previous);
        }
    }

    private void filterRequest(HttpServletRequest req, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String method = req.getMethod();

        if (OPTIONS.equalsIgnoreCase(method)) {// 跳过预检请求（OPTIONS）
            chain.doFilter(req, response);
            return;
        }

        String traceId = (String) req.getAttribute(TRACE_ATTRIBUTE);
        if (traceId == null) {
            traceId = req.getHeader(X_TRACE);
            if (!StringUtils.hasText(traceId))
                traceId = RandomTools.uuidV7();
            req.setAttribute(TRACE_ATTRIBUTE, traceId);
        }
        MDC.put(Trace.TRACE_KEY, traceId);
        String contentType = req.getContentType();

        if (req.getDispatcherType() == DispatcherType.REQUEST && !GET.equals(method) && ObjectHelper.hasText(contentType)) {
            HttpServletRequestWrapper wrappedRequest = null;

            if (POST.equals(method) && contentType.contains(CONTENT_TYPE_FORM)) {
                wrappedRequest = new ContentCachingRequestWrapper(req, 0);
                /* Manually trigger stream */
//            wrappedRequest.getParameterNames();
//            System.out.println("Request Body: " + getStreamBodyAsStr(wrappedRequest));
            } else if (contentType.contains(CONTENT_TYPE_FORM) || contentType.contains(CONTENT_TYPE_JSON))
                wrappedRequest = new BufferedRequestWrapper(req);

            chain.doFilter(wrappedRequest == null ? req : wrappedRequest, response);
        } else
            chain.doFilter(req, response); // GET 请求不记录
    }

    public static String getRequestBody(HttpServletRequest request) {
        if (request instanceof BufferedRequestWrapper) {
            BufferedRequestWrapper wrapper = (BufferedRequestWrapper) request;

            try {
                return StreamUtils.copyToString(wrapper.getInputStream(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                log.warn("getRequestBody.IOException", e);
                throw new RuntimeException(e);
            }
        }

        return CommonConstant.EMPTY_STRING;
    }

//    public static String getRequestBody(HttpServletRequest request) {
//        if (request instanceof ContentCachingRequestWrapper) {
//            ContentCachingRequestWrapper wrapper = (ContentCachingRequestWrapper) request;
//            byte[] contentAsByteArray = wrapper.getContentAsByteArray();
//
//            if (contentAsByteArray.length == 0) {
//                try {
//                    return StreamUtils.copyToString(wrapper.getInputStream(), StandardCharsets.UTF_8);
//                } catch (IOException e) {
//                    throw new RuntimeException(e);
//                }
//            }
//
//            return new String(contentAsByteArray, StandardCharsets.UTF_8);
//        }
//
//        return "";
//    }

    /**
     * Get the stream data as string from request body.
     * This method is to replace:
     * <p>
     * try (ServletInputStream inputStream = req.getInputStream()) {
     * raw = StreamUtils.copyToString(inputStream, StandardCharsets.UTF_8);
     * } catch (IOException e) {
     * throw new RuntimeException(e);
     * }
     * <p>
     * Since ContentCachingRequestWrapper is used.
     *
     * @return The raw body
     */
    public static String getStreamBodyAsStr(HttpServletRequest req) {
        if (req instanceof ContentCachingRequestWrapper) {
            ContentCachingRequestWrapper wrappedRequest = (ContentCachingRequestWrapper) req;
            byte[] cachedBody = wrappedRequest.getContentAsByteArray();

            try {
                return new String(cachedBody, wrappedRequest.getCharacterEncoding());
            } catch (UnsupportedEncodingException e) {
                log.warn("UnsupportedEncodingException", e);
                throw new RuntimeException(e);
            }
        } else {
            try (ServletInputStream inputStream = req.getInputStream()) {
                return StreamUtils.copyToString(inputStream, StandardCharsets.UTF_8);
            } catch (IOException e) {
                log.warn("getStreamBodyAsStr", e);
                throw new RuntimeException(e);
            }
        }
    }
}
