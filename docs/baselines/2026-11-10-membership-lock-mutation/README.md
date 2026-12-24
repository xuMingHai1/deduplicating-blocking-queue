# Q-COR-15: membership exception recovery sensitivity

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增诊断，无主工作区实现/测试改动。源码 contains/removeMatching 均以 finally fullyUnlock 退出；现有 MembershipTest.throwingEqualityPreservesWorkAndReleasesBothLocks 已检查第二次 equals 抛异常、FIFO原身份、跨线程双锁可获取、后续消费/插入及规范对象。无需重复新增回归。

按 plan.txt 固定预算：显式 Microsoft Java21.0.12 / Maven3.9.16，隔离原版执行 mvn -B -ntp -Dmaven.repo.local=<workspace>/work/m2 clean verify，exit0，78项零失败/错误/跳过。原1500/900及drain900历史保留执行。

两个独立单点变异：contains finally 仅释放takeLock；removeMatching finally 仅释放putLock。现有目标测试分别在跨线程 tryLock 超时后报告 producer lock leaked / consumer lock leaked，Maven exit1（FutureTask传播为ExecutionException，Surefire记为error）。remove变异先通过未修改contains分支。不是构建错误或进程超时。原始日志、XML、两个diff、核心/测试副本及原版JAR哈希已保存。

before.json保护的主源码、测试、pom及index哈希逐项保持。Q-COR-01源码及既有报告确认已完成。相关项目聊天未发现其他活动写入者。无Git写、性能实验、例行采样或旧基线改写。

限制：仅两个故障模型，不能证明所有异常/交错；未发现生产缺陷，不是性能接受。95%LBQ仍未完成。Q-COR-15关闭，不再扩充相邻锁泄漏变异。

下一项Q-COR-16：源码批量drain用批量state更新，现有计数回绕探针以take为主；核对drain在32位dequeue sequence跨界后，与trimRetired/同key重入的组合是否覆盖。先核对所有测试；有独立缺口再用受控初始计数构造有界回归，不执行数十亿次循环，不改变生产计数语义。
