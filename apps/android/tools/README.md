# Mac 端电子钥匙检查

在项目根目录 `xinghe-door` 的可信终端中运行。需要 Python 3.9+，仅用标准库。默认不联网。以下测试模拟云端、USB 和手机，不需要凭据。

```sh
python3 -IB -m unittest discover -s apps/android/tools -p 'test_ttlock_check.py'
```

## 先核对官方账号

```sh
python3 -I apps/android/tools/ttlock_check.py --live
```

此命令访问通通锁中国站生产服务。按提示输入目标别名、审核通过的应用 clientId 和 clientSecret、**收到电子钥匙的通通锁 App 账号和登录密码**。手机号请带区号。所有输入隐藏，请手动键入，不要把凭据放进命令、文件、剪贴板、聊天或录屏。

旧版检查和导入工具可从 `apps/android/.tools/lock-alias` 读取本机默认别名。这个文件只放一行锁别名，不存放账号或密钥，不提交到 Git。若未设置，请手动输入完整别名。

工具只[获取令牌](https://cnopen.ttlock.com/document-pages/cloud/oauth2/getAccessToken)并分页查询[名下钥匙](https://cnopen.ttlock.com/document-pages/cloud/ekey/list)。只有唯一同名、状态正常、当前处于明确的起止时间内且蓝牙字段齐全的钥匙能通过。不会显示令牌、钥匙内容、蓝牙地址或原始错误。此步骤不连接手机，不验证蓝牙。

## 可选的 USB 传送

确认已安装本项目的 Android 调试包，仅通过 USB 连接一台已授权的自用真机。关闭无线调试及模拟器。使用项目本地 Android SDK 时运行以下命令。若已设置好自己的 ANDROID_HOME 或 PATH 中已有 adb，可省略前面的变量赋值。

```sh
ANDROID_HOME="$PWD/apps/android/.tools/android-sdk" python3 -I apps/android/tools/ttlock_check.py --live --send
```

重新检查通过后，先在手机点「接收钥匙」，再在电脑上按回车确认。90 秒超时，按 Ctrl+C 可取消。仅在一次性握手校验通过后传输本次读取所需的钥匙数据与时效信息。不会给其他账号发钥匙，也不会调用开锁接口。

手机将原有钥匙数据在内存中保留最多 5 分钟。该期限仅约束本次测试，原钥匙的实际权限与有效期仍由通通锁管理。若无成功回执，请先核对手机状态。测试完关闭接收并断开 USB 调试。
