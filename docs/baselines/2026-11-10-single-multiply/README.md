# Q-PERF-06 H5：单乘法散列候选通过静态筛查及功能验证

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增核心候选：仅在隔离副本的 spread 删除第二个乘法 hash *= 0xc2b2ae35，其余混合、回调、锁、索引与引用保留不变。主工作区生产源码未改，候选未采用。

固定候选而非参数搜索；plan.txt 在运行前登记筛除门槛。实际队列容量4096、8192桶，真实Transfer键公式 Long.hashCode(((long)producer<<48)|batchIndex)，producer-major顺序，零重复。反射调用两个编译版本的实际 spread，独立线性探测模拟与实际 index 每项编码完全一致；所有插入成功并按原身份FIFO取出。

|分布|项数|原版探测数|候选探测数|原版最大位移|候选最大位移|
|---|---:|---:|---:|---:|---:|
|Transfer1|64|64|64|0|0|
|Transfer8|512|526|523|2|1|
|Transfer32|2048|2433|2389|7|5|
|顺序|2048|2426|2379|6|6|
|高16位|2048|2407|2405|5|5|
|全碰撞|2048|2098176|2098176|2047|2047|

因此未触发预登记的探测数增加10%或最大位移超过两倍筛除条件，保留候选。与旧find-probe/transfer-key-distribution不同，本轮首次改变散列函数并做成对比较；原版数字仅充当此次候选对照。两个函数均为可逆32位xor-shift/奇数乘法组合，因此删除一个奇数乘法仍不会给不同完整原始hash制造新的完整hash碰撞，但桶碰撞会变化。未增加hashCode/equals调用。未获取JIT机器码，不能声称实际CPU指令减少或吞吐改善。

## 功能验证与绑定

隔离项目 work/h5-single-multiply/project，完整复制当前三模块源码和pom后只替换核心该行；candidate-source.zip保存构建前源码。Java JAVA_HOME/bin/java.exe（21.0.12）；Maven MAVEN_HOME/bin/mvn.cmd（3.9.16）。
命令：mvn -f work/h5-single-multiply/project/pom.xml -B -ntp -Dmaven.repo.local=work/m2 clean verify
exit0，85项，零失败/错误/跳过，15.888秒。原顺序历史、drain历史、进展回归一起保留。source zip、JAR哈希、HEAD、CSV、XML、日志绑定。诊断直接从保存的java源码编译运行；不是从后续Maven JAR运行的性能实验。
首次fixture误写两个泛型参数导致编译失败，未执行诊断；原始日志/源码保留，SpreadProbe-corrected.java.txt是实际运行版本。git diff --no-index退出1表示存在预期差异；git diff --check通过。生产核心/index前后哈希一致，无暂存/提交操作。

## 限制和下一步

静态满批键几何不是并发运行中的退役索引几何，不能按探测数百分比推算吞吐。未跑Control/Reference，无当前相对LBQ结果，95%目标仍未完成。旧Transfer8/1 82.24%只解释选场景，不是当前测量。
H5仍为隔离候选，不再扫描混合常数。下一轮直接验证候选在有退役项的循环入队/出队中是否增加 find/unlinkIndex 成本：两版本各固定4096批、8命名空间×64键、容量4096，预定先出队32再补入32、始终保留非空队列，比较实际find探测及unlink扫描/搬移总数；另保留排空路径作正确性对照。只加隔离计数，不重做H1/H2、不做吞吐推断；任何计数增加超过10%则记录并停止候选，未退化再处理其性能测量准入。必须先登记具体调度/预算，确认与已有静态诊断及旧回收候选区别，不派生外围测试。
