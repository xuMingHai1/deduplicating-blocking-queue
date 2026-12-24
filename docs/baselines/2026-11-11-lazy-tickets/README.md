# H9 延迟启用插入票据：隔离候选完成

本次新增核心候选：DeduplicatingBlockingQueue.enqueue 在首次 iterator 前跳过 tickets 槽写入及 nextTicket 递增。iterator 首次持双锁时为当前活跃元素赋票据并永久启用维护。空快照也启用；clear/resetArrays 不关闭维护或重置序号。票据数组仍预分配，引用保留和空队列 O(k) 回收不变。主工作区未采用。

## 依据和边界

Transfer 主场景不调用 iterator，裸 LBQ 不具有该票据数组写；旧 82.24% 只用于定位场景，不是当前性能。已有票据证据证明不能删除插入身份检查，但未评估首次快照之前的写入。此候选保留 removeMatching 与压缩时的幸存者票据复制。

启用状态仅由 iterator 在 putLock/takeLock 同时持有时写入；enqueue 在 putLock 下读取，消费者不读该状态。首次迭代器返回之前不存在外部票据持有者；先前失效槽不参与首次赋号。后续重入获得新序号，旧迭代器不复活。沿用原有 long 序号回绕边界，非形式化证明。

## 验证

- 隔离候选完整 clean verify exit0：Java 21.0.12 / Maven 3.9.16，88项零失败/错误/跳过。保留原顺序历史和进展回归。
- 新 LazyTicketActivationTest 检查首次快照前环回绕/压缩、启用后再次压缩、空快照启用、clear后同对象重入。4096次入队/出队后尚未启用的票据数组保持全零；启用后持续更新。前两项检查公共行为，第三项仅为机制检查，不能充当性能测量。
- 在隔离的 `project` 目录执行 `mvn -B -ntp '-Dmaven.repo.local=<仓库根目录>/work/m2' clean verify`。归档保存实测时 Java 和 Maven 的路径及版本输出。
- HEAD 3b0e6d80e72de3fece3544536f474e31760bf698；生产核心/index前后哈希相同。新增分支及首次快照赋号循环见 candidate.diff，实际class字节码保留。
- 原始源码、候选完整工程、测试/XML/JAR、哈希清单、差异及日志仅位于 `work/h9-lazy-tickets-20261111`。首次准备命令因嵌套PowerShell here-string语法失败，未执行文件写入；改为独立脚本成功。

## 状态与下一步

候选功能验证通过，但新增分支成本、JIT是否保留/消除存储及总体吞吐均未测量。没有Control/Reference；95% LBQ仍未完成。减少源代码写操作不等于机器码减少或吞吐提升。

下一轮继续H9，先做有界JIT可观测性检查：使用当前原版与候选相同固定入队/出队驱动，分别触发 enqueue 编译并保存编译日志/可用机器码，检查票据存储和条件分支是否实际存在。只检查默认未启用路径，不扫参数、不计时排名、不扩展外围测试；各进程最多120秒。若本机无法输出可读机器码，明确关闭这条诊断手段，不安装全局组件、不反复重试；转而针对旧Control的具体重复性缺口制定候选测量准入方案。任何吞吐采用仍需已定Control及完整Reference门槛。
