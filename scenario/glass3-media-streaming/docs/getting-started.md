# 5 分钟上手

本页面面向第一次拿到项目的使用者。目标是先让“一台 Glass3 向一个 PC 浏览器发送音视频”跑通，再决定是否二次集成。

如果只想验证原始视频/音频，准备 Java、Android SDK 和 ADB 后，执行第 5、6、8 节即可；无需安装或启动 PC 接收服务。接入自己的应用见 [原始媒体采集接入](media-capture-integration.md)。

下文用 `<PROJECT_ROOT>` 表示项目根目录，用 `<PC-IP>` 表示 PC 在当前局域网中的地址。尖括号内容必须替换成真实值。

## 1. 检查环境

工作目录：任意目录。

```bash
node --version
java -version
adb devices
```

预期结果：Node.js 不低于 18，Java 为 17，`adb devices` 下出现眼镜序列号且状态为 `device`。

如果失败：先执行 `adb get-state` 判断连接状态；若为 `unauthorized`，在眼镜上确认调试授权。Java 或 Node.js 版本不符时先切换版本再继续。

## 2. 安装 PC 接收端依赖

工作目录：`<PROJECT_ROOT>/web-stream-receiver`。

```bash
cd <PROJECT_ROOT>/web-stream-receiver
npm install
```

预期结果：依赖安装完成，没有 error 级错误。

如果失败：执行 `npm config get registry` 检查仓库地址，再执行 `npm cache verify` 检查缓存，然后重试。

## 3. 启动 PC 接收端

工作目录：`<PROJECT_ROOT>`。

```bash
cd <PROJECT_ROOT>
./scripts/start-web-stream-receiver.sh
```

预期结果：终端显示浏览器地址和信令地址，服务持续运行。

如果失败：在项目根目录执行 `npm --prefix web-stream-receiver start` 查看原始错误；端口占用时关闭占用 TCP 8080 的程序后重试。

## 4. 找到 PC 地址并打开页面

macOS 可执行：

```bash
ipconfig getifaddr en0
```

Linux 可执行：

```bash
hostname -I
```

在 PC 浏览器打开 `http://<PC-IP>:8080/`，再检查 `http://<PC-IP>:8080/health`。健康检查预期返回状态为 ok 的 JSON。接收页上的二维码使用当前页面的主机和端口。用 `localhost` 或 `127.0.0.1` 打开时，页面会提示改用局域网地址。

如果失败：执行 `curl http://<PC-IP>:8080/health`。本机可访问但眼镜不可访问时，检查 PC 防火墙、Wi-Fi 客户端隔离、访客网络和 VPN 路由。

## 5. 构建眼镜应用

工作目录：`<PROJECT_ROOT>`。

```bash
./android/gradlew -p android :glass-stream-sender:assembleDebug
```

预期产物：`<PROJECT_ROOT>/android/glass-stream-sender/build/outputs/apk/debug/glass-stream-sender-debug.apk`。

如果失败：执行 `./android/gradlew -p android projects`，确认 Android SDK、JDK 17、依赖仓库和 `glass-stream-sender` 模块均可用。

## 6. 安装到眼镜

工作目录：`<PROJECT_ROOT>`。

```bash
adb install -r android/glass-stream-sender/build/outputs/apk/debug/glass-stream-sender-debug.apk
```

预期结果：终端显示 `Success`。

如果失败：先执行 `adb get-state`；安装策略拒绝时联系设备管理员开放安装权限，版本签名冲突时先确认旧应用数据是否可以清除。

## 7. 开始浏览器推流

1. 在 PC 页面点击「开始接收」。
2. 眼镜打开 Glass3 音视频传输应用，进入「音视频传输」，选择「扫一扫」。首次扫码时请允许相机权限。
3. 将网页上的连接二维码对准取景框。识别后眼镜显示接收端地址。默认发送音视频，可通过「发送模式」切换为仅视频或仅音频。
4. 如需在浏览器同时看到眼镜屏幕页面，先选择「音视频」或「仅视频」，再单击「AR 叠加」切换为「开」。该开关默认关闭。确认后选择「开始传输」。首次发送音频时请允许麦克风权限。传输时可以查看「传输详情」，也可以停止传输后切换叠加状态。
5. 浏览器收到音频轨道后点击「开启声音」。浏览器的自动播放策略要求这个人工操作。

镜腿滑动切换焦点，单击当前控件。设备离线语音可用时，也可以说「扫一扫」「取消扫码」「开始传输」「停止传输」。眼镜会记住最近一次成功连接的地址，可直接开始；换电脑或 IP 时选择「重新扫码」。

开始传输后，可以返回系统桌面或切到其他页面。重新进入「音视频传输」可查看当前会话或停止传输。移除 Demo 任务、强制停止应用，或接收端断开后 30 秒仍未重新连接，都会结束会话。需要使用 Demo 的「原始媒体采集」时，先停止当前传输。

默认模式下浏览器会收到眼镜画面和声音，统计区域会持续更新分辨率、帧率、码率、丢包和延迟。

扫码失败时，请确认浏览器使用电脑的局域网 IP 打开，并对准该页面的连接二维码。若取景失败，先退出其他正在使用相机的应用。连接失败时检查两端网络是否可互访、浏览器是否已开始接收，再查阅 [错误对照表](troubleshooting.md)。

## 8. 只验证原始媒体采集

眼镜应用进入“原始媒体采集”页面后点击开始。该页面不需要 PC 服务，也不使用 WebRTC。

滑动镜腿切换绿框，单击勾选或执行当前操作。焦点停在暂不可用的按钮时，状态区会说明何时可以操作。

只想录音时，直接选择「开始录音」。首次使用请授权麦克风。看到「PCM 录音中」后即可录音，选择「停止录音」会保存 WAV 并关闭这次录音开启的麦克风，保存后可直接播放。「播放录音」会进入回放页，显示播放进度和总时长。单击「停止播放」或用镜腿返回可结束回放。播完后选择「返回采集」。已在采集 PCM 时开始录音会复用当前音频，停止录音后可继续采集。

保存 JPEG 或 WAV 后，操作区下方会显示保存位置。单击「保存路径」看完整路径，单击「采集详情」看 NV21 和 PCM 的实时统计。在这两个页面都可以前后滑动翻看，单击返回采集页。

如果失败：先退出扫码、录像及其他相机应用，重新进入；再按 `SDK_NOT_READY`、`CAMERA_IN_USE`、`VIDEO_FRAME_TIMEOUT` 或音频类错误进行排查。

## 正常运行的判断标准

- 原始媒体采集能持续获得真实 NV21 和 PCM，不是模拟数据。
- 浏览器画面持续更新，开启声音后有连续音频。
- 退到系统桌面后，浏览器仍能接收音视频。停止传输后，相机、麦克风、WebSocket 和 WebRTC 均被释放。
- 再次开始仍能恢复，不需要重启眼镜。
