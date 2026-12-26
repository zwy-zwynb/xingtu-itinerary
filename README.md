# 星途 · 行程提醒 App

星途是一款离线优先的个人行程管理 Android App：基于 WebView 前端 + 原生 Android 提醒/更新桥接，无需注册，行程数据只保存在本机。

## 功能

- 行程管理：新增、编辑、完成、删除，按 今天 / 全部 / 已完成 分类查看，全视图搜索标题、地点、备注和类型
- 强力提醒：全屏提醒弹窗 + 系统通知 + 声音/震动，支持准时、提前 5 分钟、10 分钟、30 分钟、1 小时、2 小时提醒，支持 10 分钟稍后提醒与每日重复
- 本地持久化：行程与设置保存在浏览器 localStorage；设置异常时回退默认设置，不影响已保存行程
- 备份迁移：一键导出 / 分享 JSON 备份；支持选择 `.json` 文件或粘贴内容导入，提供“合并导入”和“覆盖现有”两种方式
- 应用内更新：并发检测 GitHub Release，国内镜像多线路并发下载，SHA-256 校验；前台下载完成直接拉起系统安装器，后台完成发安装通知
- 版本：1.3.5（versionCode 9）

## 目录结构

```
.
├── index.html / styles.css / app.js / sw.js / manifest.webmanifest   WebView 前端
├── icons/                                                            PWA 图标
└── android/                                                          Android 工程（包名 com.xingtu.itinerary）
    └── app/src/main/java/com/xingtu/itinerary/                       原生桥接、提醒调度、应用内更新
```

## 构建 Android APK

需要 JDK 9+ 与 Android SDK（compileSdk/targetSdk 30，minSdk 23）。

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-9.0.1'
$env:ANDROID_HOME = 'path\to\android-sdk'
cd android
gradle assembleDebug
```

产物位于 `android/app/build/outputs/apk/debug/app-debug.apk`。`android/local.properties` 为本地 SDK 路径配置，不提交到仓库。

## 下载与更新

- GitHub Releases 页面获取最新安装包
- 已安装 1.3.4 及以上版本时，可直接在 App 的「设置 → 检查软件更新」中更新
- 旧版更新下载可能受 GitHub 海外线路影响，建议手动覆盖安装一次 1.3.4 或更新版本（数据保留）

## 版本记录

### 1.3.5
- 修复：设置数据异常不再影响已保存行程，增加行程数据结构校验
- 新增：导入行程备份（选择 `.json` 文件或粘贴内容，支持合并/覆盖）
- 修复：打开 App 时不再补弹昨天及更早的过期行程提醒；编辑每日重复行程保留历史提醒记录
- 优化：今天 / 全部 / 已完成所有视图均可搜索；搜索同时匹配行程类型
- 优化：添加/编辑表单新增 今天 / 明天 / 后天 快捷日期选择
- 新增：提前 5 分钟、提前 2 小时提醒选项
- Android 新增 WebView 文件选择回调，支持在 App 内选择备份文件

### 1.3.4
- 更新检测与 APK 下载改为国内镜像 + 官方多线路并发竞速
- 下载同步校验 SHA-256，防止镜像返回异常内容
- 前台下载完成直接拉起系统安装器；后台下载完成发送安装通知

### 1.3.3
- 修复提醒接收器、通知权限引导、跨线程 UI 异常、WebView 确认弹窗等问题