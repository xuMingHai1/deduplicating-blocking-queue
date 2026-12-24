# 2026-11-10 项目整理与提交前验证

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次整理既有开发成果，不增加生产实现修改。README、ROADMAP 和项目导航区分已采用的遍历快照/队头删除优化、未采用的隔离候选及仍未完成的性能目标；API 说明补充队头删除与中间重建的区别。

## 本地清理

移除 removed-directories.txt 所列 15 个结束实验的临时工作目录，共 18,288 个文件、61,248,087 字节。删除前完整归档并逐文件回读校验，删除前再次检查源文件哈希和最终绝对路径。恢复包保存在本地忽略目录 work/archives/cleanup-20261110/completed-work.zip，大小 43,523,787 字节，SHA-256 见 cleanup-result.json；净内容节省约 16.9 MiB，不包含新增校验日志/清单的大小。

保留当前实验、维护断点、依赖缓存、原始 benchmark-runs 和旧恢复包。清理前后 2,277 个既有基线文件哈希全部保持；没有按文件扩展名删除冻结证据。恢复包和本地暂存区备份不提交到仓库。

## 验证

Microsoft Java 21.0.12+8、Maven 3.9.16：

- mvn -B -ntp -Dmaven.repo.local=work/m2 clean verify：85 项，零失败/错误/跳过；25 份原始 XML 在 junit-reports.zip。
- validate-comparison.ps1：完整合成协议回归通过，逐项结果在 comparison-validation.json。
- validate-run.ps1：14 项运行预算、失败绑定和进程清理检查通过。
- validate-counts-schema / inventory / arithmetic：8 / 6 / 5 类检查通过，使用已冻结的真实 fork 输出作输入，不重跑性能测量。
- 项目导航链接、实际差异的空白检查通过；提交前核对被验证的源码未变化。

以上是功能和工具验证，不是性能实验，也不是全部并发调度的证明。参考矩阵达到裸 LBQ 95% 吞吐的目标仍未完成。

verification.json 记录提交前 HEAD、工具链和检查数量；source-sha256.json 绑定本次工作区源码与文档（既有开发成果尚未提交，不能仅用旧 HEAD 标识源码）。原始日志逐字保存。最终提交号以包含本目录的 Git 提交为准。
