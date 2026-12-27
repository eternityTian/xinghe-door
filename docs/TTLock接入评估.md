# 星河测试与通通锁接入评估

目标是在安卓手机锁屏时，用雷鸟 iO 旋钮打开「星河测试」，在 15 秒内说出指令，由身边的手机在门口通过低功耗蓝牙（BLE）与指定门锁通信。

**已验证**　退出星河测试、锁屏、从眼镜主页重新打开应用并说「打卡」，眼镜显示成功。手机锁屏状态由佩戴者确认。

**Android 测试机**　Redmi Note 14 Pro+，澎湃 OS 3.0.3.0.WOPCNXM，Android 16（API 36）。用户已确认开放平台应用通过审核，独立的 [LockTest 只读调试版](../apps/android/README.md) 已安装并启动。

**真机结果**　用户将「星河助手 · 锁屏测试」单应用省电策略改为「无限制」后，0.1.1 版在 USB 连接下完成一次 30 秒本地模拟。Android 记录的实际等待时间为 30.016 秒，回执前后均为已锁定、非交互、屏幕 OFF。此前同版本对照超过时间窗口。详见 [Redmi 现场记录](../apps/android/README.md#redmi-note-14-pro-现场记录)。

**云端检查通过**　用户在 Mac 上运行只读检查，终端显示目标钥匙唯一匹配、状态正常、有管理授权、蓝牙字段齐全。已确认 USB 上只有一台已授权的目标 Redmi，调试包可访问自己的目录，手机与 Mac 时差小于 30 秒。本次检查未向手机发送钥匙。

**锁屏蓝牙读取通过一次**　后续已成功接收测试钥匙。用户拔线到门旁测试，手机按预设倒计时发起读取，约 2 秒后收到 SDK 返回的门锁电量 66%。两次采样均为已锁定、非交互、屏幕 DOZE。详见[蓝牙实测记录](../apps/android/README.md#拔线后的蓝牙实测)。

**下一步**　先验证无钥匙消息往返。手机开启限时接收并锁屏，眼镜端通过旋钮打开应用，说「打卡」。手机应返回同一请求编号的回执，眼镜收到后再显示「手机已响应」。断开电脑测试，另验证停止接收、重复和过期请求不会误报成功。通过后再将测试消息接到只读电量操作。

## 1. 先核对授权

1. 到[通通锁中国站](https://cnopen.ttlock.com/register)注册开发者账号并申请应用。审核通过后在管理中心获取应用凭据。按[官方 FAQ 第 2 节](https://cnopen.ttlock.com/document-pages/example/FAQ)，基础版免费，月度接口额度为 3 万次。申请以实际审核为准。
2. 确认自己能用**收到钥匙的通通锁 App 账号和登录密码**登录。已有账号可[直接使用](https://cnopen.ttlock.com/document-pages/cloud/user/register)。开发者账号用于申请应用，门锁键盘密码不参与此流程。
3. 在自己控制的电脑或后端，按[获取令牌](https://cnopen.ttlock.com/document-pages/cloud/oauth2/getAccessToken)和[名下钥匙列表](https://cnopen.ttlock.com/document-pages/cloud/ekey/list)文档，先认证，再用 `POST /v3/key/list` 分页查询。只输出是否匹配、状态、有效期和必要字段是否齐全。别名可能重复，应在本机核对目标设备。
4. 检查 `keyStatus` 为[正常使用](https://cnopen.ttlock.com/document-pages/cloud/ekey/status)（`110401`），时间在 `startDate` 和 `endDate` 允许范围内，且有 `lockData` 和 `lockMac`。授权管理员可以持有普通用户类型的钥匙，另看 `keyRight` 判断管理授权。不要把最高管理员身份或远程开锁开关设为蓝牙开锁条件。[名下锁列表](https://cnopen.ttlock.com/document-pages/cloud/lock/list)只返回最高管理员添加的锁。

若查不到，先核对账号、站点、分页和发钥匙方的授权状态。无需为了测试重置锁、重新绑定、提权或开启远程开锁。[官方没有沙箱](https://cnopen.ttlock.com/document-pages/userGuide/getStarted)，第一版只做授权检查和蓝牙读取。

## 2. 手机和眼镜各做什么

| 组件 | 职责 |
| --- | --- |
| 星河测试 Rapp | 旋钮打开、限时收音、显示目标、确认和结果。只发短时单次请求，不接收电子钥匙。 |
| 自己控制的后端 | 按[官方接入指南](https://cnopen.ttlock.com/document-pages/userGuide/ekey)保管应用密钥、处理账号认证和钥匙同步。可先用 Mac 本地工具验证权限。 |
| Android 伴侣应用 | 集成[通通锁 Android SDK V3](https://github.com/ttlock/Android_SDK_Demo)，检查用户授权、目标锁、时效及请求唯一性。由手机直接连接门锁，网关不参与。 |

当前项目的 [Rapp 运行环境](../examples/VoiceTest/node_modules/@rayneo/rapp-pack/docs/zh/guide/platform-basics.md) 没有原生插件，不能把 Android 库直接打进眼镜应用。[网络策略](../examples/VoiceTest/node_modules/@rayneo/rapp-pack/api/API_REFERENCE.md#L1094)也限制正式版普通 HTTP 请求，不能依赖调试时的本机回环放行。优先用无门锁权限的测试消息验证通信。如果采用受控 HTTPS 服务中转，眼镜应用和手机伴侣都需要联网，服务只转发已认证、短时、绑定设备的一次性请求。手机端独立判断是否允许执行，断网后不补发。

## 3. 先在锁屏下读电量

- Mac 准备 [Android Studio 与 Android SDK](https://developer.android.com/studio)，使用安卓真机。官方[配置示例](https://cnopen.ttlock.com/document-pages/appSdkV3/androidSdkDemoV3/androidExample/instruction)使用 `com.ttlock:ttlock:3.5.7`。初始化蓝牙服务后，用 [SDK 第 18 项 getBatteryLevel](https://cnopen.ttlock.com/document-pages/appSdkV3/androidSdkDemoV3/lockApis) 做首次通信测试。不要用云端列表中的电量当作蓝牙成功证据。
- 手机开蓝牙，在解锁时完成[附近设备授权](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)。先从可见页面手动开启有通知、可停止且限时的 [connectedDevice 前台服务](https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device)，再锁屏。前台服务运行期间手机可以熄屏。Android 12 起对[后台新启前台服务](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)有限制。
- Android 允许[后台连接 BLE](https://developer.android.com/develop/connectivity/bluetooth/ble/background)，但进程被结束会断连，且[无过滤扫描在熄屏时会暂停](https://developer.android.com/reference/android/bluetooth/le/BluetoothLeScanner#startScan(android.bluetooth.le.ScanCallback))。[开关锁示例](https://cnopen.ttlock.com/document-pages/appSdkV3/androidSdkDemoV3/androidExample/unlockLock)接受已知锁地址，公开示例没有说明 SDK 内部是否仍会扫描。读取电量和实际开锁的 SDK 路径也可能不同。

| 顺序 | 判断标准 |
| --- | --- |
| 亮屏，在门口读取 | 获得本次 SDK 成功回调。若不支持读取，先查机型和权限。 |
| 远离门锁时启动限时服务并锁屏，再走到门口 | 由测试服务倒计时发起一次读取。全程不亮屏、不预连，区分新建连接与沿用已有连接。 |
| 关掉电脑调试，锁屏一段时间后重复 | 记录服务是否仍运行、回调时间和脱敏错误码。另测服务被停止时能否明确提示不可用。 |
| 眼镜端接入 | 先传无害的测试消息，收到手机回执后，再用同一路径触发读取。重复、过期、撤销、目标不符的请求都拒绝。 |

### Redmi 真机对照

先保留当前系统设置。测试时分别采集 [设备锁定状态](https://developer.android.com/reference/android/app/KeyguardManager#isDeviceLocked())、[交互状态](https://developer.android.com/reference/android/os/PowerManager#isInteractive())和[主屏显示状态](https://developer.android.com/reference/android/view/Display#getState())。锁屏测试应看到「设备已锁定」，息屏测试同时看「非交互」和「屏幕 OFF」。息屏显示可能进入 DOZE，不单凭页面隐藏判断锁屏。

如果长延时测试失败，再对比关闭普通或超级省电时的结果。小米国际站的同名机型说明了[省电模式](https://www.mi.com/global/support/faq/details/KA-526422/)会减少后台活动，[后台锁定](https://www.mi.com/global/support/faq/details/KA-524985/)主要防止一键清理误关应用。国行版本菜单可能有差异。先区分服务被停、蓝牙未连接、指令未送达，不一次更改多项设置。

## 4. 真实开锁前的边界

仅在原有授权范围内使用。账号密码、应用密钥、令牌、原始接口响应和钥匙数据不进入聊天、代码仓库、Rapp 或日志。手机如需缓存，用 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 保护加密密钥。遵守[开锁需要联网的设置](https://ttlockdoc.ttlock.com/docs/快速学习/App/特殊场景)，首版无法确认授权仍有效时停止。

语音只表达意图。建议手机先做短时单次授权，眼镜显示指定门锁并由旋钮再次确认。若选择每次都需手机生物识别，则需每次在手机上确认。超时或通信结果不明时不重试，不显示开锁成功。保留原有开门方式。读电量通过后，实际开锁仍需另行明确授权并在现场验证。
