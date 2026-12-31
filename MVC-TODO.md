# MVC 待办与回归检查

范围为 [aj-framework 的 MVC 包](aj-framework/src/main/java/com/ajaxjs/framework/mvc) 及其子包。优先处理客户端可以关闭日志的问题，再减少无须输出日志时的开销。下列建议尚未实现。

## 待处理

### P1 · 日志开关由服务端控制

- [ ] [RequestLogger.preHandle](aj-framework/src/main/java/com/ajaxjs/framework/mvc/filter/RequestLogger.java) 遇到 `silent_log=true` 会提前放行，同时跳过请求日志、完成日志和方法级 MDC 设置。调用者可以自行选择不留这两条记录。
- **建议** 由服务端注解或配置分别控制基本日志、请求正文和响应结果。默认忽略外部静默参数。若旧客户端依赖该参数，提供显式兼容开关。
- **验收** 同一接口带或不带该参数时都保留审计所需的记录。登录接口能关闭正文和结果，仍记录操作名、状态码和耗时。同步更新现有静默请求测试。

### P1 · 避免无用的日志计算

- [ ] [RequestLogger](aj-framework/src/main/java/com/ajaxjs/framework/mvc/filter/RequestLogger.java) 在 INFO 关闭后仍会格式化参数、解析 JSON、处理响应并构造文本框。[TraceXFilter](aj-framework/src/main/java/com/ajaxjs/framework/mvc/filter/TraceXFilter.java) 也会预读符合条件的 JSON。
- **建议** 区分普通日志和操作日志的消费需求。两者都不需要正文时跳过脱敏、序列化和排版。过滤器执行时尚未选定控制器，只有能确认下游也不需要回放时才跳过缓存。
- **验收** 分别覆盖 INFO 开关和操作日志开关的四种组合。用计数器验证无消费者时不会为日志序列化响应，仍能正常绑定 `@RequestBody`、传播 TraceId 并清理 MDC。

### P2 · 校验外部 TraceId

- [ ] [TraceXFilter](aj-framework/src/main/java/com/ajaxjs/framework/mvc/filter/TraceXFilter.java) 目前接受任意非空白的 `x-trace`。该值会进入日志及统一响应。
- **建议** 先核对上游链路格式。可从 1 至 128 位字母、数字、短横线和下划线开始，对非法值重新生成标识。
- **验收** 覆盖缺失、空白、边界长度、超长和非法字符。同一请求的异步派发复用首次确定的标识，下一请求不继承它。

### P2 · 修复字符串响应的内容协商

- [ ] [UnifiedResponseAdvice](aj-framework/src/main/java/com/ajaxjs/framework/mvc/UnifiedResponseAdvice.java) 对字符串响应只检查是否存在允许 JSON 的媒体范围。曾在内嵌 Tomcat 上复现，发送 `Accept: application/json;q=0, */*;q=1` 仍收到 JSON。
- **建议** 按媒体范围的具体程度确定 JSON 的有效权重，同时保留接口显式声明的媒体类型。
- **验收** 上述请求可返回纯文本时返回纯文本。另测只接受 JSON、显式纯文本、缺省 Accept、通配符和无可接受类型的情况。

### P2 · 异常分类与已提交响应

- [ ] [GlobalExceptionHandler](aj-framework/src/main/java/com/ajaxjs/framework/mvc/GlobalExceptionHandler.java) 默认将 `IllegalArgumentException` 归为 400。区分参数绑定失败与服务端内部参数错误，迁移前检查已有业务接口对 400 的依赖。
- [ ] 下载或流式接口写出部分数据后发生异常时，验证异常处理器不会再次设置状态或追加 JSON。现有响应包装器已经检查提交状态，异常处理器仍需单独验证。
- **验收** 请求参数错误保留 400，内部错误不暴露细节。内嵌 Tomcat 测试中先刷新输出流再抛错，检查响应字节、日志及下一次请求的上下文。

### P3 · 评估响应日志重复序列化

- [ ] [RequestLogSanitizer](aj-framework/src/main/java/com/ajaxjs/framework/mvc/filter/RequestLogSanitizer.java) 已限制缓冲区大小。普通响应仍需为日志再次序列化、解析、脱敏和编码。
- **建议** 先测量大集合和常见分页接口的耗时及内存分配，再决定是否只记录条数或摘要。
- **验收** 对比开启和关闭结果日志的开销。确保日志脱敏失败时省略原文，客户端收到的数据、文件下载与流式传输不受影响。

## 独立规划 · Spring Boot Starter

- [x] [AutoConfiguration](aj-framework/src/main/java/com/ajaxjs/framework/spring/AutoConfiguration.java) 显式导入 MVC 组件，始终注册追踪过滤器和线程池。[请求日志配置](aj-framework/README.md) 默认关闭，正文记录单独开启。
- [ ] 评估使用方已声明同名执行器或自行注册 MVC 组件时的兼容策略，避免重复注册。
- [ ] 评估开放日志长度、缓存上限、敏感字段及 TraceId 策略。保留现有默认值并说明兼容性。
- **验收** 使用没有扫描框架包的最小应用，分别测试默认启用、单项关闭和自定义 Bean。确认没有重复注册，每个请求只生成一组日志。

## 当前行为与限制

| 项目 | 当前行为 |
| --- | --- |
| 请求体缓存 | 自动配置下仅当 `aj.request-log.enabled` 和 `aj.request-log.log-body` 都开启时缓存 JSON，最多 1 MiB。未知长度、超限或带 Content-Encoding 的请求直接交给下游。 |
| 请求流 | 支持阻塞式重复读取，不支持 Servlet 非阻塞 ReadListener。 |
| 日志长度 | 参数 4 KiB，请求和响应正文各 8 KiB，按 UTF-8 字节截断。响应日志临时缓冲区超过 64 KiB 时省略结果。 |
| 脱敏 | 按固定字段名匹配，递归处理 JSON 对象和数组。自由文本或未知字段中的敏感内容仍需业务端控制。 |

## 已修复项与回归入口

| 检查项 | 测试 |
| --- | --- |
| 异常按请求隔离、同一工作线程连续处理失败和成功请求、共享响应对象的 TraceId | [TomcatThreadReuseTest](aj-framework/src/test/java/com/ajaxjs/framework/mvc/TomcatThreadReuseTest.java) |
| 多层包装下的 JSON 日志、原始请求体绑定和响应数据完整性 | [TomcatRequestBodyTest](aj-framework/src/test/java/com/ajaxjs/framework/mvc/TomcatRequestBodyTest.java) |
| MDC 清理与线程池传播 | [TraceXFilterTest](aj-framework/src/test/java/com/ajaxjs/framework/mvc/filter/TraceXFilterTest.java)、[TracedTaskExecutorTest](aj-framework/src/test/java/com/ajaxjs/framework/mvc/filter/TracedTaskExecutorTest.java) |
| 日志脱敏和长度上限 | [RequestLogSanitizerTest](aj-framework/src/test/java/com/ajaxjs/framework/mvc/filter/RequestLogSanitizerTest.java) |
| 异常状态码及无正文响应 | [GlobalExceptionHandlerTest](aj-framework/src/test/java/com/ajaxjs/framework/mvc/GlobalExceptionHandlerTest.java)、[UnifiedResponseAdviceTest](aj-framework/src/test/java/com/ajaxjs/framework/mvc/UnifiedResponseAdviceTest.java) |

在仓库根目录运行模块测试。

```shell
mvn -f aj-framework/pom.xml test -DskipTests=false
```
