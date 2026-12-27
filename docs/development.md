# 从源码构建

[首页](../README.md) · [手机配置](../apps/StarDoor/README.md) · [发布维护](releasing.md)

项目包含两个可独立构建的应用。修改 RApp 从 `apps/StarDoor/src` 开始。只改蓝牙执行、待命、通知或配对时，优先看 `apps/android/doorlite`。测试使用模拟数据，不需要真实账号、眼镜或门锁。

## 获取源码

```sh
git clone https://github.com/eternityTian/xinghe-door.git
cd xinghe-door
```

要复现第一个公开版本，可在新克隆执行 `git switch --detach v1.0.2`。要修改则从所需版本创建自己的开发分支。不同构建会使用不同的签名、构建编号和时间戳，文件哈希不一定相同。

## 星河开门 RApp

安装 Node.js 22.18 以上的 22.x，或 24.11 及以上版本，以及 npm。按[雷鸟开发指南](https://open.rayneo.cn/portal/guide/index.html)准备匹配的 SDK 与雷鸟 App。如需私有源，请使用个人配置，不要提交访问令牌或 `.npmrc`。

```sh
cd apps/StarDoor
npm ci
npm test
npm run check
npm run lint
node_modules/.bin/tsc --noEmit
npm run build
node_modules/.bin/rapp verify build/StarDoor.rpk
```

- `npm run build` 与 `npm run dev` 适合界面开发。默认构建禁用登录和真实开锁。
- 在 `apps/StarDoor` 运行 `npm run package:device` 生成并验签 `build/device/StarDoor.rpk`。这是个人真机测试用的开发签名设备包，具有真实操作能力。先停用助手、关闭自动模式并解除网络授权，再导入这个 RPK。不要向仍在调试的应用输入任何真实凭据。
- 个人安装时，可将设备包传到手机，在雷鸟 App 的 DevTool → 运行与调试 → 导入 RPK 中选择文件。手机端的入口随雷鸟版本变化。断开热更新、调试和抓包，再按[蓝牙指南](../apps/StarDoor/README.md)进行演练。
- 送审命令是 `npm run build:release`，见[发布流程](releasing.md)。设备包和送审包都在临时副本注入独立构建编号，不要改动 `src/build-id.ts`。每次换包后需重新核对自动模式。

## 星河助手 Android

以下命令从仓库根目录开始，适用于 Bash。准备 JDK 17、Android SDK Platform 36、Build Tools 35.0.0、命令行工具（含 apkanalyzer）、Python 3.9+ 和 Make。Gradle Wrapper 使用 8.13。Mac 自动选择 JDK 17，其他系统设置好 `JAVA_HOME`。

```sh
# 若使用已有 SDK，把下一行路径替换为本机 SDK 根目录
export LOCKTEST_SDK="$HOME/Library/Android/sdk"
cd apps/android
bash tools/init-daily-signing.sh
bash tools/build.sh :doorlite:testReleaseUnitTest :doorlite:lintRelease :doorlite:assembleRelease
bash tools/verify-doorlite.sh
```

首次构建联网解析依赖，验证脚本使用离线缓存。配置见 [env.sh](../apps/android/tools/env.sh)。输出为 `apps/android/doorlite/build/outputs/apk/release/doorlite-release.apk`。

首次初始化会在 `apps/android/.tools/daily-signing/` 生成个人签名，请离线备份。**自签包无法覆盖安装项目发行版**。自行改包前请规划数据迁移和备用进门方式，不要索要或分发他人的私钥。原发布者在新电脑上应先恢复原签名。

主模块的[构建脚本](../apps/android/doorlite/build.gradle)从 `door`、`daily`、`doorrelay`、`doorall` 复用部分源码和资源。保留这些目录，不必安装它们的 APK。修改共享代码请编辑源文件，切勿改动生成目录。旧版工程保留了 `LockTest` 名称，旧教程均为[历史记录](../apps/android/README.md)。

## 回归检查

从根目录执行 `make check`，或分别执行 `make check-rapp` 和 `make check-android`。脚本不安装应用，也不会向真实门锁发送请求。RApp 界面和生命周期测试见 `flow.test.mjs`、`session.test.mjs`。跨端协议要同步核对 `door.test.mjs` 和 `ProtocolTest.java`。

## 验证下载的 APK

从[同一版本的 Release](https://github.com/eternityTian/xinghe-door/releases/latest)下载 APK 和 `SHA256SUMS.txt`，在文件所在目录执行以下命令。

```sh
shasum -a 256 -c SHA256SUMS.txt
apksigner verify --print-certs Xinghe-Assistant.apk
```

发行版签名证书 SHA-256 指纹为 `b4405611331f7bfd9590f78fdaed2a28f80cff356b428ad05c584280699c3866`。证书指纹用于识别签名者，APK 文件校验值随版本变化。
