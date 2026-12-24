# Source manifest consistency — 2026-11-06

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：summarize-comparison.ps1 冻结产物循环校验源清单内部 JAR 哈希、数值零退出码和可选 complete 状态；旧清单没有 status 仍可通过。validate-comparison.ps1 对 baseline/candidate 各增加4种失败情景，重算清单外层哈希后验证内部一致性。PERFORMANCE.md 明确运行时源码记录不是构建来源证明。

旧实现对内部 JAR 哈希错误仍生成 summary，见 reproduction.zip 与 red.log（预期 exit1）。修复后94项检查通过（exit0）。合成fixture不运行JMH，不是性能证据。

Java Microsoft21.0.12，Maven3.9.16；仅本进程JAVA_HOME。mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0，58项JUnit通过，10.125秒。git diff --check exit0。236个既有归档文件按 binding-audit-before.json 逐项哈希未变。未执行Git写操作，已有暂存及未暂存修改保留；未单独保存本轮起始index哈希，不声称index字节比对。

main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11；JAR SHA256 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C。核心及构建未修改。

本检查不能证明源码确实构建出该JAR，也不能防御整套证据伪造。未强制历史源码哈希匹配当前工作区。未测性能；Java11908及另一活动开发聊天使无竞争测量条件未确认。95%LBQ目标未完成，80.73%差异未归因。下一项为比较入口成功清单验证与汇总器规则的一致性，先复现再修复；测量条件解除后先预登记一次<=20分钟同JAR Control。
