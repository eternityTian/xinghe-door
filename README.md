# 星河开门

雷鸟 iO 眼镜开门项目。日常开发涉及雷鸟 RApp 和 Android 蓝牙助手。手机端配置与使用步骤见 [星河开门使用指南](apps/StarDoor/README.md)。

| 路径 | 内容 |
| --- | --- |
| [apps/StarDoor](apps/StarDoor) | 当前 RApp。手机设置页、眼镜页面、口令识别、通通锁授权与钥匙缓存 |
| [apps/android](apps/android) | Android Gradle 工程。当前助手模块为 [doorlite](apps/android/doorlite)，负责配对、蓝牙待命、执行和通知 |
| [examples](examples) | 最初的名片示例 HelloWorld、语音实验 VoiceTest、本机通信 LinkTest 和电量查询 StarBattery |
| [docs](docs) | [接入评估](docs/TTLock接入评估.md)、[锁屏方案](docs/星河助手锁屏常用方案.md)及[早期三应用架构图](docs/星河助手架构图.svg) |
| [assets](assets) | 应用图标原图和设计说明 |
| `releases/` | 本机留存的版本包、使用说明和校验清单，未纳入 Git |

## 在本机开发

在仓库根目录运行以下命令。现有工作区已带本地依赖和签名。检查过程不安装应用、不访问生产账号或连接门锁。

```sh
make check-rapp       # RApp 测试、类型与权限检查、开发包构建和验签
make check-android    # Mac 工具测试、轻量版离线构建、测试和 APK 检查
make check            # 依次检查两端
```

**打包供真机使用**时，在 `apps/StarDoor` 执行 `npm run package:device`。设备包位于 `apps/StarDoor/build/device/StarDoor.rpk`。普通开发包禁用真实请求。重新打设备包会更换构建编号，更新后要重新确认自动开锁设置。助手输出为 `apps/android/doorlite/build/outputs/apk/release/doorlite-release.apk`。

## 在新工作区恢复

- RApp 使用 Node.js 22.18 以上的 22.x 或 24.11 及以上版本。在 `apps/StarDoor` 运行 `npm ci`。四个示例有自己的锁文件，在对应目录单独安装依赖。
- Android 使用 JDK 17、Gradle 8.13、Android SDK 平台 36、Build Tools 35.0.0 和包含 apkanalyzer 的命令行工具。Mac 脚本还需要 Python 3.9 及以上版本。已有 SDK 可通过 `LOCKTEST_SDK` 指定，环境设置见 [env.sh](apps/android/tools/env.sh)。
- 原工程名 `LockTest` 保留在 Gradle 设置中。轻量版构建会从 `daily`、`door`、`doorall`、`doorrelay` 选取共用代码及资源，需保留这些模块。旧版工具和试验记录从 [Android 说明](apps/android/README.md) 查阅。
- 离线检查依赖已经准备好的 Gradle 缓存。新环境先在 `apps/android` 运行 `bash tools/build.sh :doorlite:testReleaseUnitTest :doorlite:lintRelease :doorlite:assembleRelease` 准备依赖。已安装的应用需要原签名才能覆盖升级，请先从个人备份恢复签名。

## 本地文件与版本管理

Git 跟踪源代码、测试、依赖锁文件、Gradle Wrapper、文档和原始素材。本机 SDK、包管理器配置、签名、构建产物和历史安装包由 [忽略规则](.gitignore) 排除。请单独保管 Android 的 `apps/android/.tools/daily-signing/` 和雷鸟本机开发签名。旧 Mac 工具的默认锁别名可选配在 `apps/android/.tools/lock-alias`。不要把通通锁凭据、钥匙或真机日志写入仓库。
