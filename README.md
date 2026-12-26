# 星途 · 行程管家

Android 行程/待办提醒应用，支持到点全屏强制弹窗提醒与 GitHub Releases 自动更新。

## 下载

最新安装包见 [Releases](https://github.com/zwy-zwynb/xingtu-itinerary/releases/latest)。

## 自动更新说明

- App 内置更新仓库地址：`zwy-zwynb/xingtu-itinerary`
- 每次启动会自动请求 GitHub `releases/latest`，发现新版本后提示下载
- 发布新版本时：新建 Release，Tag 使用版本号（如 `v1.3.1`），并上传文件名以 `.apk` 结尾的安装包
- 新版本需要同步修改 `android/app/build.gradle` 中的 `versionCode` 和 `versionName` 再构建 APK
