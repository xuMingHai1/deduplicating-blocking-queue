# DeduplicatingBlockingQueue — Java 21

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

目标：有界、线程安全、全局 FIFO、仅排队期间按 `equals/hashCode` 去重；在线程池场景下，相等任务共享同一个排队中的 Future。性能目标为已约定的线程池基准中，吞吐不低于裸 `LinkedBlockingQueue` 的 95%。

**当前版本是候选：9 组队列测试和 9 组线程池测试通过，95% 吞吐门槛未通过。** 线程池六组配置只有两组均值达到门槛。性能验收结果、原始数据和限制见 `benchmark/RESULTS.md`（归档附件）；功能通过不等于性能达标。

## 本次新增修改（2026-11-03）

本目录接续聊天“分析去重阻塞队列难点”中尚未交付的独立队列候选。原目录文件和历史测量未改动。

- `DeduplicatingBlockingQueue.enqueue/insertWaiting`：修复满队列上多个等 key 生产者无法全部结束等待的问题。新入队也会改变“key 已存在”这个等待条件，因此有等待者时唤醒所有生产者，让重复项及时返回。
- `insertWaiting`：等待者因 `equals()` 异常退出时，如果有空闲容量，将唤醒机会传给其他等待者。
- `acquireLock/acquireInterruptibly`：移除队列自己增加的 16 次 `tryLock` 自旋，使用 `ReentrantLock` 的正常等待路径。短筛查支持此选择，最终测量另见报告。
- 构造器：在分配数组前拒绝超过 `2^29` 的容量，保证开放寻址索引至少有一半空槽，避免极端容量下查找绕圈不终止。
- `DeduplicatingBlockingQueueTest`：新增上述阻塞/异常回归测试和容量边界测试；保留顺序模型、回绕、FIFO 和压力测试。
- 补齐说明、验证脚本、JMH 构建/运行脚本及源码绑定证据。`DeduplicatingThreadPool` 延续原有适配逻辑。

## 独立使用

只需复制 `DeduplicatingBlockingQueue.java`，没有第三方运行依赖。

```java
var queue = new DeduplicatingBlockingQueue<String>(1024);
String first = new String("customer-123");
String canonical = queue.offerOrGet(first);
assert queue.offerOrGet(new String("customer-123")) == canonical;
assert queue.take() == first; // FIFO 取出，同时解除这个 key 的去重
assert queue.offer("customer-123"); // 可以立即重新入队
```

可选择独立的不可变 key：

```java
record Job(String id, String payload) {}
var queue = new DeduplicatingBlockingQueue<Job>(1024, Job::id);
Job original = new Job("a", "first payload");
queue.offerOrGet(original);
assert queue.offerOrGet(new Job("a", "later payload")) == original;
```

这会保留先入队的元素，不合并或替换后来的 payload。

| 方法 | 行为 |
|---|---|
| `offer(e)` | 新元素入队返回 true；重复或满队列返回 false |
| `put(e)` | 重复则直接返回；仅在新 key 且队列满时等待，可中断 |
| `offer(e, timeout, unit)` | 重复立即返回 false；新 key 等待容量，超时返回 false |
| `offerOrGet(e)` | 返回实际排队的原对象；重复返回旧对象；新 key 遇满队列返回 null |
| `offerOrGet(key, factory)` | 同上，仅在确定需要新元素时调用 factory；工厂在生产者锁内执行 |
| `take()` / `poll(...)` | FIFO 取出，在同一个原子发布点释放容量和去重资格 |
| `contains` / `remove` | 按元素的 equals 匹配，不按自定义 keyExtractor 匹配 |
| `iterator()` | 队列快照；remove 只移除该次入队，不误删相同对象后来重新入队的记录 |
| `drainTo` / `clear` | 批量取出或清空，同时释放相关 key；drain 目标失败时保留尚未转移的元素 |
| `closeForInsertions()` | 拒绝后续插入并唤醒阻塞生产者；消费者可继续取完队列 |
| `trimRetired()` | 释放已出队但尚未清理的引用，不删除仍排队的元素 |

`add(e)` 继承 `AbstractQueue` 行为：offer 返回 false 时抛出 `IllegalStateException`，包括重复项。插入方法在关闭后抛出 `RejectedExecutionException`。不接受 null 元素或 null key。容量范围为 1 至 `2^29`，实际可用上限受堆内存限制。

## 固定虚拟工作线程池

一并复制 `DeduplicatingThreadPool.java`。适配器提前启动固定数量的 Java 21 虚拟工作线程：

```java
record Refresh(String id) implements Runnable {
    public void run() { /* 同步该 id 的数据 */ }
}

var pool = new DeduplicatingThreadPool(8, 4096);
try {
    var a = pool.submit(new Refresh("customer-123"));
    var b = pool.submit(new Refresh("customer-123"));
    // 只有第一项仍在排队时，a == b；一旦出队，允许接受新任务。
    a.get();
    b.get();
} finally {
    pool.shutdown();
    if (!pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)) {
        pool.shutdownNow();
    }
}
```

`submit` 在锁外预先创建 Future；`submitLazy` 在命中重复项时不创建新 Future，可用于重复较多的流量。两者互相共享同一个已有 Future。新 key 遇满队列时抛出拒绝异常，已有 key 仍能返回原 Future。关闭后所有提交都被拒绝。

**风险：不要把独立队列直接放进任意现有 ThreadPoolExecutor 并期望 submit 自动去重。** 标准 submit 会创建不同 FutureTask，execute 可能绕过队列，offer(false) 又可能触发拒绝或增加工作线程。共享 Future 必须通过本适配入口完成。

## 并发结构与限制

生产者和消费者分别使用一把非公平锁；环形数组和开放寻址哈希索引预分配。一个 AtomicLong 同时保存元素数量和出队序号，使“释放容量”和“解除去重”具有同一个生效时刻。索引只由生产者锁保护；已出队记录可分批清理，查找根据已发布的有效范围忽略这些记录。详细审查说明见 `CONCURRENCY.md`（归档附件）。

- **风险：**key 的 equals/hashCode 在排队及与该 key 重叠的操作完成前必须稳定。推荐不可变 key；相等的 key 必须具有相同 hashCode。
- **风险：**key 提取、equals/hashCode、工厂和 drain 目标回调不得重入本队列；它们应快速、无阻塞、无副作用。相同哈希的大量不同 key 保持正确，但会降低性能。
- **风险：**竞争时最多保留容量数量的已出队记录及其 key 引用，直到后续插入、主动 trim、clear 或关闭后的清理。size 为零不代表所有历史引用已立刻释放。
- **风险：**共享 Future 的取消影响所有持有者；取消的排队 Future 仍是该 key 的代表，直到被取走。
- FIFO 保证成功入队的取出顺序；多个工作线程不保证业务代码开始或完成顺序。
- `closeForInsertions` 不是消费端终止信号，空队列上的 take 仍会等待。线程池适配器负责 shutdown/中断；独立使用者应管理消费者生命周期。
- 虚拟线程不会单独维持 JVM 存活。`close()` 只发起 shutdown，不等待终止；退出程序前应等待 Future 或 awaitTermination。

## 验证与复现

使用 JDK 21+ 和 PowerShell 7：

```powershell
pwsh -File .\verify.ps1 -JdkHome 'C:\path\to\jdk-21'
```

脚本使用 `--release 21 -Xlint:all -Werror` 编译，运行断言并启用 `jdk.tracePinnedThreads=full`。本次记录见 `verification.log`。测试包括 100,000 次 FIFO 传输、40,000 次 MPMC 唯一传输、80,000 次线程池提交，以及 1,500 组并发历史与顺序模型的匹配。它们不能穷尽 Java 内存模型允许的所有调度。

JMH 1.37 可通过 `benchmark/pom.xml` 构建：

```text
cd benchmark
mvn package
java -jar target/benchmarks.jar "Queue(Pool|Transfer)Benchmark" -p tokens=0 -prof gc -foe true -rf json -rff results.json
```

也可使用现有的四个 JAR：`jmh-core-1.37.jar`、`jmh-generator-annprocess-1.37.jar`、`jopt-simple-5.0.4.jar`、`commons-math3-3.6.1.jar`，运行本次实际使用的脚本：

```powershell
pwsh -File .\benchmark\run.ps1 -JdkHome 'C:\path\to\jdk-21' `
  -LibraryDirectory 'C:\path\to\jmh-libraries' -ResultDirectory '.\benchmark\new-run'
```

结果目录必须是新路径，以保留历史证据。脚本自动创建局部 java.io.tmpdir、记录源码和依赖 SHA-256、Java 版本、完整参数及退出码。默认同时运行线程池完成吞吐和独立队列传输两个基准，各覆盖 1/8/32 个提交线程、1/8 个虚拟消费者。两边均为容量 4096、零重复、每批 64 项、512 MiB 堆、2 forks、每 fork 3×1 秒预热和 5×1 秒测量。Maven 入口本次未实际运行。
