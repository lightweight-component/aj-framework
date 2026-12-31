package com.ajaxjs.framework.mvc.filter;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * 缓存原始请求体，为阻塞式读取提供独立游标。日志通过请求属性访问同一份字节，
 * 即使下游再次包装请求，也不必消费控制器使用的输入流。
 * <p>构造前应由调用方检查长度。{@link TraceXFilter} 会跳过长度未知或超限的请求。
 */
public class BufferedRequestWrapper extends HttpServletRequestWrapper {
    /**
     * 保存原始正文与字符集的请求属性名。缓存内容尚未脱敏。
     */
    private static final String BODY_ATTRIBUTE = BufferedRequestWrapper.class.getName() + ".body";

    /**
     * 在请求范围内共享的正文缓存。
     *
     * @param bytes   从原始输入流读取的字节
     * @param charset 解码正文使用的字符集
     */
    private record Body(byte[] bytes, Charset charset) {
        /**
         * 按请求字符集解码原始字节。
         *
         * @return 尚未脱敏的正文
         */
        String text() {
            return new String(bytes, charset);
        }
    }

    /**
     * 当前包装器与请求属性共享的缓存，每次读取均从头开始。
     */
    private final Body body;

    /**
     * 立即读取请求体并保存缓存。未声明字符集时使用 UTF-8，长度未知时读至流末尾。
     *
     * @param request 输入流尚未消费的请求
     * @throws UncheckedIOException     读取原始请求体失败
     * @throws IllegalArgumentException 请求声明的字符集非法或不受支持
     */
    public BufferedRequestWrapper(HttpServletRequest request) {
        super(request);
        String encoding = request.getCharacterEncoding();
        Charset charset = encoding == null ? UTF_8 : Charset.forName(encoding);

        try {
            int length = request.getContentLength();
            ServletInputStream in = request.getInputStream();
            byte[] bytes = length < 0 ? in.readAllBytes() : in.readNBytes(length);
            body = new Body(bytes, charset);
            request.setAttribute(BODY_ATTRIBUTE, body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 仅查询请求属性，不尝试读取原始输入流。调用方应在记录日志前脱敏。
     *
     * @param request 可能经过多层包装的请求
     * @return 缓存的正文，未缓存时返回空字符串
     */
    static String cachedText(HttpServletRequest request) {
        return request.getAttribute(BODY_ATTRIBUTE) instanceof Body cached ? cached.text() : "";
    }

    /**
     * 创建独立的阻塞式输入流。
     *
     * @return 从缓存首字节开始读取的新流
     */
    @Override
    public ServletInputStream getInputStream() {
        return new BufferedServletInputStream(body.bytes());
    }

    /**
     * 使用缓存时确定的字符集创建读取器。
     *
     * @return 从正文开头读取的新字符流
     */
    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), body.charset()));
    }
}
