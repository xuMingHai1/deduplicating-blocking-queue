# 发布与下载验证

每次发布使用一个新版本。取得该版本的发布授权后，记录公开仓库、版本、提交、CI 链接、签名指纹、Central deployment ID 和下载验证结果。原始日志和制品放在忽略的 `work/` 独立目录，凭据只保存在本机凭据管理器或 Maven settings 中。

## 1. 准备候选提交

1. 核对公开 origin、main 和远端标签，检查 GitHub Releases 和 Maven Central 的父 POM、核心坐标均未被占用。检查提交者、签名身份和公开文件，避免泄露个人路径或私有历史。
2. 在根、queue、examples、benchmarks、benchmarks/tools 五个 POM 和 README 同步版本。检查变更清单，只提交本次发布文件。使用 JDK 21、Maven 3.9+ 在干净源码目录运行以下命令。

```sh
mvn -B -ntp verify
java -jar benchmarks/tools/target/queue-tools.jar validate -ResultDirectory "benchmark-runs/queue tests"
```

3. 推送 main 并确认该 SHA 的 Windows 和 Ubuntu Correctness 均通过。功能 CI 不代表吞吐验收。下文使用 POSIX shell，V 不带 v，SHA 为已验证的完整提交号，OUT 为仓库外或 work 下的全新绝对路径。

## 2. 归档与签名

```sh
set -eu
: "${V:?}" "${SHA:?}" "${OUT:?}"
A=deduplicating-blocking-queue-$V
mkdir -p "$OUT"
git archive --format=tar.gz --prefix="$A/" -o "$OUT/$A.tar.gz" "$SHA"
git archive --format=zip --prefix="$A/" -o "$OUT/$A.zip" "$SHA"
tar -xzf "$OUT/$A.tar.gz" -C "$OUT"
cd "$OUT/$A"
mvn -B -ntp -Pcentral-release -pl queue -am -Dcentral.skipUpload=true clean deploy
```

确认归档文件树与该提交一致，排除本地文件、构建产物和凭据。GPG 口令通过本机代理输入。解压 `target/central-publishing/central-bundle.zip` 到独立目录，核对父 POM、核心 POM、主 JAR、sources JAR、javadoc JAR 共五件，逐件执行 `gpg --verify 文件.asc 文件` 并核对校验和。只从已验签包提取发布 JAR，连同两个源码归档生成 SHA256SUMS。

## 3. 发布

1. 向 [Central Portal](https://central.sonatype.com/publishing/deployments) 上传原样验签的 bundle，选择手动发布。也可使用 [Publisher API](https://central.sonatype.org/publish/publish-portal-api/) 的 `USER_MANAGED`。记录 ID，等待 VALIDATED。失败时检查同一 ID 的错误。
2. 再核对公开 main、CI 和版本，执行 `git tag -a "v$V" "$SHA" -m "Release $V"` 和 `git push origin "refs/tags/v$V"`。只推该标签，核对远端标签解引用后的 SHA。
3. 创建 GitHub Release 草稿，附上两个源码归档、三个 JAR 和 SHA256SUMS。说明 Java 版本、主要变化、坐标、限制和兼容性。Alpha 标为 pre-release。
4. 对已验证的 deployment 选择 Publish，等待 PUBLISHED。完成下方 Central 验证后公开 GitHub 草稿。遇到超时先查询现有状态，按未完成步骤恢复。已发布的坐标不可覆盖，禁止移动已发布标签。

## 4. 从用户环境验收

在仓库根目录使用没有镜像或本地替代源的 Maven 配置。独立消费者没有父项目，不参与主构建。

```sh
CACHE=$(mktemp -d)
mvn -B -ntp -U -C -f docs/release-check/pom.xml "-Dqueue.version=$V" "-Dmaven.repo.local=$CACHE" verify
```

确认父 POM、核心 POM 和 JAR 从 Central 获取，输出 `PASS identity, FIFO and readmission`。比对缓存 JAR 和签名包摘要。若仍为 404，检查部署状态并等待同步后用新缓存重试，不能用本地 install 代替。

从公开 Release 重新下载全部附件，在新目录执行 `sha256sum -c SHA256SUMS`，解压 tar.gz 与 ZIP，核对文件树并从解压目录执行 `mvn -B -ntp verify`。记录下载链接、摘要和结果，区分已上传、已发布、已可下载和已通过使用验证。
