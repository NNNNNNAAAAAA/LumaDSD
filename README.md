# LumaDSD

用 Android TV 遥控器或手机浏览 SMB 音乐库。按文件夹播放，实时显示源文件和应用提交给 Android 的 PCM 格式。

## 安装

在 [GitHub Releases](https://github.com/NNNNNNAAAAAA/LumaDSD/releases/latest) 下载对应的 APK。最低系统为 Android 8.0。

| 设备 | 文件名标识 | Android ABI |
| --- | --- | --- |
| 电视或盒子，32 位系统 | tv32 | armeabi-v7a |
| 电视或盒子，64 位系统 | tv64 | arm64-v8a |
| 手机，64 位系统 | mobile64 | arm64-v8a |

电视请按系统支持的 ABI 选择。即使处理器支持 64 位，系统也可能只运行 32 位应用。可用 `adb shell getprop ro.product.cpu.abilist` 查看。两个电视版本使用同一包名，手机版可以独立安装。

## 使用

- **网络音乐**　打开「音乐源」或「连接 SMB」，只填 IP 或主机名即可选择共享，再逐层进入音乐目录。支持 SMB 2/3，可指定端口。需要认证时填写账号和密码，建议使用只读账号。若服务器不允许列出共享，或要访问隐藏共享，请直接填 `主机名/共享名/目录`。
- **手机**　也可以通过系统文件选择器授权本地音乐文件夹。点击一首歌进入播放页，返回列表后可在底部控制播放。支持后台播放和系统媒体控制。退出应用或系统终止进程会停止播放。
- **电视**　方向键选曲，确认键播放或暂停，返回键回上一级，菜单键配置共享。进度条获得焦点后可左右定位。应用专属本地目录为 `Android/data/net.lumadsd.tv/files/Music`。
- **更新**　启动时每天最多自动查询一次最新正式版。可在「更新」内关闭或手动检查。仅选择当前安装包对应的渠道，确认后下载。通过大小、GitHub SHA-256、包名、版本号和签名校验后交给系统安装，可能需要允许此应用安装未知来源的 APK。自行构建且签名不同的版本不能直接覆盖。

## 格式与限制

支持 DSF、DFF、DST、FLAC、TAK、APE、ALAC 和 WAV 等文件。使用 FFmpeg 解码，Android AudioTrack 输出 PCM。DSD 优先转换为 176.4 kHz 浮点 PCM。保留常见多声道布局，最终 HDMI 格式取决于系统混音和接收端。应用显示值不保证与功放输入一致。

当前不提供原生 DSD 直通、USB 独占、整轨 CUE 分轨、SACD ISO 和无缝换曲。部分压缩文件定位较慢。手机本地目录需要文件提供方支持随机读取。

## 隐私

不包含预置服务器、账号、曲库、分析 SDK 或遥测。共享路径、用户名和上次目录保存于设备内，密码通过 Android Keystore 加密。应用不向 GitHub 上传曲目或 SMB 登录信息。检查更新会向 GitHub 请求公开发布信息，下载时访问其文件分发服务，网络服务会看到正常的连接信息。可关闭自动检查。清除应用数据会移除保存的连接。

## 构建

Windows、PowerShell 7、Python 3、JDK 21、Android SDK Platform 36、Build Tools 36.0.0 和 NDK 30.0.16248370。先设置 JAVA_HOME、ANDROID_HOME，并将 Python 放入 PATH。

```powershell
.\build.ps1 -Dependencies
.\build.ps1 -Variants tv32,tv64,mobile64
.\build.ps1 -Emulator -Variants mobile64
```

首次构建从 Maven Central 获取 deps.txt 指定的依赖并验证 SHA-256。默认使用本地开发签名。要发布，设置 LUMA_KEYSTORE 和 LUMA_STORE_PASS 环境变量，使用仅包含一个签名别名且密钥密码与库密码一致的本机密钥库。运行 `.\build.ps1 -Release` 和 `python qa/check_release.py`。确认版本和公开文件后，将三个正式 APK 及 SHA256SUMS.txt 附到同版本的 GitHub 正式 Release，标签格式为 `v主版本.次版本.修订号`。每次升级须同时增加 AndroidManifest.xml 中的 versionCode 和 versionName。

原始代码采用 [MIT](LICENSE) 许可。第三方库的源码与许可见 [THIRD_PARTY.md](THIRD_PARTY.md)。
