# ConcurrentHashMap 队列审查与修复（2026-11-18）

**本次新增修改：已修复树化异常导致的 Map/FIFO 不一致，并把 CHM 从全局单锁改成生产/消费双锁。** 生产 `DeduplicatingBlockingQueue` 未修改；CHM、LHM 仍是测试用实现。完整 verify 已通过 145 项测试（队列 133、示例 12），功能通过不代表性能验收。

## 已复现的旧版缺陷

旧版 `insert()` 先执行 `entries.put(rawKey, node)`，随后才链接 FIFO，错误地假定 Map 抛异常一定没有写入。

Microsoft Java 21.0.12 上，稳定 equals/hashCode、hashCode 全为 0、compareTo 抛 IllegalArgumentException 的不可变 key，在 CHM 第 10 项插入时触发树化。JDK 已追加桶节点，但 treeifyBin 抛异常，尚未完成 addCount 或队列链接。

```text
accepted=9, reportedSize=9, returnsFailedAsCanonical=true, failedInFifo=false
after draining accepted items: size=0, peek=null, ghostCanonical=true
```

原始审查证据在 `work/chm-queue-review-20261118-c1177405/`，保持不变。初版通过的 132 项测试没有覆盖此输入。

本次还用冻结的旧 LHM 独立复现了同类问题：树化异常后，其 LinkedHashMap 顺序链接与计数失配，snapshot 路径在 `LinkedHashMap.valuesToArray` 抛 ArrayIndexOutOfBoundsException。日志保存在本轮 `old-probe.log`；因此额外修复 LHM 对照的内部键表示，不能继续以这个缺陷版本作为可信 oracle。

## 本次修复

- 两个 Map 实现都使用缓存 hash 的非 Comparable 内部键，只将业务 equals 用于去重，不把业务 compareTo 交给 Map。哈希或相等性回调失败发生在发布新元素之前；不使用 catch/remove 假装回滚已损坏的 Map 计数。
- CHM 的 putLock 串行化生产者、惰性工厂和 close，takeLock 串行化消费者与 drain；全局集合操作按 put→take 加双锁。正常 Map 插入、读取可与消费者的 Map 删除重叠。它仍不是“仅阻塞时加锁”或多生产者无锁队列。
- 原子 packed state 同时发布数量与队头序号，出队释放容量时旧 key 同时失效；查重读取前后核验状态，识别并忽略退役代际，避免旧 canonical、虚假满容量与同 key 重入漏洞。
- 物理删除使用仅内部可见的身份查询与旧 Node 条件匹配，不调用业务 hashCode/equals，不会误删新的同 key 入队。旧 key 必须先移除再 put，避免 CHM 替换 value 时保留旧 key/旧元素。
- 快照保存独立 Entry 身份，出队清空哑节点的 Entry，旧快照不会沿 Node 链保留整个活队列。非队头删除在双锁内修正后继序号。
- 两端的 Condition 通知在释放本端锁之后进行跨锁操作；保留同 key 等待者通知、失败后容量移交、关闭与中断语义。

协议细节见 [CHM 并发协议](CHM_QUEUE_DESIGN.md)。

## 验证与范围

新增 `ConcurrentHashMapQueueRegressionTest` 覆盖：32 个抛 compareTo 的碰撞键、树桶无业务回调的删除、工厂暂停时消费者完成、drain 目标暂停时生产者与 close 完成、查重期间出队、满容量旧快照重试、暂停物理删除后的同 key 重入，以及 32 位序号回绕、内部删除与旧迭代器。

原有三实现共享 API/阻塞/异常测试、12,288 步顺序对照、每实现 1,500 组普通并发历史及 900 组工厂/关闭历史保留。原有独立 List 模型的 900 组 drain 历史现在也覆盖 CHM；原生产实现测试仍保留。

功能证据、冻结源码/JAR 和新性能诊断放在 `work/chm-queue-fix-20261118-v2/`。性能结果见[修复后对照](baselines/2026-11-18-chm-queue-fix/README.md)。旧性能测量仍只描述原冻结版本，不修改旧数值。

**风险/边界：**有限测试不是形式化证明；业务键仍须稳定且回调不重入。不承诺 JVM 致命资源错误下的事务回滚。双锁允许两端重叠，但同一端、CHM 冲突桶和跨端通知仍可能等待；其复杂度与分配成本高于 LHM。95% LBQ 目标仍未完成，未替换生产实现。
