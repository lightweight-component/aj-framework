package com.ajaxjs.framework.mvc.filter;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * 为请求参数、JSON 正文和响应结果生成日志文本。按字段名脱敏并限制 UTF-8 字节数，
 * 不改写传入的业务对象。任意自由文本中的敏感信息需要调用方另行处理。
 */
final class RequestLogSanitizer {
    /**
     * 查询和表单参数合计的日志字节上限，包含截断标记。
     */
    static final int MAX_PARAMS_BYTES = 4096;
    /**
     * 脱敏后请求正文的日志字节上限。
     */
    static final int MAX_BODY_BYTES = 8192;
    /**
     * 脱敏后响应结果的日志字节上限。
     */
    static final int MAX_RESULT_BYTES = 8192;
    /**
     * 替换敏感字段整个值的掩码。
     */
    private static final String MASK = "******";
    /**
     * 归一化后的敏感字段名集合，匹配时忽略大小写、下划线和短横线。
     */
    private static final Set<String> SENSITIVE_KEYS = Set.of("password", "passwd", "pwd", "token", "accesstoken",
            "refreshtoken", "idtoken", "secret", "clientsecret", "authorization", "apikey", "cookie", "setcookie");
    /**
     * 日志专用 JSON 映射器，拒绝在首个 JSON 值后附加其他标记的输入。
     */
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    /**
     * 工具类只提供静态方法。
     */
    private RequestLogSanitizer() {
    }

    /**
     * 检查字段路径的每一段，支持点号及方括号表示的嵌套参数。
     *
     * @param key JSON 字段名或表单参数名
     * @return 任一段匹配敏感字段时返回 {@code true}
     */
    private static boolean sensitive(String key) {
        // 同时处理 user.password 和 users[0][access_token] 等表单字段。
        for (String part : key.split("[.\\[\\]]+")) {
            String normalized = part.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
            if (SENSITIVE_KEYS.contains(normalized))
                return true;
        }
        return false;
    }

    /**
     * 脱敏并拼接多值参数，转义回车和换行后截断。
     *
     * @param params Servlet 请求的参数映射
     * @return 可写入请求日志的参数文本
     */
    static String params(Map<String, String[]> params) {
        StringBuilder text = new StringBuilder();
        for (var entry : params.entrySet()) {
            if (text.length() > MAX_PARAMS_BYTES)
                break;
            String key = entry.getKey();
            text.append(key).append('=');
            if (sensitive(key)) {
                text.append(MASK);
            } else {
                text.append('[');
                String[] values = entry.getValue();
                for (int i = 0; i < values.length && text.length() <= MAX_PARAMS_BYTES; i++) {
                    if (i > 0)
                        text.append(", ");
                    String value = String.valueOf(values[i]);
                    text.append(value, 0, Math.min(value.length(), MAX_PARAMS_BYTES + 1));
                }
                text.append(']');
            }
            text.append(' ');
        }
        return limit(text.toString().replace("\r", "\\r").replace("\n", "\\n").getBytes(UTF_8), MAX_PARAMS_BYTES);
    }

    /**
     * 解析并脱敏请求正文。解析失败时省略原文，避免暴露凭据。
     *
     * @param body 缓存的 JSON 文本
     * @return 日志正文、空字符串或省略提示
     */
    static String body(String body) {
        if (body.isBlank())
            return "";
        try {
            return sanitizedJson(MAPPER.readTree(body), MAX_BODY_BYTES);
        } catch (RuntimeException invalidJson) {
            return "[JSON 无法解析，已省略]";
        }
    }

    /**
     * 将响应写入容量受限的临时缓冲区，只修改反序列化得到的日志副本。
     *
     * @param result 待记录的响应对象
     * @return 脱敏后的文本，超限或序列化失败时返回省略提示
     */
    static String result(Object result) {
        // 先写入有上限的私有缓冲区，避免大集合完整序列化或直接修改业务 JsonNode。
        ResultBuffer buffer = new ResultBuffer();
        try {
            JsonNode json;
            if (result instanceof String text && looksLikeJson(text)) {
                // 字符串转换器收到的可能已经是 JSON。直接解析，避免重复引用和转义。
                if (text.length() > ResultBuffer.MAX_BUFFER_BYTES || text.getBytes(UTF_8).length > ResultBuffer.MAX_BUFFER_BYTES)
                    return "[响应过大，已省略]";
                json = MAPPER.readTree(text);
            } else {
                MAPPER.writeValue(buffer, result);
                json = MAPPER.readTree(buffer.toByteArray());
            }

            // 控制器原本返回 JSON 字符串时，统一包装后的 data 仍然是字符串。
            JsonNode data = json.path("data");
            if (json instanceof ObjectNode object && data.isString() && looksLikeJson(data.asString()))
                object.set("data", MAPPER.readTree(data.asString()));

            return sanitizedJson(json, MAX_RESULT_BYTES);
        } catch (RuntimeException failed) {
            // 不打印异常消息或原始值，防止序列化失败时泄露敏感内容。
            return buffer.overflow ? "[响应过大，已省略]" : "[响应无法序列化，已省略]";
        }
    }

    /** 兼容以 text/plain 返回的 JSON 对象和数组。 */
    private static boolean looksLikeJson(String text) {
        String trimmed = text.stripLeading();
        return trimmed.startsWith("{") || trimmed.startsWith("[");
    }

    /**
     * 先递归替换敏感字段，再对序列化后的文本进行截断。
     *
     * @param node     可修改的日志副本
     * @param maxBytes 输出字节上限
     * @return 日志文本，截断后可能不再是完整 JSON
     */
    private static String sanitizedJson(JsonNode node, int maxBytes) {
        mask(node);
        return limit(MAPPER.writeValueAsBytes(node), maxBytes);
    }

    /**
     * 原地替换对象及数组中的敏感字段。
     *
     * @param node 日志专用的 JSON 节点
     */
    private static void mask(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.properties().forEach(entry -> {
                if (sensitive(entry.getKey()))
                    object.put(entry.getKey(), MASK);
                else
                    mask(entry.getValue());
            });
        } else if (node.isArray()) {
            node.forEach(RequestLogSanitizer::mask);
        }
    }

    /**
     * 在 UTF-8 字符边界截断，预留三个字节添加省略标记。
     *
     * @param bytes    UTF-8 编码的文本
     * @param maxBytes 包含省略标记的字节上限，至少为 3
     * @return 未超限的原文或带省略标记的前缀
     */
    private static String limit(byte[] bytes, int maxBytes) {
        if (bytes.length <= maxBytes)
            return new String(bytes, UTF_8);

        int end = maxBytes - 3;
        while ((bytes[end] & 0xc0) == 0x80)
            end--;
        return new String(bytes, 0, end, UTF_8) + "...";
    }

    /**
     * 限制响应日志的中间序列化大小。达到上限后拒绝继续写入，避免遍历完整的大集合。
     */
    private static final class ResultBuffer extends ByteArrayOutputStream {
        /**
         * 脱敏前可暂存的响应字节上限，独立于最终日志长度。
         */
        private static final int MAX_BUFFER_BYTES = 64 * 1024;
        /**
         * 是否曾因写入超限而中断序列化，用于区分超限与其他序列化失败。
         */
        private boolean overflow;

        /**
         * 在分配更多空间前检查本次写入。
         *
         * @param length 拟追加的字节数
         * @throws IllegalStateException 写入后将超过缓冲区上限
         */
        private void checkSize(int length) {
            if (length > MAX_BUFFER_BYTES - count) {
                overflow = true;
                throw new IllegalStateException("Response log buffer limit exceeded");
            }
        }

        /**
         * 检查容量后写入单个字节。
         *
         * @param value 低八位为待写字节
         * @throws IllegalStateException 缓冲区已满
         */
        @Override
        public void write(int value) {
            checkSize(1);
            super.write(value);
        }

        /**
         * 检查整段数据的容量后写入。
         *
         * @param bytes  源数组
         * @param offset 起始下标
         * @param length 写入字节数
         * @throws IllegalStateException 本次写入将超过缓冲区上限
         */
        @Override
        public void write(byte[] bytes, int offset, int length) {
            checkSize(length);
            super.write(bytes, offset, length);
        }
    }
}
