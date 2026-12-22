<div align="center">

<img src="app/src/main/res/drawable-xxxhdpi/ic_launcher_foreground.png" width="120" alt="LecturePal logo" />

# LecturePal

**把一堂课,录成一份带字幕的复习视频。**

录课 · 离线转写 · AI 总结 · 合成字幕视频,一站式完成。

[![Platform](https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white)](#)
[![minSdk](https://img.shields.io/badge/minSdk-29-blue)](#)
[![targetSdk](https://img.shields.io/badge/targetSdk-35-blue)](#)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](#)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-BOM%202024.09-4285F4?logo=jetpackcompose&logoColor=white)](#)
[![Release](https://img.shields.io/github/v/release/lhs7/LecturePal_android?color=2E5C8A&label=release)](https://github.com/lhs7/LecturePal_android/releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-2E5C8A)](LICENSE)

**[📥 下载 APK](https://github.com/lhs7/LecturePal_android/releases/latest)** · Android 10（API 29）及以上

</div>

---

## ✨ 它解决什么问题

上课时你忙着听讲和记笔记,很难同时把 PPT 拍全、把老师讲的记下。LecturePal 把这件事自动化:

> 打开 App 点录制 → 它在后台**同步录音频 + 定时抓拍 PPT** → 课后**离线**把语音转成字幕 → 可选让 AI 生成摘要 → 最后**把字幕烧录进视频**,产出一份图文对照的复习视频。

全程**离线转写**,录音不上传云端;AI 摘要是可选项,key 存在本地加密存储里。

## 🚀 核心特性

| | 特性 | 说明 |
|---|---|---|
| 🎙️ | **同步录制** | 音频(AAC)+ 定时 PPT 抓拍(CameraX)并行,悬浮停止按钮随时可控 |
| 🔌 | **完全离线转写** | Sherpa-ONNX 中英双语模型本地识别,**录音不出设备** |
| 🧠 | **AI 摘要(可选)** | 国产 11 家(商汤日日新 / DeepSeek / 通义千问 / 智谱GLM / Kimi / 豆包 / 文心一言 / 腾讯混元 / 讯飞星火 / MiniMax / 硅基流动)+ 海外 3 家(OpenAI / Claude / Gemini),支持自定义 Base URL 与模型名,API Key 本地加密存储 |
| 🤖 | **问这节课(Agent)** | 模型自己调用工具(检索字幕 / 读时间区间 / 查元信息),回答带 `[MM:SS]` 引用,点一下跳到视频那一刻 |
| 🎬 | **字幕视频合成** | Media3 Transformer 把字幕烧录进成片,导出到相册 `Movies/讲忆` |
| 🖼️ | **PPT 纠偏** | OpenCV 透视校正,斜拍的 PPT 自动拉正 |
| 🔎 | **复习套件** | 字幕可编辑、跨讲座全文搜索(标题/字幕/AI 笔记)、点字幕跳到视频对应时刻、一键导出 Markdown 笔记 |
| 🔄 | **断点恢复** | 冷启动自动重启中断的转写任务,失败可降级不崩整条链路 |

## 🛠️ 技术栈

- **语言 / UI:** Kotlin 2.2 · Jetpack Compose · Material 3(自定义「学院笔记本」主题)
- **架构:** Clean Architecture(domain / data / feature)· MVVM · 单 Activity
- **DI / 异步:** Hilt 2.58 · Coroutines + Flow
- **数据:** Room 2.8.5(schema v10,含完整迁移链)· WorkManager 2.12
- **密钥存储:** Android Keystore AES/GCM + SharedPreferences(已迁离 EOL 的 security-crypto)
- **媒体:** Media3 / Transformer 1.9.4 · CameraX 1.5.3 · MediaCodec
- **AI:** OpenAI 兼容协议(国产 11 家 + OpenAI)+ Claude / Gemini REST · Sherpa-ONNX 2.0.4 离线 ASR · OpenCV 4.13

## 🏗️ 录制到成片的流水线

```
录制            处理(WorkManager)            合成
─────          ──────────────────          ─────
音频 ──┐                        ┌── 转写(Sherpa)
       ├─→ LectureSession ──→   ├─ 生成字幕(SRT/VTT)
PPT ──┘        Manager          ├─ AI 摘要(可选)
                                └── 合成字幕视频(Media3)
```

停止录制后进 `LectureProcessingWorker` 逐级处理,**每一步都可降级**——比如没配 AI Key 就跳过摘要,不影响出片。

## 📦 构建与运行

**前置:下载 Sherpa 模型**(离线转写模型不入库,首次构建前必须下载):

```bash
scripts/download_sherpa_model.bat
# 模型会放到 app/src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20
# GitHub 直连超时(国内网络常见)可改用 hf-mirror.com 镜像，脚本里附了镜像地址
```

然后标准 Gradle 构建:

```bash
./gradlew :app:compileDebugKotlin  # 最快编译检查,改完先跑这个
./gradlew :app:assembleDebug       # Debug APK
./gradlew :app:stageReleaseApk     # 签名 Release APK(R8 混淆,见 docs/RELEASING.md)
./gradlew :app:bundleRelease       # AAB(上架国内商店用,按 ABI 拆分)
./gradlew test                     # JVM 单元测试
```

> 💡 **APK 体积:** Debug APK ~363MB,Release APK ~280MB —— 已用 `ndk.abiFilters`
> 只保留真机 ABI(arm64-v8a + armeabi-v7a),`.so` 合计 ~100MB,另有 ~190MB 的 Sherpa
> 模型 assets。(过滤前 7 个 ABI 合计 553MB,x86/x86_64 两个模拟器 ABI 白占 ~180MB。)
> 上架商店请用 `bundleRelease`,bundletool 会按设备下发对应 ABI,**实机安装约 40MB**。
>
> 签名密钥与口令不入库:出包前先按 [`docs/RELEASING.md`](docs/RELEASING.md) 配好
> `keystore.properties`(没有它只会出 unsigned 包)。

**首次录制需要:**
1. 授予麦克风 / 相机权限
2. 在「设置 → 显示在其他应用上层」开启悬浮窗权限(用于录制悬浮停止按钮)

## 📁 项目结构

```
app/src/main/java/com/lecturepal/app/
├── core/          # 通用基础:加密存储、日志、结果封装、前台服务基类
├── data/
│   ├── ai/        # 14 家 AI Provider(OpenAI 兼容基类 + Claude / Gemini)+ AiProviderRegistry + Agent function calling
│   ├── local/     # Room、Sherpa、CameraX、Media3 数据源
│   ├── manager/   # LectureSessionManager(录制状态机编排)
│   ├── repository/# 仓库实现
│   └── service/   # 前台服务、悬浮窗服务
├── domain/        # 用例(UseCase)、模型、仓库接口 —— 纯 Kotlin
│   └── agent/     # Agent 运行时:工具调用循环 / 事件流 / 引用解析(协议无关)
└── feature/ui/    # Compose 界面:首页 / 录制 / 回放 / 分析 / 设置
```

## 🗺️ 路线图

- [x] 录制 + 离线转写 + 字幕生成(Sherpa-ONNX,已从 Vosk 迁移)
- [x] 三家 AI Provider 接入(OpenAI / Claude / Gemini)
- [x] 第四家:商汤日日新,并抽出 OpenAI 兼容基类(支持自定义 Base URL,接国内厂商照抄即可)
- [x] 国产厂商批量接入(2026-12-22):DeepSeek / 通义千问 / 智谱GLM / Kimi / 豆包 / 文心一言 / 腾讯混元 / 讯飞星火 / MiniMax / 硅基流动,共 14 家;厂商选择收口到 `AiProviderRegistry`,Logo 采用官方品牌图形
- [x] Media3 字幕视频合成
- [x] 核心链路缺陷修复(录音结尾截断 / 字幕重复入库 / 合成取消泄漏等,见 OPTIMIZATION_TODO #15~#24)
- [x] 依赖升级(Media3 1.9.4 / Room 2.8.5 / WorkManager 2.12 / CameraX 1.5.3 / Sherpa-ONNX 2.0.4)
- [x] 真机全链路回归(vivo V2057A / Android 10,六轮)
- [x] 第二轮审计修复:删讲座同时清磁盘、AI 摘要真调 Provider、悬浮面板停止后 UI 不再卡死、录制中返回键不再丢会话(OPTIMIZATION_TODO #28~#41)
- [x] 复习能力:字幕编辑 / 跨讲座全文搜索(标题 + 字幕 + AI 笔记)/ 点字幕跳视频时刻 / Markdown 笔记导出
- [x] 卫生收尾:清掉 ~600 行死代码、Room v10 迁移删 `app_config` 死表、ABI 过滤把 debug APK 从 553MB 降到 362MB、文档同步
- [x] 磁盘尾巴:老字幕文件从共享目录搬回会话目录、回收「有目录没记录」的孤儿会话目录、删课连字幕一起删
- [x] 抓拍图全屏查看器:翻页 / 捏合缩放 / 双击放大,图片缺失时显示明确的缺失态而不是黑屏
- [x] 「问这节课」升级为 Agent:模型自己决定调哪个工具,回答里的 `[MM:SS]` 可点击跳转(Claude / Gemini 暂降级为单轮问答)
- [ ] 单元测试继续覆盖(ViewModel / Repository 层)
- [ ] 多语言界面

完整优化清单见 [OPTIMIZATION_TODO.md](OPTIMIZATION_TODO.md)。

## 📄 许可证

[**Apache License 2.0**](LICENSE) © 2026 lhs7

可以自由使用、修改、分发（含商用），需要保留版权与许可声明。两点限制值得注意：

- **不授予商标权**（许可第 6 条）——「讲忆 / LecturePal」的名称、图标仍归作者，别拿它去发布你的分叉。
- 分发时必须附带许可原文；本 App 内置的 OpenCV、Sherpa-ONNX、AndroidX / Media3、CameraX、Room、Hilt 等组件同样是 Apache-2.0，它们的声明保留在各自 AAR 中。

---

<div align="center">

**LecturePal** — 让每一堂课都留下可回看的痕迹。

</div>
