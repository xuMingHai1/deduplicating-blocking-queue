# Q-COR-18 timeout saturation boundary

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改仅TimedTest两个方法：saturatedPositiveTimeoutWaitsForRealQueueProgress观察MAX_VALUE DAYS真实条件等待，使用真实出队/入队解除，检查FIFO、规范身份、容量及key重用；nonpositiveTimeoutStillChecksImmediateQueueState覆盖0/-1/MIN_VALUE DAYS的空poll、有容量offer、重复拒绝、满容量拒绝和原身份出队。所有自建线程有5秒控制边界及finally中断/join清理。不作精确延迟断言；反射仅用于确认条件等待，结果按公开API断言。

当前offer/poll采用TimeUnit.toNanos饱和转换。既有测试无这些极值，新增覆盖真实边界而非实现镜像。Q-COR-01已核实源码和既有README：drain900及检查器正反例存在，原1500/900历史保留。相关活动会话为只读监督，没有同文件写入者。

Microsoft Java21.0.12路径 JAVA_HOME；Maven3.9.16路径 MAVEN_HOME/bin/mvn.cmd。进程局部JAVA_HOME/PATH，运行mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：82项零失败/错误/跳过。verify.log、XML和版本输出保留。检查本次72行新增diff；29个其他源码/pom/index保护哈希保持，git diff --check通过。未改核心、Git暂存或旧基线；未运行性能实验。source.zip保存源码，head.txt及jars.json绑定当前构建；不是性能验收，95%LBQ仍未完成。

限制：两个指定等待交错和三个非正边界，不是全部TimeUnit/调度证明；目前未做新增回归的变异敏感性检查。

下一步Q-COR-18单一敏感性：仅隔离timed offer的unit.toNanos(timeout)替换为timeout * unit.toNanos(1)，固定一个原版目标对照和一个变异，要求MAX DAYS溢出后的未进入条件等待被明确断言检出（operation did not await its condition），不是外层进程超时；保留原始日志与主文件保护哈希。最多两次目标测试、总预算2分钟，无性能实验；完成后关闭该项，不扩充相邻变异。
