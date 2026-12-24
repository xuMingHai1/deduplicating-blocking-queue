# H10 非空回收游标局部累积：隔离候选

本次新增修改：隔离工程 DeduplicatingBlockingQueue.reclaim 的非空分支将 reclaimIndex/reclaimedSequence 累积为局部变量，完成循环后写回。k>0时两字段源代码写次数由2k变为2；k=0时由0变为2，可能抵消收益。保留空快照O(k)路径、原FIFO unlink次序、每项引用清理时点、数组及索引布局。主工作区核心未修改，候选未采用，不宣称吞吐改善。

## 语义审查和验证

所有回收游标读取/修改由putLock保护，消费者仅操作consumer/state；unlinkIndex及next没有回调或分配，使用内部有效槽和桶。循环中没有观察局部游标的代码；每项索引修复及引用清理顺序保持。int自增继续按模2^32溢出，next仍按实际容量回绕。没有新增关于异步VM错误恢复的保证。

HEAD `3b0e6d80e72de3fece3544536f474e31760bf698`。Microsoft Java 21.0.12+8、Maven 3.9.16。隔离工程执行 `mvn -B -ntp -f work/h10-local-cursors-20261111/project/pom.xml '-Dmaven.repo.local=<仓库根目录>/work/m2' clean verify`，退出码 0，85 项测试均通过。既有回归涵盖序列跨界的 DrainRollover、普通操作 1500 组、工厂与关闭 900 组、批量 drain 900 组，以及进展、对象身份和引用保留。本轮使用既有测试，结论覆盖已验证的有限历史。

完整候选diff已核对，仅上述循环改变。主源码和Git index前后哈希相同，git diff --check通过。源码/JAR哈希、完整隔离工程、计划、日志/XML、工具版本位于 work/h10-local-cursors-20261111。没有覆盖旧证据、Git写入、Control或Reference；95% LBQ目标仍未完成。JIT可能已提升原版字段访问，源码写次数不等于机器写次数或吞吐。

## 下一步：H10批大小机会筛查

不继续编译诊断链、不重跑旧Control。下一轮仅一次原版真实Transfer8/1固定每生产者100批×64项（51200项）机制诊断，120秒上限；复用既有Transfer驱动，仅对reclaim非空分支记录调用数B、退役总项K、零项调用Z及批大小直方图。源码层字段写节省比例=(K-B)/K，K=0或比例<10%则关闭该场景优先优化；否则保留候选并在固定512MiB协议下提出具体Control稳定性新条件，再决定测量准入。该阈值仅用于机会筛查，不能当吞吐验收。插桩工程如修改须clean verify；不改此候选、不扫参数、不追加测试链。
