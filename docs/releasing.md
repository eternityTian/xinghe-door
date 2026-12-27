# 版本发布与 RayNeo Park 介绍

一个版本对应两件安装内容。**GitHub Releases** 提供签名版 Android 助手，**RayNeo Park** 负责分发雷鸟端 RApp。两边分开发布，发布 APK 不会让 RApp 自动上架。

## 可用于 Park 的中文介绍

> 在门口，用雷鸟 iO 旋钮打开「星河开门」，看到「正在听」后说「开锁」。你也可以改成「芝麻开门」，或在手机确认后启用「打开即开锁」。
>
> 蓝牙模式支持手机锁屏使用，需要随身携带 Android 12+ 手机，在同一台手机安装「星河助手」并保持待命。需自备通通锁中国站开放平台应用凭据及有效的限期授权管理员电子钥匙。首次使用请先配对并演练。
>
> 配套助手下载 https://github.com/eternityTian/xinghe-door/releases/latest/download/Xinghe-Assistant.apk
>
> 图文指南与源码 https://github.com/eternityTian/xinghe-door
>
> 网络开锁为实验功能，需远程权限和在线网关或兼容的 Wi-Fi 锁，尚未完成全流程实测。语音不验证说话人，启用自动模式后误启动可能开门，请保留备用钥匙。

如果发布表单不允许 APK 外链，按平台要求仅保留项目名和下载指引。仓库内的安装指南应与最新兼容版本保持一致。

## 审核说明

- 默认采用语音口令，首次使用先授权眼镜麦克风。识别窗口最长 15 秒，可短按旋钮取消。蓝牙路径需要在助手中演练、核对门锁并通过系统身份验证后启用真实待命。
- 自动模式默认关闭。用户须在雷鸟手机页选好门锁和方式，主动点击「设置蓝牙打开即开锁」或「设置网络打开即开锁」。下一页显示目标、误启动风险、确认和取消按钮。用户确认后，后续从眼镜打开会直接提交一次请求，无二次口令或逐次确认。
- 返回手机「语音口令」页，点「保存并使用语音口令」即可停用自动模式。更换构建、重新配对、切换方式或重新授权后需要重新启用。已提交的请求不能撤回。结果未知时先现场核实。
- 无开门演示请确认选中蓝牙，然后点助手「开始演练 · 不开门」。网络模式不受该选项保护。不要为审核提供生产凭据或住户门锁资料。

## GitHub Release

1. 同步更新 [RApp 版本](../apps/StarDoor/manifest.json)、[助手版本](../apps/android/doorlite/build.gradle)及[清单校验预期](../apps/android/tools/check-doorall-manifest.py)。按[构建指南](development.md)准备环境，确认使用原签名，执行 `make check`。核实应用 ID、版本、证书、依赖许可和权限。
2. 在仓库根目录归档文件，校验与上传使用同一份 APK。不要上传私钥、日志、历史安装包或开发签名的 RPK。

   ```sh
   version=v1.0.2
   mkdir -p "releases/$version"
   cp apps/android/doorlite/build/outputs/apk/release/doorlite-release.apk "releases/$version/Xinghe-Assistant.apk"
   (cd "releases/$version" && shasum -a 256 Xinghe-Assistant.apk > SHA256SUMS.txt && shasum -a 256 -c SHA256SUMS.txt)
   ```

3. 在目标提交打版本标签。创建正式 Release，附上 `Xinghe-Assistant.apk` 和 `SHA256SUMS.txt`。描述中标注最低系统版本、兼容 RApp、真实测试范围、升级和停用方法。不要用旧标签覆盖已发布版本。
4. 核对公开下载后的哈希与证书。每次保留相同的 APK 文件名，Park 可长期引用[最新正式版下载](https://github.com/eternityTian/xinghe-door/releases/latest/download/Xinghe-Assistant.apk)。如将来协议不兼容，改用[版本固定链接](https://github.com/eternityTian/xinghe-door/releases/download/v1.0.2/Xinghe-Assistant.apk)并标明适用版本。参阅 [GitHub Release 链接规则](https://docs.github.com/en/repositories/releasing-projects-on-github/linking-to-releases)。

## RApp 送审

1. 按[雷鸟发布指南](https://open.rayneo.cn/portal/guide/index.html)准备开发者主体与联系人。首次在本机初始化应用发布签名，口令只在终端输入，随后离线备份原私钥和口令。已有密钥必须复用，勿随意更换。

   ```sh
   cd apps/StarDoor
   npx --no-install rapp signing init --type app-release
   npm run build:release
   npx --no-install rapp verify build/signed/StarDoor.rpk --release
   ```

2. 首次绑定时向平台提交 `developer-public.spki.der` 公钥。只上传本次验签成功的 `build/signed/StarDoor.rpk`。构建脚本会注入新编号，直接执行 `rapp build --mode release` 会绕过此步骤。请勿上传私钥、签名配置或 `build/device` 下的开发签名包。
3. 按平台当期要求准备图标、真实界面素材、开发者介绍、各语种隐私政策、用户协议与有效联系方式。仓库的 [数据说明](privacy.md) 可用于核对处理范围，README 中的模拟示意图只供教学。不得将示意图当作真机截图送审。
4. 核对平台有关关键操作确认、取消及外部链接的要求。说明启用时的用户确认和后续直接执行的区别。保留同一签名包的真机演练记录。审核通过后再在 README 中加入确切的商店地址。
