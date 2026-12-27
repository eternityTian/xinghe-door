# 星河开门 · 开发约定

本文件适用于整个仓库。环境准备见 [README](README.md)，配置和真机流程见 [使用指南](apps/StarDoor/README.md)。

## 修改入口

- 雷鸟端在 `apps/StarDoor/src/`。界面改 `scenes.ts`，启动、模式和提交逻辑改 `session.ts`，口令识别改 `speech.ts`。手机页用于配置，眼镜页用于触发和反馈。
- 蓝牙钥匙由 RApp 的 `ble.ts` 管理，`door.ts` 负责与本机助手通信。云端授权见 `cloud.ts`，网络开锁见 `remote.ts`。两条路径各自授权，失败时不自动切换。
- 当前 Android 助手在 `apps/android/doorlite/`。它负责本机配对、待命、蓝牙执行、通知和记录。保持通通锁登录和取钥匙在 RApp 端，助手不持久化账号凭据或电子钥匙。
- `examples/` 是早期实验。`doorlite` 仍复用部分旧模块，修改前查 [构建脚本](apps/android/doorlite/build.gradle) 的来源，修改原文件，避免编辑 `build/generated/`。

## 验证改动

从仓库根目录运行。纯文档改动可只检查引用和命令是否有效。

| 变更 | 检查 |
| --- | --- |
| RApp | `make check-rapp`。界面流程用 `flow.test.mjs`，触发和生命周期用 `session.test.mjs` |
| Android 助手、Mac 工具 | `make check-android` |
| 两端协议、授权或构建流程 | `make check`。协议改动同步检查 `door.test.mjs` 与 `ProtocolTest.java` 的互通样例 |

测试用模拟数据。涉及开锁流程时，覆盖重复启动、切屏、过期和结果未知等情形。保留单次提交和防重复保护，结果未知时不要自动重发。说明哪些验证已在真机完成，哪些只做了离线测试。

## 真机与发布

- 常规检查不推送应用、不连接真实门锁。真机演练前确认 RApp 选中蓝牙，助手处于「开始演练 · 不开门」状态。**网络模式绕过助手，演练和停止待命都无法拦截网络开锁。** 真实开锁由用户在现场操作。
- 推送会重启应用。调试前停止真实待命，关闭打开即开锁。调试结束后断开热更新，再由用户在手机上输入凭据。
- 在 `apps/StarDoor` 运行 `npm run package:device` 生成设备包，勿手改 `src/build-id.ts`。每次重新打包都会改变构建编号。归档与推送使用同一份已验签的设备包，并提醒用户更新后需重新启用自动模式。
- Park 送审用 `npm run build:release`，只提交验签通过的 `build/signed/StarDoor.rpk`。GitHub Release 分发签名版轻量助手和校验文件，固定资产名 `Xinghe-Assistant.apk`。不要把开发签名包当作商店包。
- 不在源码、测试、日志、提交或对话中放入真实账号凭据、令牌、配对码或钥匙数据。保留本机签名，不提交 `.tools/`、`.npmrc` 或 `releases/`。
