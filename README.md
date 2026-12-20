# Wear HID Enabler

一个 **LSPosed 模块**：让 Samsung Galaxy Watch（Wear OS / One UI Watch）的**原生蓝牙设置页**能够发现、配对并连接蓝牙鼠标、键盘等 HID 设备。

实测环境：**SM-L310（Galaxy Watch7 44mm 蓝牙版） / One UI 8 Watch / Wear OS 6 / Android 16**，KernelSU（BakaSU/ReSU）+ Zygisk Next + LSPosed 2.2.2（API 102）。

> 本仓库只包含模块本体（Xposed hook 源码）与构建脚本，**不包含预编译 APK，也不包含提示/说明用的 UI Activity**。

## 背景

Wear OS 手表默认的蓝牙设置页只能扫描/配对音频设备，鼠标、键盘这类 HID 外设会扫不到。反查系统后确认并不是蓝牙栈不支持：

- 协议栈 **HID Host 已启用**：`bluetooth.profile.hid.host.enabled=true`，`HidHostService` 运行，底层 `shim::legacy::hid status: BTIF_HH_ENABLED`。
- 真正拦路的是 Samsung 的设置 App（`SecClockworkSettings`，包名 `com.google.android.apps.wearable.settings`）：
  1. `StBluetoothMainFragment.isDeviceSupported()` 和 `StBluetoothScanFragment.isDeviceSupported()` 只放行 `BluetoothClass.Major` 为 `1024`（`AUDIO_VIDEO`）的设备；鼠标/键盘是 `1280`（`PERIPHERAL`），被直接过滤。
  2. 设置代码里本来有 HID 分支，但入口被 `BluetoothAdapter.semGetB2bHidSupport()` 挡住；该方法在 framework 里是空实现，固定返回 `false`。

## 模块做了什么

只在设置 App 进程内做两处 hook：

| Hook 目标 | 改动 |
| --- | --- |
| `android.bluetooth.BluetoothAdapter#semGetB2bHidSupport()` | 强制返回 `true`，打开设置页里的 HID 分支 |
| `StBluetoothMainFragment#isDeviceSupported(BluetoothDevice)`<br>`StBluetoothScanFragment#isDeviceSupported(BluetoothDevice)` | 对 HID 设备（Major=PERIPHERAL 或带 HID / HOGP UUID）返回 `true` |

之后就是系统自己的流程：设置页列出鼠标/键盘 → 点击调用 `BluetoothDevice.createBond()` 配对 → 系统 `HidHostService` 接管输入。**不需要额外 App 常驻**，也不修改系统分区。

## 安装

### 1. 构建

仓库不含预编译 APK，需要自行构建：

```bash
# 依赖：JDK 17+、Android SDK（build-tools 35/36 + 任一 android-35/36 platform）
# 可选环境变量：ANDROID_SDK_ROOT 或 ANDROID_HOME
bash build.sh
```

产物：`build/WearHID-Enabler.apk`（本地自签名，`keys/wearhid.jks` 首次构建时自动生成）。

### 2. 安装（手表已 root 且装了 LSPosed）

```bash
adb install -r build/WearHID-Enabler.apk
```

1. 打开 **LSPosed 管理器 → 模块**，勾选启用 **Wear HID Enabler**。
2. 点进模块，**作用域只勾选「设置」**（`com.google.android.apps.wearable.settings`）。
   - 不要勾选系统框架或蓝牙进程：模块在其它包名下不会执行任何逻辑，保持最小作用域更安全。
3. 强行停止设置 App（或重启手表）使 hook 生效：
   ```bash
   adb shell am force-stop com.google.android.apps.wearable.settings
   ```

### 3. 配对鼠标/键盘

1. 打开手表 **设置 → 蓝牙**，停留在「可用设备」页面（此时正在扫描）。
2. 把鼠标/键盘切到配对模式。
3. 设备会出现在「可用设备」里，点它配对；若弹确认框则确认。
4. 配对完成后即可使用，不需要保持设置页打开。

## 验证 hook 生效

```bash
adb logcat | grep WearHidEnabler
```

应能看到：

```
WearHidEnabler: loaded in com.google.android.apps.wearable.settings
WearHidEnabler: hooked BluetoothAdapter.semGetB2bHidSupport -> true
WearHidEnabler: hooked isDeviceSupported in ...StBluetoothMainFragment
WearHidEnabler: hooked isDeviceSupported in ...StBluetoothScanFragment
```

也可以确认设置页扫描时底层确实在做经典蓝牙发现：

```bash
adb shell dumpsys bluetooth_manager | grep -E "Discovering:|BTIF_HH"
```

## 限制与注意

- **仅针对 Samsung 的 Wear OS / One UI Watch 蓝牙设置页**（`SecClockworkSettings`）。Google 原生 Wear OS、Pixel Watch 等可能不适用。
- 设置页只做**经典蓝牙（BR/EDR）发现**。纯 BLE（HOGP-only）鼠标不会出现在列表里，需要另做 BLE 扫描/连接方案。
- 系统或设置 App 更新后类名/方法可能变化，hook 可能失效，需要重新确认 hook 点。
- 不修改系统分区，全部是进程内 hook；禁用模块或取消作用域后重启即可恢复原状。
- 本项目不包含任何 Samsung 专有代码，仅基于对系统公开安装包的分析实现运行时 hook。

## 仓库结构

```
AndroidManifest.xml          LSPosed 模块清单（无 launcher Activity）
assets/xposed_init           模块入口类 com.teng.wearhid.Enabler
src/com/teng/wearhid/        hook 逻辑
stubs/                       编译期 Xposed API 桩（不打进 APK；运行时由 LSPosed 提供）
build.sh                     无 Gradle 构建脚本
LICENSE                      AGPL-3.0
```

关于 `stubs/`：模块编译需要 `de.robv.android.xposed.*` 的签名，这里只放了用到的桩类，**不会打包**（`build.sh` 在 d8 前删除 `build/classes/de`）。要注意真实的 `XC_LoadPackage` 位于 `de.robv.android.xposed.callbacks` 包、`XposedHelpers.findAndHookMethod` 返回 `XC_MethodHook.Unhook`；桩类签名必须与真实 API 完全一致，否则模块在运行时会出现 `AbstractMethodError` / `NoSuchMethodError`。

## 许可

[AGPL-3.0-or-later](LICENSE)。

作者：TENG
