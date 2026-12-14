# SoftApHelper (Xposed)

用于配置 Android 热点的 Xposed 模块。

> 本项目已迁移到 **新版 libxposed Xposed API 102**（`io.github.libxposed:api:102.0.0`），采用现代模块格式（`META-INF/xposed/`），不再依赖旧版 `de.robv.android.xposed`（api-82）。

## 功能

1. 自定义 Wi-Fi 热点 IPv4 地址（Android 9+）及以太网共享 IPv4 地址（Android 11+）。
2. 隐藏热点的计费网络标记（Android 10+）。
3. 自定义或随机生成热点 BSSID，并可选择每次开启热点时重新随机（Android 13+）。
4. 配置 5 GHz 热点的可选信道和最大带宽（Android 13+）。
5. 阻止 Wi-Fi 热点向客户端通告 IPv6（Android 11+，实验性功能，默认关闭）。

## 界面

- 简洁（Minimal）风格，卡片式分区，弱化装饰。
- 沉浸式：界面延伸到系统栏下方（edge-to-edge），状态栏/导航栏使用与页面一致的不透明背景块，滚动时内容不会与时间/图标重叠。
- 自动跟随系统深浅色：基于 `values` / `values-night` 资源，日间使用浅色、夜间使用深色主题与配色。

## 环境与兼容性

| 项目 | 说明 |
| --- | --- |
| Xposed API | `io.github.libxposed:api:102.0.0`（现代 API） |
| 框架 | 支持 libxposed API 101/102 的 LSPosed 等框架 |
| minSdk | 26（Android 8.0，现代 Xposed API 的最低要求） |
| compileSdk | 37（构建用） |

现代 Xposed API 由框架在运行时提供，模块以 `compileOnly` 方式编译，因此 APK 中不打包 API 实现。

## 构建

仓库已配置 GitHub Actions，推送后自动构建**未签名的 release APK**（无需配置签名）：

- 工作流：`.github/workflows/build.yml`
- 触发：推送到 `master`/`main`、打 `v*` 标签、Pull Request，或手动 `workflow_dispatch`
- 产物：Actions 运行页面中的 `SoftApHelper-unsigned` Artifact（`app-release-unsigned.apk`）

由于产物未签名，安装前需自行使用 `apksigner`/`jarsigner` 或所属框架的方式完成签名。

本地构建：

```bash
# 需要 JDK 21、Android SDK（platform android-37.0、build-tools 37.0.0）
./gradlew assembleRelease
```

## 使用方法

1. 安装模块，在 LSPosed 中启用并确认下方的[作用域](#作用域)，然后重启手机。
2. 打开 SoftApHelper，设置热点 IP、BSSID、5 GHz 信道/带宽或 IPv6 选项，点击「保存配置」。
3. 关闭并重新开启热点，使新配置生效。页面中的「当前状态」会显示最近一次上报的实际 Wi-Fi 热点 IP。

Wi-Fi 热点 IP 默认是 `192.168.1.1`，可选择 `192.168.43.1`、`172.20.10.1`、`172.31.10.1`，也可手动输入。以太网共享 IP 默认是 `192.168.45.1`，需切换到「以太网热点」后单独保存。只接受 `10.x.x.x`、`172.16-31.x.x` 或 `192.168.x.x` 的私有 IPv4 地址，末位不能为 `0` 或 `255`。

BSSID 默认是 `aa:bb:cc:dd:ee:ff`。关闭「替换热点 MAC 地址」后，热点使用系统生成的 BSSID。「随机」按钮生成一个新地址；「每次启动热点随机 MAC 地址」则会在每次开启热点时生成新地址。

5 GHz 信道可输入逗号分隔的列表，页面提供 `36,40,44` 和 `149,153,157,161,165` 两组快捷值；最大带宽可选 `20`、`40`、`80`、`160`、`320 MHz`。只有系统将热点设为 5 GHz，且未指定单个信道或 ACS 可选信道时，模块才会应用这些设置。实际信道和带宽仍受设备、地区和系统限制。

## 作用域

作用域定义在 `app/src/main/resources/META-INF/xposed/scope.list`，默认包含：

```
system
android
com.android.networkstack.tethering.inprocess
com.android.networkstack.tethering
com.google.android.networkstack.tethering.inprocess
com.google.android.networkstack.tethering
```

- 安卓 11 及以下：热点相关类位于系统框架（`system`）。
- 安卓 12 及以上（以及部分安卓 11 设备）：热点相关类位于 `networkstack.tethering` 相关进程。高版本 LSPosed 勾选 Tethering 失败是正常现象，不影响插件生效。
- 如果插件未生效，可尝试勾选更多包名包含 `networkstack.tethering` 的应用。

> 由于 `module.prop` 中设置了 `staticScope=true`，建议只在上述作用域内启用本模块。

## 注意

**网络前缀冲突**会导致网络连接失败（Android 10 及以下），或让系统继续使用随机 IP（Android 11 及以上，日志可能提示 `isConflictPrefix`）。发生冲突时，请在应用中改用其他私有网段。

Android 11+ 中，USB、蓝牙及 P2P 共享仍使用下表中的固定地址；应用内可配置的是 Wi-Fi 和以太网共享地址。

| 类型 | 默认 IP | 应用内可配置 |
| --- | --- | --- |
| Wi-Fi | 192.168.1.1 | 是 |
| 以太网 | 192.168.45.1 | Android 11+ |
| USB | 192.168.42.1 | 否 |
| 蓝牙 | 192.168.44.1 | 否 |
| P2P | 192.168.49.1 | 否 |

## 安卓 14 已知问题

部分安卓 14 系统由于存在缓存，需要手动**重新优化 Tethering**，模块才能生效：

LSPosed - 模块 - SoftApHelper - 长按 Tethering - 重新优化 - 重启手机

## 原理 / Hook 点

- 固定热点 IP：
  - 安卓 9：`com.android.server.connectivity.tethering.TetherInterfaceStateMachine#getRandomWifiIPv4Address`
  - 安卓 10：`android.net.ip.IpServer#getRandomWifiIPv4Address`
  - 安卓 11+：`android.net.ip.IpServer#requestIpv4Address`（判断 `mInterfaceType` 与调用者 `configureIPv4`）
- 阻止下发 IPv6（安卓 11+）：`android.net.ip.IpServer#updateUpstreamIPv6LinkProperties`
- 固定 5G 信道/带宽、BSSID（安卓 13+）：Hook `android.net.wifi.SoftApConfiguration` 构造方法
- 隐藏计费网络标记：`android.net.dhcp.DhcpServingParamsParcelExt#setMetered`

迁移后这些 Hook 通过 `hook(executable).intercept(...)` 以拦截器链方式安装。

## 致谢

[@mmfmkuang](https://github.com/mmfmkuang)

[@dsfgdadg](https://github.com/dsfgdadg)

原项目：[XhyEax/SoftApHelper](https://github.com/XhyEax/SoftApHelper)
