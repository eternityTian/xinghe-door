# 雷鸟 iO · HelloWorld

这是雷鸟官方 `@rayneo/rapp-pack` 1.0.0 生成的 TypeScript 名片示例，使用本地调试包名 `com.ettiancoder.hellorapp`。手机上的「雷鸟 AI 眼镜」App 负责运行应用，iO 负责显示和交互。Mac 上已经安装了项目依赖，可直接试用 [HelloWorld.rpk](build/HelloWorld.rpk)。

## 第一次在眼镜上运行

1. 在安卓手机上安装或更新[雷鸟 AI 眼镜](https://www.rayneo.cn/support.html)，登录并用蓝牙连接 iO。眼镜固件至少需要 `1.0.7.11`。建议用 Android 11 及以上版本。开发指南写的是 Android 10 起，客户端下载页对 iO 的要求更高。
2. 在 App 右上角点头像，进入个人中心，向下找到并开启「开发者模式」。打开 DevTool，在底部「眼镜或模拟器管理」里确认当前选中已连接的 iO。
3. 将 `build/HelloWorld.rpk` 传到手机的 `Download` 目录。打开 DevTool → 运行与调试 → 导入 RPK，选中这个文件。
4. 进入 Park → 我的 → HelloWorld → 打开。中文界面应显示「张小明」名片。选择「打个招呼」后计数应递增，选择「查看邮箱」后应能展开和收起示例邮箱。

## 改代码并在眼镜上看效果

让手机与 Mac 连接同一个可互访的 Wi-Fi。在 Mac 终端的仓库根目录执行以下命令。

```bash
cd examples/HelloWorld
npm run dev -- --open
```

保持终端运行，在手机 DevTool 顶部「工程热更新」里点「扫描工程二维码」，扫描 Mac 浏览器中的二维码。也可以粘贴终端里的配对文本再点「核对工程并连接」。显示「电脑已连接」后，试着将 [名片页面](src/ContactCardScene.ts) 开头的 `contact.name` 改成自己的昵称，保存后看眼镜上的名字是否更新。按 Ctrl+C 结束调试。

蓝牙配对连接的是手机和眼镜，工程二维码连接的是手机和 Mac。只想热更新时，完成前两步设备准备后即可扫码，无需先导入 RPK。

- 若扫码连接失败，按 Ctrl+C 后运行 `npm run dev -- --configure --open`，选 Network 和 Mac 当前 Wi-Fi 的 IPv4 地址。避开 `127.0.0.1` 和 VPN 的虚拟网卡。
- 若二维码过期，保持服务运行，在同一目录另开终端执行 `npx --no-install rapp pair`。

## 重新检查和打包

在工程目录执行以下命令。换电脑或缺少依赖时，先安装 Node.js 24.11+ 并运行 `npm ci`，从锁文件恢复依赖。无需全局安装 CLI。

```bash
npm run lint && npm run check && npm run build
```

产物为 `build/HelloWorld.rpk`。首次打包时 CLI 会在本机生成调试私钥 `~/.rapp/development-key.pem`，只需把 RPK 传到手机。上架时另行准备正式签名和平台认证。

应用入口在 [src/main.ts](src/main.ts)，中文文案在 [res/strings/zh-CN.json](res/strings/zh-CN.json)。更多用法见[官方开发指南](https://open.rayneo.cn/portal/guide/index.html#glossary)和 [SDK 接口参考](https://open.rayneo.cn/portal/api/index.html)。
