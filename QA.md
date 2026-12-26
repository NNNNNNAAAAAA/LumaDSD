# 播放回归测试

## 歌曲菜单和手动搜词

使用下方的独立电视与手机测试包，在静音模拟器上分别运行。测试使用模拟平台响应、本地索引和示例歌单，不需要联网或播放音乐。

~~~powershell
adb -s emulator-5554 shell am instrument -w -r -e detail 1 net.lumadsd.keys/net.lumadsd.tv.TvKeys
adb -s emulator-5554 shell am instrument -w -r -e detail 1 net.lumadsd.touch/net.lumadsd.tv.TvKeys
~~~

检查 QQ 曲目编号、查询词编码、服务异常和空结果的区分、建议曲目的身份校验，以及四个平台的专辑和歌手信息。界面测试从歌曲、队列及在线列表查看专辑，选择合唱歌手，逐级返回并核对原有搜索、队列和存储。连续打开普通曲目与 CUE 分轨的手动搜词框，核对可编辑的当前歌名和光标位置。


## SMB 目录分组

在静音 x86_64 模拟器上先执行 `.\build.ps1 -Variants tv64,mobile64 -Emulator`。以下两个独立测试包不申请网络权限，使用保留的示例地址和本地测试目录。

```powershell
python qa/build_check.py focus
python qa/build_check.py touch-emu
adb -s emulator-5554 install -r local/check-focus.apk
adb -s emulator-5554 install -r local/check-touch-emu.apk
adb -s emulator-5554 shell am instrument -w -r -e smb 1 net.lumadsd.keys/net.lumadsd.tv.TvKeys
adb -s emulator-5554 shell am instrument -w -r -e smb 1 net.lumadsd.touch/net.lumadsd.tv.TvKeys
```

两项均需输出 `SMB folders OK` 和 `PASS`。覆盖顶部按主机合并、管理菜单逐条直达、同主机不同端口和账号、跨库快捷目录、不同 IP、队列保留、目录回退、重新打开和只剩一个目录时直达。

## AI 智能跟唱

- `python qa/test_core.py` 对比合成信号中非等间隔的起音与原模拟时间，检查慢歌、间奏、静音、临时结果撤销、文字边界及多种 PCM 格式。该样本不能代表真实歌曲的准确度。
- `python qa/test_online.py` 验证 AI 与原有时间轴的摘要隔离，检查并发写入后重新读取并使用 ETag 合并。
- 导航包 `-e feed 1` 使用独立的合成 PCM，验证选择实验模式、音频游标不变、缓存回读、真实逐字优先、整曲命中后停止采样和退出后解绑。没有音频输出。
- 核心测试还将合成强起音移到每个预览周期的五个不同位置，检查提前更新时机、原词与估算交替、无结束标记、密集换行、快词、修正与回退。合成起音测试仅测分析器收到特征帧后的响应。
- 电视和手机导航包使用 `-e sing 1`。通过合成音频保存并重读时间轴，停用播放器的周期刷新，用可控的静音时钟验证前奏切入和逐字刷新，再检查暂停、隐藏、按设备恢复默认值、正负微调、单曲偏移优先、真实逐字及缓存内容。设备端听感还受音频输出和显示链路影响。
- 如需重训，安装 CPU 版 PyTorch 和 NumPy 后执行 `python qa/train_onsets.py`，重新运行上述检查。训练仅使用脚本生成的波形。

## 跟唱时间轴

1. 运行 `python qa/test_online.py` 验证无歌词正文的序列化、跨设备匹配、不同录音和损坏文件拒绝、逐字行保护、请求范围、并发创建冲突和大小限制。测试用拦截器代替 WebDAV 服务器。
2. 在隔离模拟器运行导航包的 `-e feed 1` 测试，检查同步默认关闭、设置弹窗和本机逐字缓存回读。
3. 实际服务器验收时，两个设备分别配置同一个私有目录。首台播放增强 LRC，另一台用相同曲目、分句、行时间戳和正文的普通 LRC。确认只生成一个文件，第二台从后续句开始高亮。断开后离线重播确认仍可复用。不要在测试输出中记录授权信息。

## 电视切到后台

在关闭音频输出的 x86_64 模拟器上执行以下检查。测试包只使用生成的静音 WAV，和电视导航测试共用独立包名。将设备参数替换为模拟器的实际编号。

```powershell
.\build.ps1 -Variants tv64 -Emulator
python qa/build_check.py focus
adb -s emulator-5554 install -r local/check-focus.apk
adb -s emulator-5554 shell am instrument -w -r -e focus 1 net.lumadsd.keys/net.lumadsd.tv.TvKeys
```

播放中回桌面和暂停后回桌面都应释放 AudioTrack、取消下一曲预读、保留队列与断点。回到前台或重新取得焦点时应保持暂停，手动播放后才恢复。测试另行模拟焦点丢失。真机复测时，在后台用 `adb shell dumpsys audio` 确认当前焦点栈中无 Luma，再用其他应用验证实际出声。历史日志中的焦点申请记录不表示仍持有焦点。

## 在线选曲优先曲库

沿用上方独立测试包和静音模拟器。运行 `adb -s emulator-5554 shell am instrument -w -r -e routes 1 net.lumadsd.keys/net.lumadsd.tv.TvKeys`，应看到 Routes OK 和 PASS。使用合成的静音 WAV 验证 CUE 时间、原队列标识、拖动、禁用曲库优先、拒绝现场版和时长不符时回退。运行 `python qa/test_core.py` 和 `python qa/test_online.py` 检查平台冷却、录音筛选和地址失效续播。

## 单曲普通音质重试

用上面的电视测试包或手机模拟器的 `touch-emu` 测试包运行对应命令。测试只在独立测试包内重建示例音源与队列，脚本模拟找不到版本的响应，不访问网络。

```powershell
adb -s emulator-5554 shell am instrument -w -e quality 1 net.lumadsd.keys/net.lumadsd.tv.TvKeys
adb -s emulator-5554 shell am instrument -w -e quality 1 net.lumadsd.touch/net.lumadsd.tv.TvKeys
```

应看到 `Standard quality OK` 和 `PASS`。覆盖自动、手选无损及高解析，验证主动点选、电视焦点、普通版报错、原音质重试、同源切歌、缺少普通档、离线和源更新后旧按钮失效。

## 音源订阅

在上述模拟器安装独立测试包后运行以下命令。测试会重置测试包的音源数据，使用模拟下载响应和示例脚本，无需真实共享链接。

```powershell
adb -s emulator-5554 shell am instrument -w -r -e feed 1 net.lumadsd.keys/net.lumadsd.tv.TvKeys
```

应看到 Subscriptions OK 和 PASS。检查首次确认、加密存储、同内容绑定、到期检测、推迟和确认更新、保留别名与音质、跳过旧版本、无效脚本保护、停用与取消订阅。

## 其他播放检查

电视导航和手机触控测试均覆盖设备默认值。测试包含电视夜间模式、Leanback、手机触摸屏、无设备特征时的安装包回退、旧版固定采样率开关、显式关闭项和手动更新渠道。恢复播放默认值后应保留曲库及歌词偏好，并保持 USB 与 DoP 不受电视 PCM 设置影响。

在 ARM64 或兼容 ARM64 的模拟器上，先构建 tv64 开发版再执行 `python qa/build_check.py keys`。此测试包不申请网络权限。安装后运行 `adb shell am instrument -w -r net.lumadsd.keys/net.lumadsd.tv.TvKeys`。应依次看到 Servers OK、Sources OK、PASS。测试使用模拟响应检查两种私人服务器的登录、搜索、歌单、原文件请求、配置加密和地址约束，另覆盖受限网络回调、脚本超时恢复、歌单解析、两类脚本的曲目解析和电视导航。网络实播另用无声模拟器，选择有权使用的音频，检查拒绝域名、重新授权、定位、断点和停用音源。

所有音源均可在本地生成。测试程序只访问测试包私有目录和回环地址的只读测试共享。请使用空闲的测试设备。不要在个人音乐库上做断线试验。

**静音音轨也会切换硬件输出格式。** 常规测试请优先使用关闭声音的模拟器。切换高采样率多声道 HDMI 前，先降低接收端音量。完成后还要用普通立体声内容验证能否恢复出声。遇到全系统无声时暂停测试，检查功放输入信号和静音状态，避免连续调高音量。

电视和手机测试检查智能跟唱默认值及旧版三种偏好。电视导航测试还检查逐字歌词在起点、半词、词尾和回退后的实际着色像素，三点依次亮起、关闭和开唱时消失，普通歌词的模拟着色、精准同步回退、纯文本和长列表定位。核心测试覆盖前奏、间奏、拖音、时间偏移与倒计时边界。

固定 5.1 可在已确认支持 HDMI 六声道的空闲设备上使用 `adb shell am instrument -w -r -e mode hdmiswitch net.lumadsd.check/net.lumadsd.tv.DeviceCheck` 检查。测试依次合成 96 kHz 和 44.1 kHz 六声道、192 kHz 立体声、48 kHz 单声道及六声道，要求共用同一条 48 kHz PCM16 六声道音轨。静音前的声道标识应依次为 `123456`、`123456`、`120000`、`001000`、`123456`。

同一测试还检查增强开启时的同相、反相、仅左、仅右输入，关闭后分别复测左右和 44.1 kHz 立体声，核对每个声道的峰值和前后两次原生 5.1 的 PCM 校验值。使用独立电视导航测试包，在空闲模拟器前台运行 `adb shell am instrument -w -r -e mix 1 net.lumadsd.keys/net.lumadsd.tv.TvKeys`，检查环绕调节预览、返回撤销、重置、保存和关闭。

## 准备

按 [README](README.md) 配置 JDK、Android SDK 和 Python。使用 Windows PowerShell 7，先构建对应架构的开发包，得到调试签名、第三方依赖和原生库。每次修改原生代码后重新构建。

```powershell
.\build.ps1 -Variants tv32,tv64,mobile64
python qa/test_core.py
python qa/test_stream.py
python qa/build_check.py mobile64
```

可将最后一行中的 `mobile64` 换为 `tv32` 或 `tv64`。测试包的包名是 `net.lumadsd.check`，不会覆盖播放器。它复用播放器的解码、预读、路由和分轨代码，用简化的宿主替代界面。测试包先把自己的 AudioTrack 音量设为零，写入时再用全零缓冲区替代解码数据，单独统计原始数据的帧数和校验值。不改变系统音量，不请求音频焦点。真机听感、功放输入和手机锁屏控制需要另外验证。

```powershell
$device = Read-Host "输入 adb devices 中的测试设备标识"
adb -s $device install -r local/check-mobile64.apk
$runner = 'net.lumadsd.check/net.lumadsd.tv.DeviceCheck'
adb -s $device shell am instrument -w -r -e mode stress $runner
adb -s $device shell am instrument -w -r -e mode library $runner
adb -s $device shell am instrument -w -r -e mode localdsf $runner
```

## 无需 SMB 的检查

| mode | 内容 |
| --- | --- |
| stress | 60 次前后定位，含 10 次暂停定位，接着切歌 50 次。以帧位置生成双声道标记，比对每次写入的首尾样本，同时统计欠载和文件描述符。 |
| library | 两个库各 10,000 条记录，核对中日文和拉丁字母检索、同路径标签偏好、收藏、移除单库、队列持久化。只在独立测试包中操作合成数据库。 |
| local | 播放一首本地 180 秒静音 WAV。加 `-e loops 40` 可累计播放两小时，每轮重建解码器。 |
| localdsf | 本地 24 秒 DSD64 六声道。加 `-e jump 13` 在第 4 秒发起定位。 |
| profiles | HDMI 专项，逐种提交全零六声道 PCM。看到 MEASURE 时在另一终端执行 `adb -s $device shell dumpsys media.audio_flinger`，以测试包进程号定位活动音轨并检查所属输出线程的采样率、格式和声道掩码。 |

`-e hdmi 1` 选择优先 HDMI。默认使用系统自动路由。模拟器的声道标记、应用输出和 Android 输出线程分别描述不同环节。接收端还可能继续处理音频。

定位压力测试支持自定义次数。例如在 `stress` 后加 `-e seeks 300 -e switches 0 -e trace 1`，只做 300 次定位，记录出现欠载时前后的暂停、清空、写入或恢复动作。加跟踪会增加少量开销，完成诊断后请用默认参数再测一轮。

给 `localdsf`、`dsf`、`dff` 或 `flac` 加 `-e pcm48 1` 可检查电视兼容输出。测试核对应用音轨的采样率、位深与声道数，六声道仍应为 `markers=123456`。去掉参数后自动恢复到默认测试配置。

## 电视遥控器

先构建 `tv64` 开发包，再在 Android 15 模拟器上运行独立测试。它使用应用内虚拟显示和 6,400 首虚构曲目，不需要网络、菜单键或音频设备。它检查左右分区、顶部菜单、分类、搜索、专辑、歌词、队列，以及首尾与中间位置的选中行和滚动偏移。测试直接调用返回处理方法，另需在前台用实际遥控器或 ADB 验证系统按键分发。

```powershell
python qa/build_check.py keys
adb -s $device install -r local/check-keys.apk
adb -s $device shell am instrument -w -r net.lumadsd.keys/net.lumadsd.tv.TvKeys
adb -s $device uninstall net.lumadsd.keys
```

## 手机收藏与触控

在空闲模拟器上先构建 mobile64，再执行 `python qa/build_check.py touch`。安装 `local/check-touch.apk`，执行 `adb -s $device shell am instrument -w -r net.lumadsd.touch/net.lumadsd.tv.TvKeys`。测试包只操作本包的虚构数据，不申请联网权限。它在前台点击在线曲目、合唱者、收藏列表、本地曲目和设置，检查未播放曲目的来源记录，以及取消歌曲收藏后艺术家仍然保留。应看到 Touch favorites OK 和 PASS。

手机测试打包需可调用 ffmpeg。在关闭音频的空闲模拟器上可给上述测试附加参数 `-e retry 1`，放在测试类名之前。测试会请求音频焦点，使用合成的 12 秒静音 WAV 和 FLAC。先验证停用源保留断点，再让文件暂时缺失，恢复后点「重试」，检查同步歌词、偏移、实时伴奏开关、拒绝向 NAS 提交本地曲目、暂停时切换伴奏文件和恢复原唱、清除故障记录。

## 跨版本数据

保留待测签名包和前几版的三个 APK，先构建当前版本的 `tv64` 及调试依赖。使用没有安装过 `net.lumadsd.upcheck` 的 Android 15 模拟器。以下命令会检查包签名，用单独的测试包按顺序加载每版原始 DEX，核对合成的多库、加密标记、目录位置、队列、歌曲与艺术家收藏、歌单、CUE 断点、歌词偏好和更新文件选择，最后卸载测试包。测试候选版时，用候选版的实际签名包和模拟的下一正式版更新信息验证升级判断。

```powershell
python qa/check_upgrade.py --device $device --previous 0.7.2 0.9.1 0.9.2
```

旧版本号按从小到大排列，只填现有旧包。测试与播放器数据隔离，不运行原生解码器。正式包的系统覆盖安装需要单独验证。

## 只读 SMB 共享

需要 PATH 中的 FFmpeg、ffprobe。先执行 `python qa/fixtures.py`，在空的 `local/fixtures` 中生成测试文件并完整解码校验。已有文件时用 `python qa/fixtures.py --check` 重新检查。请勿在真实播放设备上播放这些测试信号。

将该目录作为临时只读来宾共享 `Fixture`，仅绑定开发机回环地址的 TCP 14458 端口。确保设备端同一端口空闲。下列命令在建立转发后运行检查，结束时移除本次转发。

```powershell
adb -s $device reverse --no-rebind tcp:14458 tcp:14458
if ($LASTEXITCODE) { throw '端口转发失败' }
try {
    foreach ($case in 'dsf','dff','flac','continuous','cue','tak','stall','timeout','stressnet') {
        adb -s $device shell am instrument -w -r -e mode $case $runner
    }
    # 可选，仅限 Android 15 模拟器
    python qa/check_tail.py --device $device
} finally {
    adb -s $device reverse --remove tcp:14458
}
```

- DSF 与 DFF 含相同的六路信号，各声道分别为 100 至 600 Hz。检查 `markers=123456`、时长和帧数。音量和数据替换只在校验输出阶段生效。
- `stressnet` 通过共享读取两首位置标记 WAV，重复本地 `stress` 的定位、暂停和切歌检查。
- `check_tail.py` 从曲尾前几秒或几十毫秒处开始播放，比较测试包提交的总帧数和 Android 15 模拟器 AudioFlinger 释放音轨时的服务端读帧数。检查未读、欠载和丢弃帧是否为零。此项检查依赖该系统日志的字段顺序，无法验证功放实际收到的数据。
- 连续播放测试需要在生成数据时使用 `python qa/fixtures.py --endurance`，额外生成约 1.29 GB、122 分钟的单首静音 WAV。`--check --endurance` 可检查已有文件。转发端口后执行 `adb -s $device shell am instrument -w -r -e mode endurance $runner`。首次运行可用 `-e stop 20` 做短检查。只有完整播放才会核对全程帧数和最终进度。长测发现其他活动音轨时会退出。
- 在同一台设备、相同 PCM 输出格式下比较 `continuous` 和 `flac`。前者按三个相邻 CUE 分轨播放，后者播放原整轨。两者完整解码的帧数和 PCM 校验值应相同。`cue` 单独播放第二轨，支持 `-e resume 17200` 测试断点。
- `stall` 在预读第三块时延迟 11 秒，验证缓存耗尽后主动暂停再恢复。`timeout` 在相同位置重复注入超时，检查故障提示、断点和隐私。两者只影响测试进程。
- 要验证实际断连，在缓冲充足时仅将隔离的测试服务停用 5 或 10 秒，再恢复。检查 `recover`、`wait`、`under`、完整帧数和校验值。经 ADB 转发的吞吐量不能代表实际局域网带宽。
- 结果以测试流的 `PASS` 或 `FAIL` 为准。结束后停止临时共享，可用 `adb -s $device uninstall net.lumadsd.check` 卸载测试包及其合成数据。
