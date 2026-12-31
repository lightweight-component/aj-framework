package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.util.RandomTools;
import com.ajaxjs.util.httpremote.model.HttpMethod;
import com.ajaxjs.util.log.Trace;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.Map;

/**
 * 为 HTTP 请求建立链路上下文，并按需缓存可重复读取的 JSON 请求体。
 * <p>请求属性保存跨派发复用的链路标识，MDC 只在当前过滤链执行期间使用。
 * 过滤链退出时恢复进入前的 MDC，避免容器复用线程时遗留请求数据。
 */
public class TraceXFilter implements Filter {
    /**
     * 过滤器允许提前读取的最大正文长度，单位为字节。超限请求直接传给下游。
     */
    static final int MAX_CACHED_BODY_BYTES = 1024 * 1024;

    /**
     * 上游传入链路标识的 HTTP 请求头名称。
     */
    private static final String X_TRACE = "x-trace";

    /**
     * 请求属性名，用于在同一请求的后续派发中找回链路标识。
     */
    private static final String TRACE_ATTRIBUTE = TraceXFilter.class.getName() + ".traceId";

    /** 是否为请求日志缓存符合条件的 JSON 正文。 */
    private final boolean cacheBody;

    /** 手动创建时保留原有的请求体回放行为。 */
    public TraceXFilter() {
        this(true);
    }

    /**
     * 指定请求体缓存策略，不影响链路标识和 MDC 清理。
     *
     * @param cacheBody 是否允许提前读取 JSON 正文
     */
    public TraceXFilter(boolean cacheBody) {
        this.cacheBody = cacheBody;
    }

    /**
     * 执行 HTTP 过滤链。无论下游正常返回还是抛出异常，都恢复进入前的 MDC。
     *
     * @param request  当前 HTTP 请求
     * @param response 当前响应
     * @param chain    后续过滤链
     * @throws IOException      过滤链执行期间发生 I/O 错误
     * @throws ServletException 下游 Servlet 或过滤器处理失败
     */
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        Map<String, String> previous = MDC.getCopyOfContextMap();

        try {
            filterRequest(req, response, chain);
        } finally {
            if (previous == null)
                MDC.clear();
            else
                MDC.setContextMap(previous);
        }
    }

    /**
     * 直接放行 OPTIONS。其他请求优先复用已有标识，再尝试读取请求头，最后按需生成标识。
     *
     * @param req      当前 HTTP 请求
     * @param response 当前响应
     * @param chain    后续过滤链
     * @throws IOException      后续过滤链发生 I/O 错误
     * @throws ServletException 下游组件处理失败
     */
    private void filterRequest(HttpServletRequest req, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        String method = req.getMethod();

        if (HttpMethod.OPTIONS.toString().equalsIgnoreCase(method)) {// 跳过预检请求（OPTIONS）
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
        chain.doFilter(cacheBody && shouldCache(req) ? new BufferedRequestWrapper(req) : req, response);
    }

    /**
     * 检查首次派发的非 GET 请求是否包含长度已知、未超限且未声明内容编码的 JSON。
     *
     * @param request 待检查的请求
     * @return 是否使用 {@link BufferedRequestWrapper} 缓存正文
     */
    private static boolean shouldCache(HttpServletRequest request) {
        long length = request.getContentLengthLong();

        // 未知长度和超限请求直接交给下游，不能为日志预读或截断业务输入流。
        if (request.getDispatcherType() != DispatcherType.REQUEST || length <= 0 || length > MAX_CACHED_BODY_BYTES
                || "GET".equalsIgnoreCase(request.getMethod()) || request.getContentType() == null
                || request.getHeader("Content-Encoding") != null)
            return false;

        try {
            MediaType type = MediaType.parseMediaType(request.getContentType());
            return type.isConcrete() && "application".equalsIgnoreCase(type.getType())
                    && ("json".equalsIgnoreCase(type.getSubtype()) || type.getSubtype().endsWith("+json"));
        } catch (IllegalArgumentException invalidType) {
            return false;
        }
    }
}
