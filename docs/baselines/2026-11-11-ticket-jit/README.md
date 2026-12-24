# H9 延迟票据的 C2 路径诊断

本次新增结果：原版与既有隔离候选均完成2,000,000次offerOrGet/poll，逐项原对象身份与最终空队列检查通过。两个enqueue都生成C2代码；候选enqueue@21（ticketsEnabled判断，源码225行）被标记为UncommonTrapBlob的重新执行位置，支持未启用路径被JIT特殊化，而非简单保留完整两分支的推测。它不证明具体票据写指令全部消失。

两侧输出均明确警告 Loading hsdis library failed，只提供十六进制代码及部分字节码位置注释，没有可读指令助记符。按事前停止条件关闭本机这条机器码核验手段；未安装组件或再次尝试。main code原版1440 bytes、候选1368 bytes，仅为此强制独立编译样本的尺寸，不是速度、分支成本或生产内联结果。H9继续未采用。

## 范围与证据

- Java Microsoft21.0.12+8；同驱动、容量4096、512复用键、无iterator、无计时排名。使用-Xbatch、-XX:-TieredCompilation和enqueue dontinline/print使目标可观察，不能替代默认JMH编译条件。
- 各进程120秒预算，均exit0；javac及javap exit0。源码与候选实现未修改；未重新运行已通过的88项clean verify（该验证属于前轮，不作为本轮成果）。本轮仅新建独立诊断驱动和证据摘要。
- HEAD 3b0e6d80e72de3fece3544536f474e31760bf698；生产核心/index前后哈希一致。原始源副本、class、参数、日志、字节码和SHA256清单见work/h9-jit-20261111；既有证据不覆盖。
- 未跑Control/Reference，不进行环境例行采样；95%裸LBQ验收仍未完成。

## 下一项：H9测量准入的编译稳定性缺口

旧Control六个DEDUP fork spread16.15598%未通过10%门槛；旧短JFR只有少量执行样本，摘要未提供按测量阶段绑定的编译/去优化证据。本次看到候选对分支的去优化出口，进一步说明编译形态不能仅从源码推出，但没有证明它导致旧Control波动。

下一轮先检查旧原始JFR/日志是否已有Compilation/Deoptimization阶段数据；有则离线分析，不重复采样。若缺失，只登记并运行一次当前原版Transfer8/1零重复编译生命周期诊断：默认JVM编译策略、原矩阵5x1秒预热及5x2秒测量、单fork、最多120秒，以LogCompilation及带时间戳的JMH阶段输出绑定核心热方法的编译/失效事件；不启用本轮dontinline/-TieredCompilation，不变更预热或验收协议，不比较吞吐。不需要hsdis。

可检验原因：测量期仍发生核心热方法编译或失效可能是fork差异的一项未排除因素。若测量期无此事件，关闭该解释在本样本的支持，不重复；若存在，只据时间对应登记后续对照，不能声称因果或直接重跑Control。若阶段边界无法可靠绑定，明确观测不足并停止，不以大概时间作结论。任何新Control仍须独立可说明的新条件，之后完整Reference，不能将这次诊断当准入通过。
