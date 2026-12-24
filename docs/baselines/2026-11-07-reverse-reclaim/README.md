# H2 非空退休批次逆序删除：机制成立，未采用

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改仅位于 work/reverse-reclaim-20261107 的隔离源码副本。生产源码未变。
候选 DeduplicatingBlockingQueue.reclaim 仅在非空 snapshot 分支逆序调用 unlinkIndex；保持退休边界、最终游标、触发条件和空队列 O(k) 清理。pending 使用 int 模序号差，受容量上限约束；end 至多减一次容量。索引搬移仍即时更新 indexSlots。

实际方法插桩：容量128，64个相同hash但不相等元素，持有生产锁并由另一线程消费32个，释放锁后 trimRetired。原版搬移1520次，候选1024次；两者剩余32项。计数源码与输出在 evidence.zip，插桩源码单独 javac 编译，未进入随附 benchmark JAR。该结果不是吞吐或全负载收益。

两副本均使用显式 Java21/Maven3.9.16，执行 mvn -B -ntp -Dmaven.repo.local=work\m2 -f <variant>/pom.xml clean verify，exit0。全部既有测试（含顺序历史/进展）保留。新增 ReverseReclaimTest 在每个副本覆盖60个组合：同hash/唯一hash/四种hash，环起点0/110，退休数量1/31/32/63/64，消费序号跨2^32。检查FIFO、活跃项规范对象身份、退休键释放、索引反向映射、退休键重新入队。原版同样通过，测试本身不是候选收益证据。

限制：未专门调度消费者在reclaim读取snapshot后继续消费的竞争；既有并发历史不是穷尽证明。逆序引用清理顺序及分散hash的局部性/算术成本仍需审查、测量；未运行JMH、Control或Reference。95% LBQ目标仍未完成。不采用候选，不替换主工作区产物。

下一步：补充snapshot后继续消费的定向边界验证，再评估是否具备新的Control运行条件；只有稳定Control之后才做未插桩候选与原版的完整比较。不要重复本轮计数实验或把31/32等参数扫成性能搜索。

构建仅有shade重叠资源警告，完整日志、预登记、诊断与源码位于evidence.zip；JAR和源码SHA256见bindings.json。首次日志rg使用Windows路径通配失败，改用-g后读取成功；无构建失败。
