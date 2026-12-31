package com.ajaxjs.framework.mvc;

import com.ajaxjs.util.log.Trace;
import lombok.Data;
import lombok.experimental.Accessors;
import org.slf4j.MDC;

@Data
@Accessors(chain = true)
public class ResponseResultWrapper<T> {
    private Integer status;

    private String errorCode;

    private String traceId;

    private String message;

    private T data;

    ResponseResultWrapper<T> fillTraceIdIfAbsent() {
        if (traceId == null || traceId.isBlank())
            traceId = MDC.get(Trace.TRACE_KEY);
        return this;
    }

    /**
     * 操作成功，无返回数据。
     */
    public static ResponseResultWrapper<Void> success() {
        return success(null);
    }

    /**
     * 操作成功，使用默认提示消息。
     */
    public static <T> ResponseResultWrapper<T> success(T data) {
        return success(data, "操作成功");
    }

    /**
     * 操作成功，使用指定的提示消息。
     */
    public static <T> ResponseResultWrapper<T> success(T data, String message) {
        return new ResponseResultWrapper<T>().setStatus(1).setData(data).setMessage(message)
                .fillTraceIdIfAbsent();
    }

    /**
     * 操作失败，保留调用方声明的数据类型。
     */
    public static <T> ResponseResultWrapper<T> fail(String errorCode, String message) {
        return new ResponseResultWrapper<T>().setStatus(0).setErrorCode(errorCode).setMessage(message)
                .fillTraceIdIfAbsent();
    }
}
