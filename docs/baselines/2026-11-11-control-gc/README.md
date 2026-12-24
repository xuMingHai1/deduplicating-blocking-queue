# Control GC停顿解释收口；H10仍未采用

本次新证据是11月7日Control的6个DEDUP fork、30轮测量均报告gc.count=0；gc.time全缺失，未补零。最慢4607888.551、最快5352338.061完成元素/秒，缺口13.9089%；若仅用停止执行解释，名义10秒内需约1390.887ms等效损失，但没有对应已报告GC。关闭“低吞吐fork发生更多已报告GC”的解释，不证明不存在其他safepoint、分配慢路径或调度影响。

11月6日已有同样零GC结论（2026-11-06-gc-hotpath），本次只作为交叉核对，不算新成果。固定两轮16fork全部解析，历史JSON与逐fork数据/哈希保留在work/control-gc-20261111。11月7日LBQ两fork各5次GC、11/10ms，约名义时长0.11/0.10%；不得跨实现据此做因果推断。名义时长不是实际elapsed，等效损失仅数量级示意。历史源码不同，不是当前源码性能。

本次新增仅离线analyze.ps1、CSV/JSON和摘要，没有核心实现/构建改动，不重跑已通过的功能验证。Java21.0.12+8和Maven3.9.16显式路径核验通过，分析exit0。源码与Git index哈希保持，diff --check通过；无Control/Reference或Git写。本轮核心吞吐主目标未推进；完成的是已登记测量准入诊断。H9/H10仍是功能验证通过、吞吐未测的隔离候选，95%LBQ仍未完成。

## 下一项：回到核心，不续派GC/编译字段审计

H11候选问题：当前enqueue和三个单项出队路径均通过独立AtomicLong对象更新packed state。评估以队列内volatile long加静态VarHandle保留完全相同get/getAndAdd/set内存语义，能否消除holder间接访问。区别已关闭的计数填充，不能改变packed count/consumedSequence协议、字段布局填充或锁/通知策略。先核对旧计数填充和源码是否已验证此具体改法；未覆盖则隔离候选完整clean verify（含历史、进展、序列溢出），检查所有state调用与反射测试兼容性；如已有同构证据则关闭而非重跑。完成条件是可评审候选及功能验证或具体反证，不以对象减少或字节码变化宣称吞吐提升。H9/H10继续保留，性能采用仍需有效同JAR Control与完整Reference，不因本次诊断放宽门槛。
