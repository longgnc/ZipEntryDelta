# ZipEntryDelta · APK 增量更新工具包

ZipEntryDelta 按 ZIP 条目边界对齐数据块。即使前一个文件变长，后续未变文件的数据块也能继续复用。

用两个已签名的 APK 生成一个 `.qnd` 补丁。Android 客户端复用已安装 APK 里没变的内容，只下载差异数据，逐字节还原新版 APK。还原后仍需核对应用签名，并通过 Android 系统安装。

[中文使用说明](使用说明.md) · [补丁格式](使用说明.md#6-补丁格式与原理) · [Android 接入](使用说明.md#5-接入-android) · [下载源码 ZIP](https://github.com/longgnc/ZipEntryDelta/archive/refs/heads/main.zip)

## 快速试用

安装 [Python 3.11 或更高版本](https://www.python.org/downloads/)。Windows 可在解压后双击 `demo.cmd`。使用终端时执行以下命令，macOS 和 Linux 请将 `python` 换成 `python3`。

```sh
git clone https://github.com/longgnc/ZipEntryDelta.git
cd ZipEntryDelta
python zipentrydelta.py demo
```

演示在临时目录生成两份 ZIP 样本，检查还原结果，拒绝损坏的补丁和错误的旧包。安装了 JDK 17 的用户可以运行 `python zipentrydelta.py demo --java-home "/path/to/jdk-17"`，验证同一份补丁能否由 Android 使用的 Java 核心还原。

## 使用自己的 APK

准备同一应用、同一架构、同一签名的两个最终安装包。`old.apk` 需要和用户安装的文件完全一致。

```sh
python zipentrydelta.py build old.apk new.apk out
python zipentrydelta.py apply old.apk out restored.apk
```

`out` 和 `restored.apk` 应是新路径。`build` 会先还原一次并校验 SHA-256，通过后才生成补丁目录。`apply` 只需要原始旧包和该目录。实际分发请使用可信来源提供的目标哈希，并额外验证包名、递增版本号和证书。

## 原理与测试结果

生成器在 ZIP 条目边界重新分块，每块最多 64 KiB。对可复用的块记录旧包位置，其余块写入新数据，最后用 Gzip 压缩。合成端直接还原已签名文件的字节，无需接触签名私钥。

青柠 Link 历史 APK 0.2.0 → 0.3.0 离线实测。Python 与 Java 均已还原出与目标一致的 APK。

| 架构 | 新包大小 | 补丁大小 | 节省下载量 |
| --- | ---: | ---: | ---: |
| arm64-v8a | 40.87 MB | 4.99 MB | 87.80% |
| x86_64 | 42.82 MB | 4.99 MB | 88.35% |

实际收益取决于新旧包的相似度。参考实现仅在补丁小于完整包的 80% 时启用增量。分包安装、基线不符或补丁损坏时需要完整下载渠道。

## 源码导航

| 文件 | 用途 |
| --- | --- |
| [apk_delta.py](apk_delta.py) | Python 差分生成与还原算法 |
| [zipentrydelta.py](zipentrydelta.py) | 离线命令行与自测 |
| [ApkDelta.java](android/ApkDelta.java) | Android / JVM 流式还原、边界检查、取消与校验 |
| [UpdateTransport.java](android/UpdateTransport.java) | 按顺序尝试下载地址并校验文件 |
| [LinkUpdates.kt](reference/LinkUpdates.kt) | Kotlin 集成示例，使用示例域名，需适配宿主应用 |
| [CheckDelta.java](tests/CheckDelta.java) | 桌面 JVM 跨语言测试 |

## 兼容性

项目更名后保留原有的 `.qnd` 补丁扩展名、`qnd1` 清单标识和 `QNDELTA1` 文件头。旧补丁可直接使用，原命令 `qnd.py` 和 `qnd.cmd` 也仍可调用。

## 来源与许可

本工具包提取自青柠 Link。Android 相关源码保留[原许可和署名](android/LICENSE)，随附 [GNU GPL v3 正文](android/COPYING)。使用和分发时请遵守相关许可及命名要求。
