# H10 非空回收批量机会得到支持，尚未采用

本次新增机制证据：当前原版 reclaim 非空路径 B=960次，K=39555项，Z=5次零项，批大小最大220。固定Transfer8/1、每生产者100批×64键、零重复，DEDUP与裸LBQ各完成51200项且正常teardown。完整直方图和加权核对通过。按源码写次数，原版2K=79110，既有H10候选2B=1920，机会比例97.573%，超过预登记10%筛查门槛，因此保留H10；不是机器指令计数或吞吐改善。

## 本次新增修改与验证

仅在work/h10-batches-20261111/project的原版reclaim非空循环前加入putLock内计数和直方图；EmptyHandoff.java复用真实QueueTransferBenchmark驱动，线程结束后核对B/K/Z。直方图4097槽仅适用于本次4096容量诊断。未修改或采用主源码、H9/H10候选；源码/index保护哈希一致。未添加外围测试。

HEAD `3b0e6d80e72de3fece3544536f474e31760bf698`。Microsoft Java 21.0.12+8、Maven 3.9.16。隔离工程执行 `mvn -B -ntp -f work/h10-batches-20261111/project/pom.xml '-Dmaven.repo.local=<仓库根目录>/work/m2' clean verify`，退出码 0，85 项测试均通过。一次诊断使用 `-Xms512m -Xmx512m` 和 120 秒硬上限，退出码 0，标准错误流为空。本轮仅记录机制诊断，Control、Reference、环境稳定性和 95% LBQ 吞吐仍待验证。

原始源码/工程、前置计划、run.ps1、驱动、插桩diff、工具版本、JAR哈希、XML、原始日志及逐文件manifest均位于work/h10-batches-20261111；旧证据未覆盖。完整diff仅计数插桩，git diff --check通过。

## 限制与直接续办

计数会扰动调度；单次轨迹支持批量机会，不能量化真实节省，JIT可能已提升原版字段写。非空K少于总完成数，因为空快照O(k)清理由原路径执行。H10仍未采用。

既有Control六fork spread16.15598%超10%，本轮批量机会及固定堆机制运行不解除该阻塞。没有已验证的新稳定条件，故不重跑。下一工作单元：仅离线核对11-06/11-07两份既有Control的逐fork gc.time/gc.count/gc.alloc.rate.norm与吞吐，检验“低吞吐fork有足够额外GC停顿解释差距”这一尚未在control-order摘要量化的具体原因。先检查是否已有相同结果，若有直接引用并停止重复；否则一次解析固定16fork，缺数据不补跑、不改历史。用额外GC时间/测量时长与吞吐缺口做数量级筛查，不作因果判断。若不够则关闭GC停顿解释，不续派字段审计；若足够则登记固定512MiB协议下需要隔离的分配来源，保持既定Control/Reference门槛，不擅自扩大堆或调整GC。H10候选收益仍需有效同JAR Control后完整Reference；不能以环境未知停止独立核心工作。
