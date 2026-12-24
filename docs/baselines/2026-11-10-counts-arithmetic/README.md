# Q-MEAS-12：计数核对溢出误接受修复

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：validate-counts-fork.ps1 的独立 calls 求和和总数比较改用 BigInteger；新增 validate-counts-arithmetic.ps1。输入仍严格限制合法 long，未放宽 TSV 协议。

完整目录复现：两线程各 calls=72057594037927936，数学总数乘64为9223372036854775808，输入allOps却为9223372036854775807。旧检查器因PowerShell溢出提升double而误接受（before.log）。修改后明确抛 Independent total mismatch。不是实际JMH运行发生溢出的证据。

after.log：既有真实fork输出通过；超过2^53和接近long上界的合法合成总数通过；差一、乘法溢出、求和溢出明确拒绝。schema.log的8个格式反例和inventory.log的6个目录/身份反例通过。新回归不执行JMH，不验证来源可信度或独立measuredOps。

Java21.0.12、Maven3.9.16（bindings.json完整路径）；mvn -B -ntp '-Dmaven.repo.local=work/m2' verify exit0，核心71+示例11=82项零失败/错误/跳过。初次mvn -version发现继承JAVA_HOME无效，仅为当前命令设置显式JAVA_HOME后成功，不改全局环境。保留原1500/900及drain900；无核心源码、Git index或旧基线修改；无性能实验。差异为两行类型变更及注释，新fixture仅作用于新输出目录。

Q-MEAS-11作为重复入口关闭：2026-11-09-measuredops-boundary已经完成相同可观测性审查，本轮不重跑。measuredOps独立运行时核验仍未完成；95%LBQ目标未完成。

下一可执行项Q-MEAS-13：审查summarize-comparison及tools/Get-ComparisonProtocol对真实JMH warmupBatchSize/measurementBatchSize字段的类型和固定值校验，先检查validate-comparison已有负例；仅发现未覆盖且可复现的协议误接受才修复。不得重复分母静态审查、allOps fork或Control；已等价覆盖则关闭该项并选择核心工作。
