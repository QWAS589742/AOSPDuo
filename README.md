# AOSPDuo

把状态栏里的 **Wi-Fi、移动信号、电量** 合并成一个仿 iPhone「Duo」风格的三合一图标，适用于 **AOSP / LineageOS** 系统。

AOSPDuo 是一个 LSPosed 模块，只作用于系统界面（`com.android.systemui`）。它基于 [yixing233/HyperDuo](https://github.com/yixing233/HyperDuo)（原版面向小米 HyperOS / MIUI）修改，把状态栏的注入方式改成了适配 AOSP 的 `BatteryMeterView`。

## 样式

- **圆环**：外圈是电池环，环里是 Wi-Fi 弧线和电量数字，底部是移动信号点，充电时显示闪电。
- **胶囊**：轮廓本身表示电量，左侧显示时间，右侧放一项读数，上下两排点表示移动信号。

每一项都可以在设置里单独开关、换位置，关掉的项会交还给系统原生图标。

## 已验证环境

| 项目 | 内容 |
| --- | --- |
| 机型 | 荣耀 50 SE（JLH-AN00） |
| 系统 | LineageOS 21（Android 14） |
| 框架 | 支持 libxposed API 102 的 LSPosed |

只在上表的环境测试过。理论上，其他没有大改系统界面、且用同样方式显示状态栏的 AOSP / 类原生系统也可以用；国内厂商深度定制的系统（MIUI、HyperOS、ColorOS 等）不在适配范围内。某个功能找不到对应的系统方法时会自动跳过，不会崩溃。

## 与上游相比的改动

- 适配 AOSP / LineageOS 的状态栏（电池图标、Wi-Fi 与移动信号）。
- 修复胶囊样式的时间不显示。
- 修复电池回调在后台线程触发时图标尺寸设置失败。
- 修复充电、拔掉充电器后胶囊被系统重置为很小的尺寸。
- 去掉设置页里的「Root 授权」卡片（右上角已有重启系统界面的按钮）。
- 更新检查指向本仓库的 Releases。

## 安装

1. 从 [Releases](https://github.com/QWAS589742/AOSPDuo/releases) 下载最新的 APK 并安装。
2. 打开 LSPosed 管理器，启用 AOSPDuo。
3. 在作用域里勾选「系统界面」（`com.android.systemui`）。
4. 在 LSPosed 里点「重启作用域」，或重启手机。

## 版本

当前版本 1.7.4，版本号与上游 HyperDuo 的 1.7.4 对应。

## 开发

构建方式、模块结构和 Hook 清单见 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)。

## 致谢

- [yixing233/HyperDuo](https://github.com/yixing233/HyperDuo)：原项目与全部三合一图标的绘制、设置界面。
- [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix)：设置界面的 MIUI 风格组件。

## 免责声明

- 本项目的部分代码由 AI 辅助生成或直接编写，作者只在上表的设备上做过测试，不保证在其他设备或系统上能正常工作。
- 模块修改的是系统界面，使用不当可能导致状态栏显示异常、系统界面反复重启等问题。安装前请做好备份，并确认自己知道如何在 LSPosed 中禁用模块。
- 本项目是第三方修改版，与原项目作者无关，问题请到本仓库反馈，不要打扰上游。
- 使用本软件造成的任何后果由使用者自行承担。

## 许可证

**GNU General Public License v3.0（GPL-3.0）**，全文见 [LICENSE](LICENSE)。

Copyright (C) 2026 yixing233 与 HyperDuo 贡献者，以及本仓库的修改者。

分发本项目的修改版本或编译好的 APK 时，必须以同一协议公开对应的源代码。

本软件不提供任何担保。模块修改的是系统界面，安装不当可能导致系统界面异常，请自行承担风险。
