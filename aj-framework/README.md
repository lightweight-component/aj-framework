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
| `aj.request-log.enabled` | `false` | 注册 `RequestLogger`，记录请求参数、耗时、状态码和可用的响应结果。 |
| `aj.request-log.log-body` | `false` | 仅在启用请求日志时缓存并记录符合条件的 JSON 请求正文。该项不控制查询参数、表单参数和响应结果。 |

两个开关同时开启时，过滤器才会缓存长度已知、未声明内容编码且不超过 1 MiB 的 JSON 请求正文。
日志按字段名脱敏，参数最多记录 4 KiB，请求和响应正文各最多记录 8 KiB。业务收发的数据不受日志截断影响。
已有手动注册的项目迁移时，请移除重复的过滤器和拦截器注册，并检查同名执行器 Bean。

## 统一响应包装

`aj.unified-response.enabled` 默认开启。要让普通接口直接返回控制器的原始结果，在 `application.yml` 中设置：

```yaml
aj:
  unified-response:
    enabled: false
```

关闭后，`UnifiedResponseAdvice` 不再自动包装、补齐 TraceId 或向请求日志提供响应结果。链路追踪和全局异常处理仍然生效，手动返回的 `ResponseResultWrapper` 保持原样。仅需跳过个别接口时，可保留默认配置并使用 `@PureOutput`。

## 启动耗时统计

`StartupTimeMetric` 默认关闭。需要排查启动耗时时，在 `application.yml` 的 `aj` 节点下开启以下配置。

```yaml
aj:
  startup-time-metric:
    enabled: true
```

开启后，应用在 Spring 容器刷新完成时按耗时降序输出 Bean 实例化和初始化统计。使用旧配置的项目请将 `aj-framework.startupTimeMetric.enabled` 改为 `aj.startup-time-metric.enabled`。
