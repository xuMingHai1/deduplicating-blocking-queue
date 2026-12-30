# 三种去重队列的正确性对照

**本次新增修改（2026-11-18，审查后修复）：**CHM 已改为生产/消费双锁，并修复业务 Comparable 树化异常。LHM 陪跑保留一把锁和两个 Condition，同时修复相同的内部键风险。完整 verify 通过 **145 项测试**（队列 133、示例 12），零失败、错误或跳过。生产队列源码未变。

两个 Map 实现位于 `queue/src/test/java/io/github/xuminghai1/concurrent/`，仅参与测试，不进入生产 JAR。`QueueImplementation` 负责测试接线，不给生产 API 增加依赖。

## 当前结构

| 实现 | 元素存储与 FIFO | 锁 |
|---|---|---|
| DeduplicatingBlockingQueue | 环形数组与专用哈希索引 | 生产/消费双锁 |
| LinkedHashMapDeduplicatingBlockingQueue | LinkedHashMap 插入顺序；缓存 hash 的非 Comparable 内部键 | 单锁、两个 Condition |
| ConcurrentHashMapDeduplicatingBlockingQueue | CHM Entry 保存原元素，Node value 维护 FIFO 链；原子状态发布数量和逻辑出队序号 | 生产/消费双锁；集合操作持双锁 |

Map 的业务键只要求稳定 equals/hashCode，不要求自然排序。Entry 标识每次独立入队；旧迭代器 remove 不会删除同对象的后来入队。CHM 消费后清空哑节点 Entry，快照保存 Entry 而非链节点，避免旧快照保留整个活队列。LHM 删除直接解除映射。

CHM 正常查重/入队可与出队重叠；工厂仍串行运行在生产锁内，close 与插入串行。它不是仅在 await 时加锁的算法，也不允许多个生产者无锁发布。协议、线性化点、序号回绕与物理回收边界见 [CHM 并发协议](CHM_QUEUE_DESIGN.md)。

## 共同契约

- 有界 FIFO、仅排队期间按 equals/hashCode 去重，保留原规范对象和 Future 身份；支持可选 key 提取器。
- 重复 offer 返回 false，put 正常返回，offerOrGet 返回原对象；满容量也先查重；关闭后拒绝所有插入。
- 工厂只在开放、有容量、无重复键时执行，验证产物键；异常不发布新元素。
- contains/remove 与集合批量操作使用元素相等性，不把去重 key 相等当作 Collection 成员相等。
- 保留部分批量操作失败、drain 目标返回 false、先写后抛异常的语义；不提供跨集合事务或恰好一次保证。
- 条件等待可中断、超时后重查谓词；close 唤醒生产者，不是消费者结束信号；同 key 等待者也需要通知。

## 默认验证

执行 `mvn -B -ntp verify`，无需额外 profile。本地本轮使用 Java 21.0.12、Maven 3.9.16 与 `-Dmaven.repo.local=work/m2`。

| 测试 | 覆盖 |
|---|---|
| DeduplicatingBlockingQueueReferenceTest | 三实现 API；12,288 步固定种子操作；主实现和 CHM 分别对照 LHM，共 24,576 次结果比较 |
| DeduplicatingBlockingQueueReferenceBlockingTest | 三实现共享 Condition 等待、同 key 生产者、消费者通知、释放容量、close 与中断 |
| DeduplicatingBlockingQueueTest | 每实现 1,500 组普通并发历史及 900 组工厂/关闭历史，由独立 List 模型判断 |
| DeduplicatingBlockingQueueInsertionCallbackTest | 三实现提取器/hashCode/equals 失败、锁释放与恢复 |
| DeduplicatingBlockingQueueDrainTargetTest | 三实现及裸 LBQ 的目标集合副作用语义 |
| DeduplicatingBlockingQueueDrainHistoryTest | ARRAY 和 CHM 各 900 组 drain/插入/关闭等交错；目标先写后抛异常的定向历史，用首次 add 和抛错时序约束前缀选择与移除发布，核对失败项及重入队对象身份 |
| ConcurrentHashMapQueueRegressionTest | 工厂成功后 Map 插入失败时的 FIFO 一致性、Comparable 树化、两端回调重叠、查重/出队竞态、满容量重试、延迟物理删除同 key 重入、无业务回调删除、序号回绕及旧迭代器 |

测试比较返回值、异常类型、工厂次数、FIFO、对象身份、size、remainingCapacity 与关闭状态。并发测试分别检查合法历史和进展，不要求各实现恰好选择相同调度。原生产实现的发布、工厂、超时、回收测试均保留。

## 边界与证据

**风险：有限陪跑不等于形式化证明，也不代表所有行为完全等价。**LHM 单锁仍会在工厂时阻挡消费者、在 drain 回调时阻挡生产者；它不能否定双锁允许的重叠。内部回调次数和引用回收时机也不要求相同。三个实现都遵守稳定键、回调不重入的输入约束。

旧版树化失败及修复说明见 [审查记录](CHM_QUEUE_REVIEW.md)。新原始日志、源码、生成类和 JAR 放在忽略目录 `work/chm-queue-fix-20261118-v2/`；旧证据保留。完整性能对照见[修复后测量](baselines/2026-11-18-chm-queue-fix/README.md)，功能测试不作性能验收，95% 裸 LBQ 目标仍未完成。

下面保留修复前各轮记录；其中“单锁 CHM”“132 项”等仅描述对应冻结版本。
## 首轮验证（主实现与 LinkedHashMap）

Java 21.0.12、Maven 3.9.16，执行 `mvn -B -ntp -Dmaven.repo.local=work/m2 verify` 成功：队列 104 项、示例 12 项，共 116 项 JUnit invocation，零失败、错误或跳过。主队列源码未变。验证后仅整理测试缩进及说明文档。

原始 Maven 日志、Surefire 报告、源码副本及 SHA-256 绑定保存在忽略目录 `work/linkedhashmap-reference-20261118-452dd402/`，不会随 Git clone 分发。这些有限检查未发现所测范围内的行为差异，不证明全部并发调度。

## 本次新增验证（加入 ConcurrentHashMap）

同一 Java 21.0.12 / Maven 3.9.16 环境重新执行完整 `verify` 成功：队列 120 项、示例 12 项，共 132 项 JUnit invocation，零失败、错误或跳过。生产队列源码未修改；本次新增 CHM 类与陪跑接线都仅在测试源码中。

| 已执行比较 | 数组双锁主实现 | LinkedHashMap 单锁 | ConcurrentHashMap 单锁 |
|---|---|---|---|
| 同一 12,288 步操作及终态 | 与 LHM 一致 | 对照基准 | 与 LHM 一致 |
| 普通并发历史 | 1,500/1,500 通过 | 1,500/1,500 通过 | 1,500/1,500 通过 |
| 工厂/关闭并发历史 | 900/900 通过 | 900/900 通过 | 900/900 通过 |
| API、原对象身份与快照重入 | 通过 | 通过 | 通过 |
| 指定阻塞、唤醒、中断和异常恢复 | 通过 | 通过 | 通过 |
| 吞吐、延迟、内存及 GC 对比 | 本次未测 | 本次未测 | 本次未测 |

新原始日志、Surefire 报告、源码与编译产物副本及 SHA-256 绑定保存在 `work/concurrenthashmap-reference-20261118-c09334e5/`；首轮证据保留。没有采用新的生产队列，也没有把测试耗时作为性能数据。

## 本次新增性能诊断

2026-11-18 随后按用户要求完成四实现的 62 次独立 JVM 测量，包括六组零重复传输、单线程往返和重复命中。当前 CHM 单锁版本在六组传输中均低于现有队列，但单线程 100% 重复命中的均值高约 14.3%。单线程往返分配约为 ARRAY 0、LHM 56、CHM 64、LBQ 24 B/对。完整均值、两 fork 范围、完成计数与限制见[性能诊断报告](baselines/2026-11-18-map-queue-comparison/README.md)。该诊断不改变 95% 吞吐目标尚未完成的状态。
