# SillyTavernApp · 安卓专属客户端

一款专为 **SillyTavern** 移动端体验优化的轻量原生安卓客户端（Kotlin + AndroidX WebView，APK 体积仅约 0.66 MB）。

## 核心特性

- **后台防断连保活**：
  - 内置 Android 前台服务（Foreground Service）与 CPU / Wi-Fi 唤醒锁，切后台回消息或短时息屏时保持流式回复不断连；
  - 通知栏常驻展示当前节点，支持一键「切换地址 / 设置」与「停止保活」；
  - 控制面板内置一键跳转手机「电池优化白名单」设置。
- **多服务器地址管理**：
  - 屏幕边缘提供可自由拖动吸边的半透明悬浮控制按钮（也可隐藏，随时从通知栏唤出）；
  - 支持保存、编辑、删除与一键切换多个 SillyTavern 服务器地址（公网域名 / 备用端口 / 内网地址）。
- **针对 SillyTavern 深度优化**：
  - **完整上传/导出支持**：支持多选上传 `.png` / `.webp` / `.json` / `.jsonl` / `.charx` 等角色卡与预设；内置 JS 桥接修复 `blob:` / `data:` 导出，自动保存至手机 `Download/SillyTavern/` 目录；
  - **沉浸全屏与输入法避让**：Edge-to-Edge 暗色状态栏，通过 `WindowInsets` 实时避让挖孔屏与软键盘，绝不遮挡底部输入框；
  - **防误触与防息屏**：前台屏幕常亮、横竖屏不重载页面、返回键优先网页后退或双击退出、Cookie 登录态持久化、支持 TTS 自动播放与麦克风权限（STT）。

## 使用方法

1. 从 [Releases](https://github.com/qqq1942/SillyTavernApp/releases) 下载最新 APK 并安装到 Android 7.0+ 手机。
2. 首次打开后点击屏幕右侧边缘半透明小齿轮（或在报错页点击「选择 / 更改服务器地址」），添加你的 SillyTavern 服务器地址并切换即可。
3. 推荐在控制面板中点击「一键加入手机电池优化白名单」，并在系统多任务界面给 App 上锁以获得最佳后台稳定性。

## 本地编译

### 环境要求
- JDK 17 或 JDK 21
- Android SDK（`compileSdk 35` / `build-tools 35.0.0`）
- Gradle 8.9+

### 构建命令
```bash
# 编译通用版本
gradle assembleRelease

# 可选：构建时自定义默认预置服务器地址
gradle assembleRelease -PST_DEFAULT_URL="https://your-sillytavern-host:8443/"
```

如需正式签名，将签名证书放置于 `keystore/sillytavern-release.jks`，并通过环境变量或 Gradle 属性传入 `RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`（签名证书已被 `.gitignore` 严格忽略，请勿提交到仓库）。
