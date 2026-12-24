# CHM 双锁候选的发布协议

本次新增修改（2026-11-18）。实现位于测试源码 `ConcurrentHashMapDeduplicatingBlockingQueue`。这是有界 FIFO、queued-only 去重队列，不是任意元素集合，也不依赖 CHM 的遍历顺序。

## 存储与锁

CHM 的 key 为每次入队独立创建的 Entry，保存缓存 hash、原始去重键、原元素；value 为 Node，保存 Entry、FIFO next 和逻辑序号。head/tail 指向同一节点链，head 是不含 Entry 的哑节点。没有另一份存放排队元素的数组或集合。迭代器的临时快照只捕获 Entry。

putLock 保护所有生产者和 close；takeLock 保护所有消费者及 drain 回调。查重、工厂运行期间消费者可前进，drain 回调期间生产者和 close 可前进。contains/remove/clear/snapshot 同时取两把锁，固定 put→take 顺序。生产者内部仍串行；不能称为全无锁或只在 await 时加锁。

## 原子状态与线性化

state 的低 32 位为 count，高 32 位为 dequeueSequence。入队最终 getAndIncrement 发布 Node；出队 getAndAdd(0xffffffff) 同时令队头序号 +1、count -1。drain 完成目标集合的正常 add 前缀后，使用一次对应倍数的原子更新发布该前缀；后续 add 抛异常不会删除失败项。

入队节点序号为 lookup 所见 dequeueSequence + count。持有 putLock 时，只能有消费者前进，这个和保持不变，因此慢工厂返回后该序号仍是 FIFO 尾部。消费者从已发布的 count 读取节点，通过 AtomicLong 的发布/获取建立 next 链的可见性。

队头序号同时决定 key 的逻辑成员资格：序号距当前队头在 [0,count) 中才是 queued。生产者按 state→map.get→volatile Entry→state 读取；若 state 变化则重试。Map 可能已经物理删掉旧节点，所以仅检查一次 count 会给出过期的 full/duplicate 结果；前后核验不可省略。持有 putLock 时最多发生 capacity 次消费，capacity <= 2^29，不能绕完整 32 位序号一圈，因此此处无状态 ABA。

物理 map 删除在逻辑出队之后，使用 query.equals(storedKey) 的内部身份查询；query 永不存入 Map、永不对外暴露。其 hash 使用缓存值，equals 只认旧 Entry 身份，remove 还条件匹配旧 Node。于是业务回调不会在出队发布后抛异常，旧消费者也不会删除后来同 key 的新节点。生产者重入前移除退役旧代际，再放入新 Entry，避免 CHM 替换 value 时继续保存旧 key 对象。

任意位置 remove 持双锁，在链接删除后将后继序号减一，只减 count，不推进 dequeueSequence；clear 持双锁清空映射、链接和 Entry，推进相应队头序号。32 位边界通过模块整数运算保持距离，已有定向回绕测试。

## 异常、身份与通知

非 Comparable 内部键阻止树化调用业务自然排序，缓存 hash 避免内部重算业务 hash。插入的业务 equals、factory、keyExtractor 均在链接/原子状态发布之前完成；允许先清理已经逻辑退役的旧映射。不同实现内部回调次数不作为公共契约。

每次入队新建 Entry；快照 remove 只认捕获的 Entry 身份，同对象再次入队也有新身份。出队清空 Node.entry，断开旧哑节点，快照不保存 Node，因此不会把活链或最后消费的元素留在空队列里。外部快照仍可保留其捕获元素。

空→非空通知消费者；消费后若还有元素，消费者传递通知。满→非满通知生产者，生产者也在存在可用容量时移交通知。新 key 发布会唤醒全部等待生产者，因为同 key 等待者可能在重新满容量时仍应以 duplicate 结束。跨端取锁在释放本端锁之后进行；close 仅取 putLock 并唤醒生产者。

具体验证及限制见 [修复审查](CHM_QUEUE_REVIEW.md)。本协议不以 CHM 的 size 作为队列容量，不承诺业务回调重入、可变键、异步 Thread.stop 或致命资源错误的恢复。
