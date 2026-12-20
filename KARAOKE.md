# Luma NAS AI 伴奏

没有 NAS 时直接在播放页选择「伴奏 → 本机实时」。此模式不需要安装服务，也不会发送任务。下列步骤只适用于要在可信 SMB 音乐共享中生成 AI 伴奏的用户。

## 安装服务

1. 在存有音乐的电脑安装 Python 3.11 和 FFmpeg，确保运行服务的用户能从 PATH 调用 ffmpeg。
2. 在共享目录外保存同版本的 `karaoke.py`。建立 Python 虚拟环境，安装 `openvino==2025.4.0 numpy==2.2.6 scipy==1.15.3 psutil==7.0.0`。可用命令如下。

```powershell
python -m venv venv
.\venv\Scripts\python.exe -m pip install openvino==2025.4.0 numpy==2.2.6 scipy==1.15.3 psutil==7.0.0
```

3. 从 [Intel 的 HTDemucs v4 模型目录](https://huggingface.co/Intel/demucs-openvino/tree/main/htdemucs_v4) 下载 `htdemucs_fwd.xml` 和 `htdemucs_fwd.bin`，存入共享目录外单独的 models 目录。程序首次使用时检查两个文件的 SHA-256。Android 安装包不包含模型或 Python。
4. 将下面的占位符替换为音乐共享内的本机音乐目录。每个目录只启动一个实例。默认优先 OpenVINO GPU，可指定 `--device CPU`。处理测试任务时可用 `--once`。Linux 使用虚拟环境的 bin/python。

```powershell
.\venv\Scripts\python.exe -I -X utf8 karaoke.py "<音乐目录>" --model ".\models"
```

5. 在 Luma 中从同一共享播放一首立体声单曲，选「伴奏 → NAS AI」，确认提交。等待时可继续听原曲。生成后沿用当前进度，切换文件可能短暂停顿。按「等待中」可取消本机等待，服务器仍将完成当前任务。切歌后不会自动切回旧曲。

## 权限、缓存与停止

- 只用于可信家庭共享。服务与共享用户应有相同的音乐读取范围。不要以管理员身份运行，也不要允许不受信任的用户提交任务、修改模型、脚本或输出文件。
- 服务在所选文件夹下建立 `.luma-karaoke`。播放器只在明确选择 NAS AI 并确认后访问任务区。未命中缓存时，播放器需要在 requests 子目录创建并重命名任务文件。原音乐文件只需读取权限，已有伴奏可直接读取。任务内容为相对路径，能读取该目录的用户可看到待处理歌名。任务完成后删除，失败只留空的 .failed 文件。
- 缓存按相对路径、文件大小和首尾片段区分。更换同大小、首尾相同的音轨时需手动清理旧缓存。audio 目录保存 44.1 kHz 双声道 24 bit FLAC，使用空间随点歌增加。停止相关播放后可单独删除生成的 FLAC，之后再点会重新生成。缓存不会被当成普通歌曲扫描。
- 每次只处理一首，模型空闲约 3 分钟后释放。请预留临时盘及缓存盘空间。AI 模型依据 [Intel 的 Demucs 说明](https://huggingface.co/Intel/demucs-openvino) 使用双声道输入，伴奏可能有残余人声、混响或音色变化。
- 新任务要求本机可用 FFmpeg、模型和运行中的服务。没有服务时仍可播放已有缓存。服务未响应时客户端最多等待 15 分钟。仅限不超过 15 分钟的 SMB 立体声单文件歌曲。CUE 分轨、本地与在线音源可选本机实时模式。原生多声道、单声道、USB 位完美及 DoP 保留原始输出。
- 前台运行时用 Ctrl+C 退出。可使用 Windows 当前用户的启动文件夹建立指向虚拟环境 pythonw.exe 的快捷方式，参数中的脚本、音乐目录、模型目录均使用绝对路径。删除该快捷方式即可取消登录启动。服务不需要开放 HTTP 端口。
