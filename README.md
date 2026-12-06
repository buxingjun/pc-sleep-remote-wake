# 电脑睡眠远程唤醒

在外面用 Android 手机或电脑浏览器唤醒家里的 Windows 电脑。家中一台常联网的 Android 手机负责转发请求，在局域网内向目标电脑发送 Wake-on-LAN（WoL）唤醒包。

**[下载 Android 3.4 APK 和校验文件](https://github.com/buxingjun/pc-sleep-remote-wake/releases/tag/v3.4)** · [排查唤醒失败](#常见问题)

## 使用前准备

- **被唤醒的电脑**支持睡眠唤醒，网卡在睡眠时仍能接收唤醒包。接网线时用有线网卡的 MAC 地址。只连 Wi-Fi 时，电脑的无线网卡、驱动和固件还需要支持无线唤醒（WoWLAN）。
- **家中的辅助机**用 Android 8.0 或以上手机，连到目标电脑所在的局域网。远程用时让辅助机保持联网，按需接电。
- **外出端**可以用第二台 Android 手机，也可以用仓库附带的电脑浏览器控制页。仅在家中测试局域网唤醒时，一台 Android 手机就够了。

## 1. 设置 Windows

1. 查看 BIOS/UEFI 或电脑厂商工具中是否有 Wake-on-LAN、Wake on WLAN 等选项，开启对应网卡的功能。
2. 打开「设备管理器 → 网络适配器」，选中实际联网的网卡。在「高级」查找并启用「Wake on Magic Packet／魔术封包唤醒」。如果有「电源管理」页且提供相应选项，勾选「允许此设备唤醒计算机」和「只允许魔术封包唤醒计算机」。可用选项取决于机型和驱动。
3. 电脑开着且连网时，在终端运行 `ipconfig /all`。记下对应网卡的「物理地址」和「IPv4 地址」。如果用 Wi-Fi 并启用了随机硬件地址，用当前网络下显示的 MAC。若地址经常变化，可给这个家庭 Wi-Fi 使用固定的硬件地址，并在路由器里给电脑保留 IPv4 地址。
4. 第一次测试时，电脑插电，从「开始 → 电源 → 睡眠」进入睡眠。先用这个入口测通，再测合盖等自己平时的用法。休眠、关机、断电后的支持情况要按机型另测。 [Windows 电源状态说明](https://learn.microsoft.com/zh-cn/windows/win32/power/system-power-states)

## 2. 装 APK，先测局域网

1. 在家中 Android 辅助机上安装 `RemoteWake-v3.4-fixed.apk`。如果 Android 提示安装来源权限，只为你用来打开这个 APK 的浏览器或文件管理器开启安装权限。
2. 打开「电脑唤醒 3.4」。自己取一个账号名，通过「生成随机口令」生成并妥善保存一组口令。以后配对外出端时使用同一组账号名和口令。
3. 进入「辅助机」，填上目标电脑网卡的 MAC 地址。**建议填上同一网段的电脑 IPv4。** 3.4 会尝试向该 IP 单播，同时发送局域网广播，端口为 UDP 9。留空时使用自动广播。
4. 让电脑进入睡眠。等约 30 秒，点「局域网试唤醒」，观察电脑是否真的恢复。然后按需要再测一次睡了几分钟的情况。

## 3. 开启外网唤醒

1. 局域网测试成功后，在辅助机点「开启后台接收」，等状态变成「后台接收已连接」。允许通知可在通知栏看到接收状态。若锁屏后收不到请求，点「电池设置 · 允许持续接收」，并检查手机厂商的后台和自启动管理。
2. **用另一台 Android 手机控制。** 也装上同一个 APK，填入辅助机的账号名和口令，进入「外出控制」，点「唤醒电脑」。
3. **用电脑浏览器控制。** 在辅助机点「复制电脑用的唤醒链接」。复制内容带有配对密钥，自己保管。可以用仓库附带的控制页接收这段链接，具体见下节。
4. **用手机流量验收。** 家中辅助机继续连家里的 Wi-Fi，确认通知栏还显示已连接。让外出的手机关闭 Wi-Fi、用移动数据，然后唤醒刚进入睡眠的电脑。电脑恢复后，可照常用你原有的远程桌面工具连接。

### 用仓库附带的电脑控制页

在**用来发指令的电脑**上下载或克隆本仓库。有 Python 3 的话，在仓库根目录运行以下命令，保持窗口打开。

```powershell
python -m http.server 8000 --bind 127.0.0.1 --directory web
```

在该电脑的浏览器打开 [本地唤醒页](http://127.0.0.1:8000/)。把辅助机复制的**完整唤醒链接**粘贴到「配对链接或密钥」输入框，再点「唤醒电脑」。这份页面兼容 3.4 APK 复制的链接格式。也可以把 [web](web/) 目录放到自己信任的 HTTPS 静态站点上，从那里打开。

## 常见问题

| 现象 | 怎么查 |
| --- | --- |
| 提示「已提交唤醒包」，电脑仍没醒 | 这条回执表示辅助机的 UDP 发送调用成功。确认电脑是否真的在睡眠、MAC 是否对应当前网卡，以及电脑和辅助机是否在同一个局域网。Wi-Fi 唤醒需要 WoWLAN。 |
| 显示「辅助机未找到同网段连接」 | 检查辅助机的 Wi-Fi 和电脑的当前 IPv4。尽量让两台设备都接在允许设备互通的主网络上。访客网络或 AP 隔离可能挡住数据。 |
| 安卓提示「局域网唤醒包发送失败」 | 先连对家中的 Wi-Fi。检查是否有 VPN 或 Android 网络绑定限制，更新到 3.4，填入当前的同网段 IPv4 后重试。若仍失败，记录提示中的错误号，分开测试单播和广播能否到达。 |
| 以前能唤醒，现在不行 | 先重做局域网测试。检查电脑换了网卡、随机 MAC、DHCP 分配变化、驱动或 BIOS 更新后唤醒选项变化。刚睡能醒、久睡不醒时，查是否进入休眠，或辅助机后台接收是否掉线。 |
| 局域网能醒，外网未收到回执 | 确认辅助机状态是「后台接收已连接」，两端账号和口令一致，系统时间自动同步，两端都能访问 `ntfy.sh`。辅助机被强行停止后，重新打开应用检查后台接收。 |
| 家里是对称型 NAT、运营商 CGNAT | 外出端和辅助机各自向 `ntfy.sh` 建立出站 HTTPS 连接，通常无需公网 IP 或路由器端口转发。后续远程桌面工具如何连电脑，取决于那个工具自己的联网方式。 |

Windows 终端里可以用 `powercfg /a` 查看可用睡眠状态，`powercfg /devicequery wake_armed` 查看 Windows 当前允许唤醒的设备，`powercfg /lastwake` 查看上一次记录的唤醒来源。 [Microsoft powercfg 命令文档](https://learn.microsoft.com/zh-cn/windows-hardware/design/device-experiences/powercfg-command-line-options)

## 工作方式与配对

外出端通过 HTTPS 向 `ntfy.sh` 发布带 HMAC-SHA256 签名的请求。家中辅助机校验签名、时间和请求编号后，在自己的局域网内发送 WoL 魔术包，再回传带签名的发送结果。账号名和口令在本地派生签名密钥，目标电脑的 MAC 和 IP 也由辅助机本地配置。 [ntfy 消息接口](https://docs.ntfy.sh/subscribe/api/)

`ntfy.sh` 是第三方中继。两端能访问它才可以远程传送指令。配对链接中的密钥可以控制唤醒，请用随机口令，保留在自己的设备上。怀疑配对信息泄露时，在两端重新用新口令配对。电脑实际是否上线，可以通过本机画面或原本使用的远程桌面确认。

## 版本和构建

- 3.4 的 Android 包名为 `app.lanwake.companion.fixed`，桌面名称为「电脑唤醒 3.4」。GitHub Release 复用了这次排查交付的 APK。该 APK 使用 Android 调试证书签名。安装同一包名的更新时，Android 要求签名匹配。 [Android 应用签名](https://developer.android.com/studio/publish/app-signing)
- 旧版与 3.4 如果能并存，只在准备当辅助机的版本开启「后台接收」。更换签名要重新安装时，先在自己的设备上记好账号、口令和网卡配置。
- [Android 源码](app/src/main/)和[浏览器控制页](web/)都在本仓库。Windows 电脑端用系统自带的 WoL 支持。

Android 构建使用 JDK 21、Android SDK Platform 35、Build-Tools 35.0.0，以及 Linux 或 WSL 下的 Bash 和 `zip`。WSL 使用 Linux 版 Android SDK。准备自己的 PKCS12 或 JKS 签名库与密码文件，保存在仓库目录之外。

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export WAKE_SIGNING_STORE=/path/to/signing-key.p12
export WAKE_SIGNING_PASSWORD_FILE=/path/to/signing-password.txt
bash build.sh RemoteWake-v3.4.apk
```

校验下载的原版 APK 可用 PowerShell 的 `Get-FileHash .\RemoteWake-v3.4-fixed.apk -Algorithm SHA256`。把输出与 Release 同目录的 `RemoteWake-v3.4-fixed.apk.sha256` 比对。
