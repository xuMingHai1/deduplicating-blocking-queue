# Deduplicating Blocking Queue

[![Java 21 CI](https://github.com/xuMingHai1/deduplicating-blocking-queue/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/xuMingHai1/deduplicating-blocking-queue/actions/workflows/ci.yml) · [MIT](LICENSE) · [API 契约](docs/API.md) · [项目导航](docs/PROJECT_LAYOUT.md) · [贡献指南](CONTRIBUTING.md)

A bounded FIFO blocking queue for Java 21. Equal keys share the first queued object until dequeue. The core has no third-party runtime dependencies.

Java 21 有界 FIFO 阻塞队列。多个生产者提交相同 key 时，队列保留最先排队的对象。消费者一旦取走它，相同 key 就可以再次入队。适用于希望合并积压工作、又需要保留先入先出顺序的场景。

核心类型 `DeduplicatingBlockingQueue<E>` 支持平台线程和虚拟线程，第三方运行时依赖为零。仓库另附一个线程池适配示例，展示如何让相等的排队任务共享同一个 `Future`。[线程池示例](examples/src/main/java/io/github/xuminghai1/concurrent/examples/DeduplicatingThreadPool.java)

**当前 POM 版本为 `0.1.0-alpha.6`，采用 MIT 许可证。** 性能目标是在 12 组参考配置中，每组吞吐均达到裸 JDK `LinkedBlockingQueue` 的 95%。主实现仍待通过这项验收。[许可证](LICENSE) · [从源码构建](#构建) · [功能验证范围](docs/baselines/2026-11-19-queue-optimization/README.md) · [性能目标与结果](docs/PERFORMANCE.md)

## 实现要点

- 迭代器删除成功后，用实际删除位置修正下一次查找的起点。仍核对对象身份和插入票据，避免误删重新入队的对象。
- 空队列的流遍历复用空快照。`removeAll` 遇到已知的 JDK 不可变空列表或空集时直接返回 `false`。
- 新增 `offerOrGetOutsideLock`，允许工厂在生产者锁外执行；同 key 只在排队期间共享对象，工厂应允许重复执行和丢弃结果。

## 构建

使用 JDK 21。通过 [Maven Central](https://central.sonatype.com/artifact/io.github.xuminghai1/deduplicating-blocking-queue) 引入已发布版本时，在项目的 `dependencies` 中添加

```xml
<dependency>
  <groupId>io.github.xuminghai1</groupId>
  <artifactId>deduplicating-blocking-queue</artifactId>
  <version>0.1.0-alpha.6</version>
</dependency>
```

也可从 [GitHub Releases](https://github.com/xuMingHai1/deduplicating-blocking-queue/releases) 下载源码归档。解压后使用 Maven 3.9+ 在仓库根目录执行

```text
mvn -B -ntp verify
```

Windows、Linux 和 macOS 使用相同的 Maven 和 Java 命令。构建后，可运行 `java -jar benchmarks/tools/target/queue-tools.jar validate` 验证性能工具。[跨平台命令](docs/PERFORMANCE.md#跨平台命令)

`verify` 运行队列、示例和工具的单元测试，分别打包 JMH 基准和命令行工具。核心 JAR 位于 `queue/target/deduplicating-blocking-queue-0.1.0-alpha.6.jar`。要在另一 Maven 项目中使用本地构建的版本，可先执行 `mvn -B -ntp -pl queue -am install`，再添加依赖 `io.github.xuminghai1:deduplicating-blocking-queue:0.1.0-alpha.6`。

[发布流程与下载验证](docs/RELEASE.md)

## 使用队列

```java
import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;

class Example {
    record Job(String id, String payload) {}

    public static void main(String[] args) throws InterruptedException {
        var queue = new DeduplicatingBlockingQueue<Job>(1024, Job::id);
        Job first = new Job("customer-123", "first");
        queue.offerOrGet(first);
        Job duplicate = queue.offerOrGet(new Job("customer-123", "later"));
        System.out.println(duplicate == first); // true，返回原对象
        System.out.println(queue.take() == first); // true，取出 first
        System.out.println(queue.offer(new Job("customer-123", "next"))); // true，可再次入队
    }
}
```

省略 key 提取器时，队列按元素的 `equals` 和 `hashCode` 去重。

| 方法 | 去重与容量语义 |
|---|---|
| `offer(e)` | 新项入队返回 `true`，重复或满队列返回 `false` |
| `put(e)` | 重复时直接返回，新 key 遇满时可中断地等待容量 |
| `offer(e, timeout, unit)` | 重复时返回 `false`，新 key 可限时等待容量 |
| `offerOrGet(e)` | 返回新入队的元素或已排队的原对象，新 key 遇满返回 `null` |
| `offerOrGet(key, factory)` | 仅在新 key 有空间入队时调用工厂，返回规则同上 |
| `offerOrGetOutsideLock(key, factory)` | 锁外构造后重新查重并检查容量，可能丢弃候选对象 |
| `offerAll(collection)` | 按顺序跳过仍在排队的 key，遇到放不下的新 key 就停止，返回新增数量 |
| `take()`、`poll()` | 按 FIFO 取出，出队时同时释放容量和去重资格 |

**接入风险**　key 在排队和重叠操作期间必须稳定。`offerOrGet(key, factory)` 的锁内工厂、key 提取器、相等性和散列方法、`drainTo` 的目标回调都应快速完成，避免阻塞或重入本队列。关闭插入后，空队列上的 `take()` 仍会等待，调用方需管理消费者退出。竞争时可能暂留已出队引用，可用 `trimRetired()` 主动清理。示例中任一提交者取消共享的 `Future` 都会影响其他持有者。[完整 API 与接入契约](docs/API.md)

## 验证与性能

JUnit 测试覆盖 FIFO、对象身份、工厂异常、阻塞、超时、中断、关闭、批量操作和并发发布。并发回归还检查等待线程能否继续前进，并用有限顺序历史核对操作结果。GitHub Actions 在 Linux 和 Windows 上执行 Java 21 构建验证。[队列测试](queue/src/test/java/io/github/xuminghai1/concurrent) · [CI 配置](.github/workflows/ci.yml)

参考矩阵分别测量队列完成传输的元素数与线程池完成的任务数，涵盖六种生产者/消费者组合。2026 年 11 月 29 日记录的完整测量针对实验性 FIFO 桶环索引。12 组中有 6 组均值达到门槛，通过统计验收的为 0 组。该候选仍处于实验阶段。[性能协议](docs/PERFORMANCE.md) · [逐组测量与候选结论](docs/baselines/2026-11-29-reference-status/README.md)

实现采用预分配环形 FIFO、去重索引和生产/消费双锁。项目导航集中列出源码、设计文档、性能基线和后续工作。[项目导航](docs/PROJECT_LAYOUT.md) · [主体架构](docs/ARCHITECTURE.md) · [路线图](ROADMAP.md)
