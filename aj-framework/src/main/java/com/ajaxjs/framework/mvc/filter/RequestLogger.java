package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.framework.mvc.ResponseResultWrapper;
import com.ajaxjs.framework.mvc.annotation.BizAction;
import com.ajaxjs.framework.spring.DiContextUtil;
import com.ajaxjs.util.CommonConstant;
import com.ajaxjs.util.JsonUtil;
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

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 全局的控制器拦截器
 * 记录请求入参和执行时间统计
 * 可以参考 Spring 的 CommonsRequestLoggingFilter
 */
@Slf4j
public class RequestLogger implements HandlerInterceptor {
    public static final String START_TIME_ATTRIBUTE = RequestLogger.class.getName() + ".startNanos";

    public static final String RESPONSE_RESULT_ATTRIBUTE = RequestLogger.class.getName() + ".responseResult";

    public static final String EXCEPTION_ATTRIBUTE = RequestLogger.class.getName() + ".exception";

    public static final String TRUE = "true";

    private static final String SILENT_LOG = "silent_log";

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

            StringBuilder sb = new StringBuilder();
            Map<String, String[]> parameterMap = req.getParameterMap();

            if (!parameterMap.isEmpty()) {
                for (String key : parameterMap.keySet())
                    sb.append(key).append("=").append(Arrays.toString(parameterMap.get(key))).append(" ");
            }

            String bizActionName = bizAction != null ? bizAction.value() : "unknown";
            String httpInfo = req.getMethod() + " " + req.getRequestURI();
            String controllerInfo = method.toString();
            String body = TraceXFilter.getRequestBody(req);

            printLog(httpInfo, bizActionName, null, sb.toString(), body, controllerInfo);
        } catch (RuntimeException e) {
            log.warn("记录请求信息失败", e);
        }

        return true;
    }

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
                box.line("Response Result: ", JsonUtil.toJson(result));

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

    public static void saveException(HttpServletRequest request, Exception error) {
        if (request.getAttribute(START_TIME_ATTRIBUTE) != null)
            request.setAttribute(EXCEPTION_ATTRIBUTE, error);
    }

    public static void saveResult(HttpServletRequest request, ResponseResultWrapper<?> result) {
        if (request.getAttribute(START_TIME_ATTRIBUTE) != null)
            request.setAttribute(RESPONSE_RESULT_ATTRIBUTE, result);
    }

    /**
     * 打印请求方法、地址、参数及控制器信息。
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
