package com.ajaxjs.framework.i18n;

import com.ajaxjs.framework.spring.DiContextUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.ObjectUtils;
import org.springframework.util.StringUtils;

import java.util.Enumeration;
import java.util.Locale;

/**
 * Provides internationalization (i18n) utilities for retrieving localized messages
 * based on the current HTTP request's preferred language.
 *
 * <p>Messages are resolved from Spring's {@link Environment} using the key format:
 * {@code key.locale.index}, for example {@code greeting.en_US.title}.</p>
 *
 * <p>If no localized message is found, the specified default text is returned.
 * Optional format arguments can be used to format the resolved message.</p>
 */
@Component
@RequiredArgsConstructor
public class Inter18n {
    /**
     * Extracts the preferred locale from the HTTP request's {@code Accept-Language} header.
     * 从请求中提取 Accept-Language
     *
     * <p>The first locale returned by {@link HttpServletRequest#getLocales()} is used,
     * as it represents the client's highest-priority language preference.</p>
     *
     * @param request the current HTTP request
     * @return the preferred locale, or the JVM default locale if no locale is available
     */
    public static Locale extractLocale(HttpServletRequest request) {
        Enumeration<Locale> locales = request.getLocales();

        // returns the first one
        return locales.hasMoreElements() ? locales.nextElement() : Locale.getDefault();
    }

    /**
     * Extracts the preferred locale from the current HTTP request.
     *
     * <p>The request is obtained through {@link DiContextUtil#getRequest()}.</p>
     *
     * @return the preferred locale, or the JVM default locale if no locale is available
     * @throws NullPointerException if no current HTTP request is available
     */
    public static Locale extractLocale() {
        return extractLocale((DiContextUtil.getCxtReq()));
    }

    private final Environment environment;

    private static final String DEFAULT_LOCALE = "en_US";

    /**
     * Retrieves a localized message using the current request locale.
     *
     * <p>The property key is constructed using the following format:</p>
     * <pre>
     * key.locale.index
     * </pre>
     *
     * <p>For example, given {@code key = "message"}, {@code locale = "en_US"}
     * and {@code index = "welcome"}, the property key will be:</p>
     * <pre>
     * message.en_US.welcome
     * </pre>
     *
     * <p>If the property does not exist or contains no text, {@code defaultText}
     * is used instead. If format arguments are provided, the resulting message
     * is formatted using {@link String#format(String, Object...)}.</p>
     *
     * @param key         the message key prefix
     * @param index       the message index or identifier
     * @param defaultText the fallback message when no localized text is found
     * @param args        optional arguments used to format the message
     * @return the localized or default message, optionally formatted
     */
    public String getText(String key, String index, String defaultText, String... args) {
        Locale locale = extractLocale();
        String localeStr;

        if (locale == null)
            localeStr = DEFAULT_LOCALE;
        else {
            localeStr = locale.toString();

            if (!StringUtils.hasText(localeStr))
                localeStr = DEFAULT_LOCALE;
        }

        key += "." + localeStr + "." + index;
        String msg = environment.getProperty(key);
        msg = StringUtils.hasText(msg) ? msg : defaultText;

        if (!ObjectUtils.isEmpty(args))
            msg = String.format(msg, args);

        return msg;
    }

    /**
     * Custom HTTP Header
     */
    public static final String LANGUAGE_HEADER = "language";

    /**
     * 获取当前请求的语言设置。
     *
     * <p>该方法从HTTP请求头中获取语言标识，若请求上下文不存在或语言头为空，
     * 则默认返回中文（ZH）。</p>
     *
     * <p><strong>处理流程：</strong></p>
     * <ol>
     *   <li>从 Spring 上下文获取 HttpServletRequest 对象</li>
     *   <li>若请求对象为空（如JUnit测试等非Web上下文），返回默认语言ZH</li>
     *   <li>从请求头中获取语言标识（{@code LANGUAGE_HEADER}）</li>
     *   <li>若语言头为空，返回默认语言ZH</li>
     *   <li>将语言标识转换为大写后，通过{@link Language#valueOf(String)}获取对应的枚举值</li>
     * </ol>
     *
     * @return 当前请求的语言枚举值，默认为{@link Language#ZH}
     * @throws IllegalArgumentException 如果语言头值无法匹配任何{@link Language}枚举常量
     * @see DiContextUtil#getRequest()
     * @see Language
     */
    public static Language getLanguage() {
        HttpServletRequest request = DiContextUtil.getRequest();

        if (request == null) // might be called from a non-web context, such as junit test
            return Language.ZH;

        String language = request.getHeader(LANGUAGE_HEADER);

        if (language == null)
            return Language.ZH;

        if (language.equalsIgnoreCase("zh-tw"))
            return Language.CH;

        return Language.valueOf(language.toUpperCase());
    }
}
