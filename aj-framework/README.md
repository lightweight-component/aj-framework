# Base library for Spring Starters in the AJ Framework

## 链路追踪与请求日志

加载框架自动配置后，`TraceXFilter` 和 `TracedTaskExecutor` 始终注册，无需 YAML 开关。
过滤器在首次请求和 MVC 异步派发时设置 TraceId，退出时恢复 MDC。
框架启用 `@Async`，将追踪线程池注册为 `applicationTaskExecutor`，别名为 `tracedTaskExecutor`。
默认的 `@Async` 任务和 MVC `Callable` 使用此线程池，线程池参数沿用 `spring.task.execution`。
显式指定其他执行器的任务和使用公共线程池的任务不自动经过此线程池。

请求日志默认关闭。需要同时记录请求信息和 JSON 请求正文时，在应用的 `application.yml` 中加入以下配置。

```yaml
aj:
  request-log:
    enabled: true
    log-body: true
```

| 配置项 | 默认值 | 作用 |
| --- | --- | --- |
| `aj.request-log.enabled` | `false` | 同时注册 `RequestLogger` 和 `ResponseLogAdvice`，记录请求参数、耗时、状态码和可用的响应结果。 |
| `aj.request-log.log-body` | `false` | 仅在启用请求日志时缓存并记录符合条件的 JSON 请求正文。该项不控制查询参数、表单参数和响应结果。 |

两个开关同时开启时，过滤器才会缓存长度已知、未声明内容编码且不超过 1 MiB 的 JSON 请求正文。
只开启 `aj.request-log.enabled` 即可记录响应。Spring MVC 将 JSON 或纯文本正文交给消息转换器前，`ResponseLogAdvice` 采集此时的返回值。开启统一包装时记录包装后的结果，关闭或跳过包装时记录原始结果。
附件、流式输出、无正文响应及直接写入 Servlet 输出流的内容不采集。日志不读取最终发送的 HTTP 字节。
日志按字段名脱敏，参数最多记录 4 KiB，请求和响应正文各最多记录 8 KiB。业务收发的数据不受日志截断影响。
已有手动注册的项目迁移时，请移除重复的过滤器和拦截器注册，并检查同名执行器 Bean。

## 统一异常处理与响应包装

两个开关相互独立，默认均关闭。升级后需要保留原有统一响应格式的项目，请在 `application.yml` 中显式开启两项。

```yaml
aj:
  global-exception-handler:
    enabled: true
  unified-response:
    enabled: true
```

- `aj.global-exception-handler.enabled` 启用 `GlobalExceptionHandler`。单独开启时，异常仍返回统一失败响应，普通接口保留原始结果。关闭时由应用或 Spring MVC 处理异常。
- `aj.unified-response.enabled` 启用 `UnifiedResponseAdvice`，自动包装普通业务结果并补齐 TraceId。`@PureOutput` 仅跳过包装，不关闭响应日志。

两项都关闭时，链路追踪仍然生效，控制器手动返回的 `ResponseResultWrapper` 保持原样。

## 启动耗时统计

`StartupTimeMetric` 默认关闭。需要排查启动耗时时，在 `application.yml` 的 `aj` 节点下开启以下配置。

```yaml
aj:
  startup-time-metric:
    enabled: true
```

开启后，应用在 Spring 容器刷新完成时按耗时降序输出 Bean 实例化和初始化统计。使用旧配置的项目请将 `aj-framework.startupTimeMetric.enabled` 改为 `aj.startup-time-metric.enabled`。
