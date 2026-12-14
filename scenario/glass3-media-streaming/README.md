# Glass3 音视频采集与浏览器传输方案

中文 | [English](README.en.md)

本项目把 Glass3 的摄像头 NV21 原始帧和麦克风 PCM 原始帧交付给 Android 应用，也可以通过 WebRTC 单向传输到 PC 浏览器。客户可以直接运行完整方案，也可以在现有源码工程中复用采集与推流组件。

## 按你的目标选择入口

| 目标 | 使用方式 | 从哪里开始 |
| --- | --- | --- |
| 我想直接运行体验 | 在 PC 打开接收页并开始接收，眼镜「扫一扫」扫描连接二维码，确认后即可传输 | [上手运行](docs/getting-started.md) |
| 我只想获取原始音视频流 | 调用 `GlassMediaCapture` 获取 NV21 视频帧和 PCM 音频帧，交给自己的算法、编码器或传输链路 | [原始媒体采集接入](docs/media-capture-integration.md) |
| 我想把完整推流接入自己的 App | 调用 `GlassMediaStreamer`，复用采集、信令和 WebRTC 传输流程，将音视频发送到浏览器 | [完整推流接入](docs/webrtc-streaming.md) |

后两种目标分别对应两个独立的代码入口；只取流不需要启动 PC 服务。接入自己的 Android 工程时，先按 [源码组件接入](docs/source-integration.md) 复制并注册组件，再复制对应的 Kotlin 或 Java 页面。

## 扫码连接

1. PC 浏览器用局域网 IP 打开接收页，点击「开始接收」。
2. 眼镜进入「音视频传输」，选择「扫一扫」，对准网页二维码。
3. 眼镜显示接收端地址后，确认发送模式并选择「开始传输」。网页收到音频后可点击「开启声音」。

在「音视频」或「仅视频」模式下，开始传输前可将「AR 叠加」切换为「开」。浏览器会在摄像头画面上同时显示眼镜屏幕内容。开关默认关闭，切换时先停止传输，再重新开始。

在眼镜端开始传输后，可以返回系统桌面或打开其他页面。再次进入「音视频传输」可查看当前会话或选择「停止传输」，也可以用系统传输通知停止。移除 Demo 任务或强制停止应用会结束会话。浏览器断开后，眼镜最多等待 30 秒供接收端重新连接。

眼镜端按 [Glass 3 × Rvis 设计规范](https://rvis-design.rokid.com/) 把关键状态和主要操作放在中央。用镜腿滑动切换焦点、单击确认。设备的离线语音指令可用时，也可说「扫一扫」「开始传输」或「停止传输」。下次打开可复用最近一次成功传输的地址，需要更换电脑时选择「重新扫码」。

## 数据链路

```text
Glass3 CameraShare NV21 ─┐
                         ├─ Glass3 采集组件 ─ WebRTC 传输组件 ─ PC 浏览器
Glass3 SDK PCM ──────────┘                       │
                                      Node.js 仅交换信令
```

- 视频来自 Glass3 CameraShare，默认请求 1280 × 720、15 FPS、NV21；实际采集尺寸以帧回调为准。
- 音频来自 Glass3 SDK，当前支持 16 kHz、单声道、16 bit PCM。WebRTC 自带的 Android 录音和眼镜侧播放均已关闭。
- Node.js 服务只交换会话描述和 ICE 候选，不保存、不转码音视频。
- 当前开箱即用范围是“一台眼镜、一个浏览器、同一局域网”。公网和多设备改造边界见 [生产部署](docs/production-deployment.md)。

## 工程结构

```text
android/glass3-media-capture      Glass3 NV21/PCM 采集组件
android/webrtc-transport          WebRTC 发送与信令组件
android/glass3-media-streaming    一键推流门面组件
android/glass-stream-sender       可直接安装的眼镜应用
web-stream-receiver               PC 信令服务和浏览器接收页面
docs/code                         Kotlin/Java 完整 Activity
verification/source-consumer      两种入口的独立源码接入编译验证
scripts                           启动、构建、验收脚本
```

## 环境要求

- Glass3 设备与可用的 Glass3 开放 SDK 服务。
- JDK 17、Android SDK、ADB；Android 最低版本 29，目标版本 34。
- 浏览器传输另需 Node.js 18 或更高版本；眼镜和 PC 位于可互访的局域网，PC TCP 8080 端口可访问。只取流无需这些条件。
- 首次构建需要能够访问工程已经配置的 Android 依赖源和 npm 软件源。

## 文档索引

- [5 分钟上手](docs/getting-started.md)
- [完整推流接入](docs/webrtc-streaming.md)
- [原始媒体采集接入](docs/media-capture-integration.md)
- [复制源码到自己的 Android 工程](docs/source-integration.md)
- [配置说明](docs/configuration.md)
- [错误对照与排障](docs/troubleshooting.md)
- [生产部署与扩展](docs/production-deployment.md)
- [公开 API 参考](docs/api-reference.md)

## 当前交付边界

本项目提供完整源码、可安装应用、浏览器接收端、源码组件以及可编译的 Kotlin/Java 示例。它不包含公网 TURN 服务、用户账号体系、多人房间 SFU 和云端媒体存储；这些是生产系统的业务部署能力，不是原始媒体采集的前置条件。
