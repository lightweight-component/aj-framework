package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.framework.mvc.ResponseResultWrapper;
import com.ajaxjs.framework.mvc.annotation.BizAction;
import com.ajaxjs.framework.spring.DiContextUtil;
import com.ajaxjs.util.CommonConstant;
import com.ajaxjs.util.ObjectHelper;
import com.ajaxjs.util.date.DateTools;
import com.ajaxjs.util.log.EnableOperationLog;
import com.ajaxjs.util.log.TextBox;
import com.ajaxjs.util.log.Trace;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.concurrent.TimeUnit;

/**
 * 记录控制器请求的入参、处理耗时、异常类型与响应结果。
 * <p>首次派发在参数绑定前打印请求信息。后续异步派发复用计时起点并恢复方法级 MDC。
 * 请求完成后清理计时、异常和结果属性，线程 MDC 由 {@link TraceXFilter} 恢复。
 */
@Slf4j
public class RequestLogger implements HandlerInterceptor {
    /**
     * 首次调用 {@link System#nanoTime()} 的结果所在的请求属性名，同时标记是否启用完成日志。
     */
    public static final String START_TIME_ATTRIBUTE = RequestLogger.class.getName() + ".startNanos";

    /**
     * 存放待记录响应对象的请求属性名。写入完成日志前才对其副本脱敏。
     */
    public static final String RESPONSE_RESULT_ATTRIBUTE = RequestLogger.class.getName() + ".responseResult";

    /**
     * 存放已由 MVC 处理的异常的请求属性名。完成回调未收到异常时从这里读取。
     */
    public static final String EXCEPTION_ATTRIBUTE = RequestLogger.class.getName() + ".exception";

    /**
     * 静默参数启用时要求的精确字符串值。
     */
    public static final String TRUE = "true";

    /**
     * 客户端请求参数名。值为 {@code true} 时跳过本拦截器的计时、日志和方法级 MDC 设置。
     */
    private static final String SILENT_LOG = "silent_log";

    /**
     * 是否记录缓存的 JSON 请求正文，不影响参数和响应日志。
     */
    private final boolean logBody;

    /**
     * 手动注册时保留原有的正文日志行为。
     */
    public RequestLogger() {
        this(true);
    }

    /**
     * 指定请求正文的日志策略。
     *
     * @param logBody 是否记录脱敏后的 JSON 请求正文
     */
    public RequestLogger(boolean logBody) {
        this.logBody = logBody;
    }

    /**
     * 在控制器参数绑定前记录查询参数、表单字段和已缓存的 JSON。异步再次派发时不重复打印。
     *
     * @param req     当前请求
     * @param resp    当前响应
     * @param handler MVC 选定的处理器
     * @return 返回 {@code true} 让 MVC 继续处理请求
     */
    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!(handler instanceof HandlerMethod method) || TRUE.equals(req.getParameter(SILENT_LOG)))
            return true;

        // 异步派发会再次进入 preHandle，保留首次计时并恢复方法级上下文。
        boolean first = req.getAttribute(START_TIME_ATTRIBUTE) == null;

        if (first)
            req.setAttribute(START_TIME_ATTRIBUTE, System.nanoTime());

        try {
            BizAction bizAction = DiContextUtil.getAnnotationFromMethod(method, BizAction.class);
            EnableOperationLog enableOperationLog = DiContextUtil.getAnnotationFromMethod(method, EnableOperationLog.class);

            if (bizAction != null)
                MDC.put(Trace.BIZ_ACTION, bizAction.value());

            if (enableOperationLog != null)
                MDC.put(Trace.ENABLE_OPERATION_LOG, CommonConstant.EMPTY_STRING);

            if (!first)
                return true;

            String params = RequestLogSanitizer.params(req.getParameterMap());
            String bizActionName = bizAction != null ? bizAction.value() : "unknown";
            String httpInfo = req.getMethod() + " " + req.getRequestURI();
            String controllerInfo = method.toString();
            String body = logBody ? RequestLogSanitizer.body(BufferedRequestWrapper.cachedText(req)) : null;

            printLog(httpInfo, bizActionName, null, params, body, controllerInfo);
        } catch (RuntimeException e) {
            log.warn("记录请求信息失败", e);
        }

        return true;
    }

    /**
     * 输出状态码、耗时和可用的响应结果。优先记录 MVC 传入的异常，随后清理请求日志属性。
     *
     * @param request  当前请求
     * @param response 已完成处理的响应
     * @param handler  本次请求的处理器
     * @param ex       未被 MVC 处理的异常，可为空
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (!(request.getAttribute(START_TIME_ATTRIBUTE) instanceof Long start))
            return;

        try {
            // MVC 已处理的异常不会通过 afterCompletion 的 ex 参数传入。
            Throwable failure = ex != null ? ex : (Throwable) request.getAttribute(EXCEPTION_ATTRIBUTE);
            String elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + "ms";
            Object result = request.getAttribute(RESPONSE_RESULT_ATTRIBUTE);
            TextBox box = new TextBox();
            box.boxStart(" Request Completion ")
                    .line("Time:            ", DateTools.now())
                    .line("TraceId:         ", MDC.get(Trace.TRACE_KEY))
                    .line("BizAction:       ", MDC.get(Trace.BIZ_ACTION))
                    .line("Request URI:     ", request.getMethod() + " " + request.getRequestURI())
                    .line("HTTP Status:     ", String.valueOf(response.getStatus()))
                    .line("Execution Time:  ", elapsed);

            if (failure != null)
                box.line("Exception:       ", failure.getClass().getName());
            if (result != null)
                box.line("Response Result: ", RequestLogSanitizer.result(result));

            String message = box.boxEnd();
            Trace.saveLogToMDC(message);
            log.info(message);
        } catch (RuntimeException e) {
            log.warn("记录请求完成日志失败", e);
        } finally {
            request.removeAttribute(EXCEPTION_ATTRIBUTE);
            request.removeAttribute(RESPONSE_RESULT_ATTRIBUTE);
            request.removeAttribute(START_TIME_ATTRIBUTE);
        }
    }

    /**
     * 仅为已开始计时的请求保留异常，供完成回调读取。
     *
     * @param request 发生异常的请求
     * @param error   异常处理器收到的原始异常
     */
    public static void saveException(HttpServletRequest request, Exception error) {
        if (request.getAttribute(START_TIME_ATTRIBUTE) != null)
            request.setAttribute(EXCEPTION_ATTRIBUTE, error);
    }

    /**
     * 仅为已开始计时的请求保留响应对象引用。
     *
     * @param request 当前请求
     * @param result  即将由消息转换器写出的响应
     */
    public static void saveResult(HttpServletRequest request, ResponseResultWrapper<?> result) {
        if (request.getAttribute(START_TIME_ATTRIBUTE) != null)
            request.setAttribute(RESPONSE_RESULT_ATTRIBUTE, result);
    }

    /**
     * 将调用方准备的文本写入 MDC 和 INFO 日志。此方法直接排版，调用前需完成参数和正文的脱敏与截断。
     *
     * @param httpInfo       请求方法与 URI
     * @param bizActionName  业务操作名
     * @param ip             客户端地址，可为空
     * @param params         已脱敏的请求参数
     * @param body           已脱敏的请求正文
     * @param controllerInfo 控制器方法描述
     */
    public static void printLog(String httpInfo, String bizActionName, String ip, String params, String body, String controllerInfo) {
        TextBox box = new TextBox();
        String _log = box.boxStart(" Request Information ")
                .line("Time:", DateTools.now())
                .line("TraceId:    ", MDC.get(Trace.TRACE_KEY))
                .line("BizAction:  ", bizActionName)
                .line("Request:    ", httpInfo)
                .line("IP:         ", ObjectHelper.hasText(ip) ? ip : TextBox.NONE)
                .line("Params:     ", ObjectHelper.hasText(params) ? params : TextBox.NONE)
                .line("Body:       ", ObjectHelper.hasText(body) ? body : TextBox.NONE)
                .line("Controller: ", controllerInfo)
                .boxEnd();

        Trace.saveLogToMDC(_log);
        log.info(_log);
    }
}
