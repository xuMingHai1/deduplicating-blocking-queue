# API 契约与边界

核心类型：`io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue<E>`。

## 元素与去重

- 有界 FIFO；容量 1 至 `2^29`，实际容量受堆内存限制；构造时预分配环形数组和哈希索引。
- `new DeduplicatingBlockingQueue<>(capacity)` 使用元素 equals/hashCode；第二个构造参数可传入 key 提取函数。
- 不允许 null 元素和 null key。key 在排队及重叠的 key 操作完成前必须稳定；相等 key 必须具有相同 hashCode。
- 只在排队期间去重，取出时立即解除。正在执行或已经完成的工作不属于去重范围。
- 重复提交保留先入队的原对象，不做“最后写入获胜”或内容合并。

## BlockingQueue 方法

`offer(e)` 和带超时 offer 对重复项返回 false；put 对重复项正常返回。**这是一种明确扩展的去重契约**，调用者不能把 false 只解释为队列满，也不能从 put 正常返回推断每次调用都新增了一项。

本次新增说明：带超时 `offer/poll` 的 timeout 不是方法调用耗时的硬上限。当前实现与 Java 21 LinkedBlockingQueue 一样，先可中断地获取对应端锁，再预算条件等待；条件等待结束后必须重新获取锁并检查队列状态。因此即使条件等待已超时，在重新获锁前容量或元素变为可用，仍可能成功。初始获锁排队期间可响应中断，抛出的 InterruptedException 清除中断标记；不要据此推导所有 signal/interrupt 竞争都必然抛异常。

`add(e)` 沿用 AbstractQueue 的失败语义。重复或容量已满时，`offer` 返回 false，`add` 抛 IllegalStateException。

`addAll(source)` 按顺序逐项调用 `add`。遇到重复、容量已满、关闭或回调异常时停止并抛出相应异常，已插入的前缀不会回滚。以自身为来源会抛 IllegalArgumentException。其他空来源返回 false，即使目标已关闭也一样。若希望跳过重复项并在容量不足时返回新增数量，请用 `offerAll`。

`offerAll(collection)` 按源集合顺序尝试入队，不等待容量。先复制集合并计算全部 key 和哈希，准备阶段失败时本次调用不会插入任何元素。随后逐项跳过仍在排队的 key，遇到第一个放不下的新 key 就停止。锁内 `equals` 抛异常时，已发布的前缀仍然有效。即使来源为空也会检查插入是否已关闭。

返回值是实际新增数量，不能当作重试起点。例如提交 `[A, B, A]` 时，若第一个 A 在处理最后一项之前出队，且容量足够，返回值可以是 3。若需要逐项确认接收结果，请使用单项 API。

`offerOrGet(e)` 可区分业务需要的代表对象：新 key 返回 e，重复返回已有对象，新 key 且队列满返回 null。原工厂重载在生产者锁内执行，产物必须提取出与传入 key 相等的 key；重复或满容量路径不执行工厂。null 产物或 null 提取 key 抛 NullPointerException，key 不相等抛 IllegalArgumentException；工厂、提取器或 key 相等性检查抛出的异常原样传播。上述失败不登记本次新元素，并释放生产者锁；不回滚其他线程已完成的消费，也不恢复此前已清理的退休引用。

`offerOrGetOutsideLock(key, factory)` 首次检查时若已有代表就返回该对象，若是新 key 且队列已满则返回 `null`。这两个分支都跳过工厂。其余情况在锁外调用一次工厂并校验结果，再次加锁后先检查关闭，再查重，最后判断容量。此时已有代表则返回该对象，新 key 无空位则返回 `null`，否则入队并返回新对象。工厂或校验失败时直接抛出异常。关闭不等待锁外工厂，复查时若已关闭则抛出 `RejectedExecutionException`。

同 key 的并发调用可能各自构造候选对象。先入队的对象在复查前已出队时，后一次提交可以再次入队。只对允许并发构造、重复执行和丢弃结果的工厂使用该方法，队列不会清理落选对象持有的外部资源。

`contains/remove(Object)` 用探针的 `equals(queuedElement)` 查找，不按 key 提取器查找。不同 key 的相等元素可以同时排队，单次 remove 仅删除 FIFO 顺序中的第一项匹配；同 key 但元素不相等的探针不会匹配。两者在 equals 抛异常时释放两端锁，不删除排队元素。`remove` 和 `clear` 获取两端锁。队头删除直接推进游标并回收。中间删除修复探测链后，原地移动较短一侧。查找和探测链修复最坏仍需线性时间。

当来源是另一个 DeduplicatingBlockingQueue 时，`addAll` 和 `containsAll` 先捕获来源的 FIFO 快照，释放来源锁后再逐项调用目标的 `add` 或 `contains`。来源随后被清空也不会缩短快照。目标可在各项操作之间变化，因此 `containsAll` 返回 true 不保证所有元素曾同时存在于目标中。

`removeAll/retainAll` 按参数集合的 `contains(element)` 判断成员，不按本队列的去重 key 判断。使用采用 equals 成员语义的集合（如 List/HashSet）时，同 key 但元素不相等的探针不会匹配已有代表，而不同 key 的两个相等元素都可匹配。若参数集合采用比较器等其他成员语义，则以该集合的 contains 为准。

`removeAll` 对识别出的 JDK 不可变空列表或空集直接返回 false。除此之外，`removeAll/retainAll/removeIf` 通过快照迭代器逐项删除，不保证整个批次原子执行。成员检查或 predicate 中途抛异常时，先前成功删除的项不会回滚，其容量和 key 已释放；剩余项保持 FIFO。并发新入队不保证被本次快照访问；删除仍只针对快照捕获的那次入队。回调可能收到已经出队或被 clear 移除的旧元素；同一对象随后再次入队，也不会被旧快照删除。这三个方法仅在本次调用实际删除了至少一次入队记录时返回 true。若所有匹配项在删除前都已被其他线程取走或清空，则返回 false。不能用一次批量删除确认并发队列已清空。逐项删除可能反复查找和移动元素，整批最坏耗时仍可达平方级。

`toArray()` 返回独立的 FIFO 快照。`toArray(T[])` 复用足够长的目标数组，有余量时把首个多余位置设为 `null`。`forEach` 在释放两把锁后调用传入的操作。遍历中队列发生变化时，已经捕获的快照保持不变。

迭代器是弱一致的队列快照。remove 只针对捕获的那次入队；同一对象被取走再放入，不会被旧迭代器误删。

本次新增修改：`spliterator()` 在调用时捕获 FIFO 快照，后续队列变化不改变该遍历；`stream()` / `parallelStream()` 因而在创建流时捕获快照。遍历声明 ORDERED、NONNULL 及由同一快照数组长度保证的 SIZED/SUBSIZED，不声明 DISTINCT（不同 key 的元素仍可 equals 相等）。本次新增修改：直接捕获元素数组，不再分配 iterator.remove 所需的票据数组；准确长度允许流收集使用定长数组路径，仍不读取单独的实时 size，不作流操作性能保证。

`drainTo` 按源队列 FIFO 顺序调用目标 add。**本次新增说明：**add 正常返回（包括 false）的源项均计入本批移除数，以及正常完成时的返回数量；返回数量不保证等于目标 size 的增量。例如 Set 已有相等对象时可保留自己的代表，源队列仍在本批发布时释放该项的容量和 key；目标的顺序、相等性和对象保留规则由目标集合决定。目标 add 抛异常时，先前正常返回的前缀已移除，抛异常的当前项及未访问后缀仍在源队列；若目标先写入再抛异常，当前原对象可能同时留在两边，不能把重试当作恰好一次转移。目标不得重入队列，也应避免两个队列同时向彼此 drain 导致外部锁环。

当目标的实际类型恰为 ArrayList 时，队列在移除首项前按目标已有大小和本批上限预留容量。若预留失败，本批尚未移除任何元素。子类和其他集合仍逐项调用 dd。关闭后部分排空时，队列会尝试清理已移除项的引用，锁竞争可能推迟清理。此优化不保证所有内存不足场景都能恢复。

本次新增说明：当前 `drainTo` 在开始消费时固定最多转移的数量，并在本批结束或异常退出时一次发布成功移除数。目标回调已返回的前缀在该发布前仍占容量并参与去重；原有空余容量可供另一线程追加，新追加项不属于本批。插入关闭也可先于目标回调返回；此前接受的项仍可消费。目标自身先修改再抛异常的副作用无法由队列回滚。

## 关闭、回收与回调

`closeForInsertions()` 拒绝全部后续插入（包括重复提交），并唤醒等待生产者，插入方法抛 RejectedExecutionException。消费者可继续取完已有元素；关闭不是消费端结束信号，空队列上的 take 仍会等待。独立使用时由调用者管理消费者中断/终止。

`offerOrGet(key, factory)` 的锁内工厂与关闭通过同一生产者锁决定先后。工厂已在锁内开始执行时，关闭等待工厂成功发布或失败释放锁；成功接受的元素仍可消费。提交方法已经被调用、但尚未获得该锁，不保证能赶在关闭前被接受；关闭先发布时，工厂不会执行，已有相同 key 也会被拒绝。入队发布后的消费者通知发生在生产者锁外，所以关闭可能先返回，已接受的提交调用随后才返回；不要用两个方法的返回顺序判断是否接受。

为减少出队与索引回收的相互等待，竞争时最多保留容量数量的已出队记录及其 key 引用。后续插入、`trimRetired()`、clear 或关闭后的清理可以释放它们。空队列不代表所有历史引用都已立即释放。

**风险：**key 提取器、equals/hashCode、锁内工厂及 drain 目标回调应快速、无阻塞、无副作用，不得重入本队列。大量不同 key 使用相同 hashCode 时保持正确，但可能显著降低吞吐。

## 线程池适配

`examples` 提供固定 Java 21 虚拟工作线程适配器：

- submit 和 submitLazy 都按原始 Runnable 的 equals/hashCode 去重；相等的排队任务返回同一个 Future。该对象支持取消、等待和查询结果，不实现 Runnable，调用者不能通过它提前执行排队任务。
- submit 在锁外创建包装；submitLazy 仅在新 key 时创建 Future。两者可混用。
- 新 key 遇满队列抛拒绝异常；已有 key 在满队列仍可返回原 Future。
- 取消的排队 Future 继续作为代表，直到出队；共享取消会影响所有持有者。
- shutdown 接受已入队工作排空；shutdownNow 尝试中断工作线程并取消被排出的 Future。close 仅发起 shutdown。
- 虚拟线程不维持 JVM 存活。若要在退出前等工作线程全部结束，先调用 `shutdown()` 或 `close()`，再确认 `awaitTermination` 返回 `true`。Future 已取消时，任务仍可能在运行。

本次新增说明：submit/submitLazy 的接受边界是队列入队或命中已有代表的时刻，方法返回可晚于 shutdown/shutdownNow。关闭前已入队的 lazy 提交仍返回原规范 Future。关闭后，两种入口均拒绝新 key 和重复 key。

`shutdownNow()` 先排出等待中的任务，再逐个取消其 Future。若 `submit` 或 `submitLazy` 在这两步之间返回，调用者拿到的共享 Future 可能尚未取消。该次 `shutdownNow()` 正常返回时，它排出的所有任务的 Future 均已取消。

`awaitTermination` 返回 `true` 或 `isTerminated()` 为 `true` 只说明工作线程已全部结束。此时另一个线程可能仍在执行 `shutdownNow()`，队列虽已清空，被排出的 Future 却可能尚未完成。若还要确认这些 Future 已取消，须等排出它们的那次 `shutdownNow()` 正常返回，或逐个确认 `isCancelled()`。

`shutdownNow()` 返回被排出任务最初的 Runnable（包括此前已取消但仍排队的任务），不会用重复提交的对象替换它；只尝试中断运行中的任务，不自动取消其 Future，也不保证它已结束。相关定向历史与验证限制见 [lazy 关闭回归证据](baselines/2026-11-06-lazy-shutdown/README.md)。

不能把本队列直接塞入任意 ThreadPoolExecutor 并期待其标准 submit 自动共享 Future。标准 submit 会创建不同 FutureTask，execute 可能绕过队列，offer(false) 也可能触发增加工作线程或拒绝。需要共享 Future 时使用适配入口。
