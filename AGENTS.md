# AGENTS.md

本仓库的权威说明只有一份：**[CLAUDE.md](CLAUDE.md)**。

Codex / 其他 agent 请直接读 `CLAUDE.md`——构建命令、架构、录制→处理→合成流水线、
Room 迁移铁律、存储目录约定、真机验证方式、已知问题都在那里，且与代码同步维护。

## 为什么不在这里复制一份

2026-12-17 之前本文件是 `CLAUDE.md` 的手工副本，结果两边各改各的：Room 版本、
APK 体积、Provider 枚举名、`app_config` 表是否存在……全都对不上，读哪份都可能踩坑。
副本必然漂移，所以这里只保留指针。**新增的跨会话约定写进 `CLAUDE.md`，不要再写回本文件。**

## 三句话速览

- 中文名「讲忆」、英文名 LecturePal；包名/类名/日志 TAG 保持英文，只有用户可见文案是中文。
- 单 Activity + Compose，`com.lecturepal.app.{domain,data,feature}` 分层，Hilt，Room v10（迁移必配）。
- 改动验收：`./gradlew :app:compileDebugKotlin` + `:app:testDebugUnitTest`；涉及录制/合成/相册的要真机验证。
