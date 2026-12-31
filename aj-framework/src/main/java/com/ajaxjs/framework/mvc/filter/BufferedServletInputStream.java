package com.ajaxjs.framework.mvc.filter;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;

import java.io.ByteArrayInputStream;

/**
 * 基于内存字节数组的阻塞式 Servlet 输入流。每个实例维护自己的读取位置，
 * 允许多个读取者共享同一份缓存。此实现不支持非阻塞回调。
 */
public class BufferedServletInputStream extends ServletInputStream {
    /**
     * 当前读取者独享的字节流及游标。
     */
    private final ByteArrayInputStream inputStream;

    /**
     * 创建一个从头开始读取的游标。
     *
     * @param buffer 共享的请求体字节数组，读取期间应保持不变
     */
    public BufferedServletInputStream(byte[] buffer) {
        this.inputStream = new ByteArrayInputStream(buffer);
    }

    /**
     * 读取下一个字节。
     *
     * @return 0 至 255 的字节值，读到末尾时返回 {@code -1}
     */
    @Override
    public int read() {
        return inputStream.read();
    }

    /**
     * 从当前游标批量读取。
     *
     * @param bytes  目标数组
     * @param offset 写入目标数组的起始位置
     * @param length 本次最多读取的字节数
     * @return 实际读取的字节数，读到末尾时返回 {@code -1}
     */
    @Override
    public int read(byte[] bytes, int offset, int length) {
        return inputStream.read(bytes, offset, length);
    }

    /**
     * 查询当前游标之后的可读数据量。
     *
     * @return 缓存中剩余的字节数
     */
    @Override
    public int available() {
        return inputStream.available();
    }

    /**
     * 检查读取位置。
     *
     * @return 是否已读完全部缓存
     */
    @Override
    public boolean isFinished() {
        return inputStream.available() == 0;
    }

    /**
     * 检查内存中是否还有可立即读取的数据。
     *
     * @return 尚有未读字节时返回 {@code true}
     */
    @Override
    public boolean isReady() {
        return !isFinished();
    }

    /**
     * 此流仅用于阻塞式回放。
     *
     * @param readListener 非阻塞读取监听器
     * @throws UnsupportedOperationException 此实现始终拒绝注册监听器
     */
    @Override
    public void setReadListener(ReadListener readListener) {
        throw new UnsupportedOperationException("Buffered request bodies support blocking reads only");
    }
}
