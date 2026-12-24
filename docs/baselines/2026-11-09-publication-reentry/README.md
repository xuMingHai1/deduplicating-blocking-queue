# Q-COR-02 P3: 同 key 新代表重入

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改仅 PublicationTest.sameKeyReentryPublishesNewRepresentativeAfterAcknowledgedRemoval 及局部辅助方法。核心/构建未改。已检查 membership 现有测试：覆盖移除后重入与规范身份，但使用不可变 record，未覆盖该跨线程普通 payload 协议。

容量1、两个平台线程、20,000轮、20秒截止。消费者仅移除key1的数据，核对普通sequence/value/checksum后提交key2的ack；生产者仅移除ack并检查轮次，然后才创建下一轮同key1的新对象。两个角色通过peek区分消息，只有对应角色poll该类型，避免误取自己的消息。每次offerOrGet必须返回刚提交的同一对象，null或旧代表均禁止。join后逐项核对发送/接收对象身份和空队列/剩余容量。

对象在生产线程内创建、构造后写普通字段；无外部逐项屏障或交叉读取结果数组。ack先于下一对象的创建，不能提前发布下一payload；peek及队列自身锁会参与真实同步，因此不把成功唯一归因于state。已有payload检查器正反例随verify执行，覆盖默认、旧轮次、value/checksum错误。超时单独报告进展失败，失败不重跑；清理仅中断本测试线程。

Microsoft Java21.0.12/Maven3.9.16，显式路径见版本文件；mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：52核心+11示例=63项，零失败/错误/跳过。原1,500/900顺序历史及900 drain历史保留。原始日志、XML、源码、相对上轮源码的实际diff、HEAD/JAR绑定与哈希均在本目录。index、核心、原历史/drain源码哈希逐项保持。未修改旧基线，无Git写入/性能运行/例行负载采样。只有既有shade MANIFEST重叠警告。

边界：容量1反复排空，不覆盖非空退休索引路径、重叠消费线性化或全部调度/JMM/硬件；这是有界回归，不是jcstress或吞吐验收。H1/H2未采用，95%LBQ仍未完成。Q-COR-02预定P1/P2/P3探针阶段完成。

下一项具体缺口：既有fifoAndExactlyOnceStress的多生产者使用final字段record Item；当前普通字段发布仅单生产者。核对该测试后增加有界MPSC普通字段探针，检查每生产者顺序、全局唯一项恰好一次与身份，不假设不同生产者之间的提交顺序。先定允许/禁止结果及无外部逐项发布的协议，再实现并verify；不重复P1/P2/P3或等待Control。
