package com.ajaxjs.framework.mvc;

import com.ajaxjs.util.log.Trace;
import lombok.*;
import lombok.experimental.Accessors;
import org.slf4j.MDC;

import java.util.Objects;

/**
 * 统一的 MVC 响应体。工厂方法读取当前 MDC 中的链路标识，写出时由 {@link UnifiedResponseAdvice} 核对。
 * <p>业务状态与 HTTP 状态码分别表示处理结果和协议状态。
 *
 * @param <T> 业务数据类型，无数据时使用 {@link Void}
 */
@Data
@Accessors(chain = true)
public class ResponseResultWrapper<T> {
    /**
     * 业务状态。工厂方法用 {@code 1} 表示成功，用 {@code 0} 表示失败。
     */
    private Integer status;

    /**
     * 业务错误码。异常处理器在缺少业务码时使用 HTTP 状态码的字符串形式。
     */
    private String errorCode;

    /**
     * 响应携带的链路标识。未设置且 MDC 中没有标识时可为 {@code null}。
     */
    private String traceId;

    /**
     * 业务是否显式指定了非空白链路标识。该标记只用于判断写出时能否替换标识。
     */
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @ToString.Exclude
    private transient boolean explicitTraceId;

    /**
     * 返回给调用方的提示消息。
     */
    private String message;

    /**
     * 业务数据。失败响应和无数据的成功响应通常为空。
     */
    private T data;

    /**
     * 指定业务链路标识。传入空白值后，框架可在写出响应时重新填充。
     *
     * @param traceId 业务指定的链路标识
     * @return 当前响应对象
     */
    public ResponseResultWrapper<T> setTraceId(String traceId) {
        this.traceId = traceId;
        explicitTraceId = traceId != null && !traceId.isBlank();

        return this;
    }

    /**
     * 在新建的响应对象中保存自动获取的链路标识。
     *
     * @param current 当前 MDC 中的标识
     * @return 当前响应对象
     */
    private ResponseResultWrapper<T> captureTraceId(String current) {
        traceId = current;

        return this;
    }

    /**
     * 保留业务显式指定的标识。自动标识与当前请求不一致时创建浅拷贝，避免修改跨请求共享的响应。
     *
     * @param current 当前请求的链路标识，可为空
     * @return 原响应或共享同一份业务数据的副本
     */
    ResponseResultWrapper<T> withRequestTraceId(String current) {
        if (explicitTraceId || Objects.equals(traceId, current))
            return this;

        return new ResponseResultWrapper<T>().setStatus(status).setErrorCode(errorCode)
                .setMessage(message).setData(data).captureTraceId(current);
    }

    /**
     * 创建无业务数据的成功响应。
     *
     * @return 使用默认成功消息的响应
     */
    public static ResponseResultWrapper<Void> success() {
        return success(null);
    }

    /**
     * 使用默认成功消息包装业务数据。
     *
     * @param <T>  业务数据类型
     * @param data 业务数据，可为空
     * @return 成功响应
     */
    public static <T> ResponseResultWrapper<T> success(T data) {
        return success(data, "操作成功");
    }

    /**
     * 使用指定的成功消息包装业务数据。
     *
     * @param <T>     业务数据类型
     * @param data    业务数据，可为空
     * @param message 提示消息
     * @return 成功响应
     */
    public static <T> ResponseResultWrapper<T> success(T data, String message) {
        return new ResponseResultWrapper<T>().setStatus(1).setData(data).setMessage(message)
                .captureTraceId(MDC.get(Trace.TRACE_KEY));
    }

    /**
     * 创建失败响应，保留调用方声明的数据类型。
     *
     * @param <T>       接口声明的业务数据类型
     * @param errorCode 业务错误码
     * @param message   可向调用方展示的失败原因
     * @return 不含业务数据的失败响应
     */
    public static <T> ResponseResultWrapper<T> fail(String errorCode, String message) {
        return new ResponseResultWrapper<T>().setStatus(0).setErrorCode(errorCode).setMessage(message)
                .captureTraceId(MDC.get(Trace.TRACE_KEY));
    }
}
