# 发布到 GitHub（签名 + 出包 + 发 Release）

面向第一次发版的自己。整个流程只有一次性配置 + 每次三条命令。

---

## 0. 这套东西现在已经配好了

| 东西 | 位置 | 是否入库 |
|---|---|---|
| 签名密钥（keystore） | `D:\release发布\android_key\1` | ❌ 在仓库外 |
| 密钥口令 | 仓库根目录 `keystore.properties` | ❌ `.gitignore` 里 |
| Gradle 读取逻辑 | `app/build.gradle.kts` 顶部 `keystoreProps` + `signingConfigs` | ✅ |
| 备份 | `%USERPROFILE%\keystore-backup\release发布_20261220\`（2026-12-20，已逐字节校验） | ❌ 在仓库外 |

`keystore.properties` 长这样（**口令和别名要自己填**，填完别贴到聊天 / issue / 截图里）：

```properties
storeFile=D:/release发布/android_key/1
storePassword=<自己填>
keyAlias=<自己填>
keyPassword=<同上，PKCS12 里与 storePassword 相同>
```

四个字段没填齐时，`assembleRelease` 只出一个 **unsigned** 包并在构建日志里警告，不会报「密码不正确」那种误导性的错——所以别人 clone 下来照样能跑测试和 debug 包。

**填这三格用 `scripts\fill_keystore_props.bat`（双击）**，别手工编辑：
- 口令用 `Read-Host -AsSecureString` 输入，不回显、不进 PowerShell 历史；
- 别名不用自己记——脚本拿口令 `keytool -list` 读出来，**顺便验证口令对不对**（错了会当场报，文件不动）；
- PKCS12 里密钥口令和库口令是同一个（`keytool -keypasswd` 直接拒绝），所以两个字段写同一个值；
- 写出的是 **UTF-8 无 BOM**。`Properties` 会把 BOM 粘到第一个键名上（`storeFile` → `﻿storeFile`），症状就是「明明填了却说没填全、出 unsigned 包」。

> ⚠️ **`keystore.properties` 和密钥本体都不能提交，也不能上传 GitHub。** `.gitignore` 已挡；如果你哪天把 keystore 挪进仓库目录，先确认 `git status` 里看不到它。
>
> ⚠️ **`D:\release发布\` 里另外那套东西不是 Android 签名用的**：`2026.12.19.p12` / `12.19.cer`（Huawei CBG Root CA G2）/ `2026.12.19Release.p7b`（HOS Profile Management）是**华为 AGC / HarmonyOS 应用签名**的材料，CSR 用的是 EC 密钥、CN=lhs。拿它签 Android APK 机器上能过，但证书用途不对，别混用。

---

## 1. 最重要的一件事：备份密钥

**Android 的规矩是「同一个包名 + 同一个签名」才能覆盖安装。** keystore 或口令丢了，已经装了你 App 的手机**再也装不上新版本**——只能让所有人卸载重装（用户数据全没）。这是不可逆的。

已经备过一份（`%USERPROFILE%\keystore-backup\release发布_20261220\`），但**同一个硬盘上的备份不算备份**。请再往网盘 / 移动硬盘 / 另一台机器放一份，连同 `keystore.properties` 一起：

```
D:\release发布\android_key\1
D:\android studio\lecture\keystore.properties
```

不要放进 Git 历史，也不要用「提交时顺手带上」的方式备份。

---

## 2. 每次发版：改版本号

打开 `app/build.gradle.kts`，只改这两行（文件顶部，注释写着「版本号唯一出口」）：

```kotlin
val appVersionCode = 1        // 每次发版 +1，只能增不能减
val appVersionName = "1.0"    // 显示给人看的，随便写成 1.1 / 1.2.3
```

- `versionCode` 不 +1，手机上会拒绝把新包装到旧包上面（或商店后台判「版本没变」）。
- `versionName` 会同时出现在 App 内关于页和产物文件名里，不需要另改。

---

## 3. 出包

```bash
./gradlew :app:stageReleaseApk
```

产物：`app/build/outputs/dist/LecturePal-<versionName>.apk`

（`stageReleaseApk` 只是 `assembleRelease` 之后把 `app-release.apk` 复制成带版本号的名字。）

release 会跑 R8 混淆 + 资源压缩，**第一次跑要 5～15 分钟**。如果卡在下载而不是 R8，是 lint 工具在下载——**先把代理（127.0.0.1:7897）打开**，见 CLAUDE.md「Build & run」。

---

## 4. 验签（30 秒，发之前必做）

```bash
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs \
  "app/build/outputs/dist/LecturePal-1.0.apk"
```

本机 build-tools 在 `D:\android_SDK\build-tools\`（34 / 36 都有，挑一个）。

看到 `Signer #1 certificate DN: CN=LecturePal...` 就对了。
**`Verifies` 之外最该看的是 DN 是不是你那份证书**——签成 debug 证书也是 `Verifies`，但商店和后续升级都不认。

---

## 5. 装到手机：先备份，再卸载（这一步会丢数据）

release 包和现在手机上的 debug 包**签名不同**，`adb install -r` 会报：

```
INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package ... signatures do not match
```

只能卸载重装，而**卸载会清空 `databases/` 和 `files/lecture/`**（CLAUDE.md 的真机铁律就是这条）。所以在第一次装 release 包之前：

```bash
# 1) 备份（约 450MB，几分钟）
adb exec-out run-as com.lecturepal.app tar cf - databases files/lecture \
  > /c/Users/<你的用户名>/AppData/Local/Temp/lp-before-release.tar

# 2) 卸载 → 装 release 包
adb uninstall com.lecturepal.app
adb install app/build/outputs/dist/LecturePal-1.0.apk

# 3) 恢复（app 已换成 release 签名，run-as 依然可用）
adb push /c/Users/<你的用户名>/AppData/Local/Temp/lp-before-release.tar /data/local/tmp/
adb shell "run-as com.lecturepal.app tar xf /data/local/tmp/lp-before-release.tar"
```

恢复完**必须跑一次完整链路**：录 1 分钟 → 停 → 等 Worker 出片 → 打开成片。
R8 会改类名，Sherpa / OpenCV / Media3 走 JNI 反射的地方只有在 release 包里才可能崩，debug 包测不出来。

> 之后手机上装的是 release 包，日常用 `adb install -r` 升级即可，**不再需要卸载**。

---

## 6. 发布到 GitHub

本机没装 `gh` CLI，用网页最省事：

1. 先把代码推上去并打 tag：
   ```bash
   git tag -a v1.0 -m "LecturePal 1.0"
   git push origin v1.0
   ```
2. 打开 <https://github.com/lhs7/LecturePal_android/releases/new>
3. **Choose a tag** 选 `v1.0`；标题写 `LecturePal 1.0`；说明里写这一版做了什么。
4. 把 `app/build/outputs/dist/LecturePal-1.0.apk` 拖进底部的附件框。
5. 点 **Publish release**。

注意事项：

- GitHub 单个 Release 附件上限 2GB，这个包约 300MB，没问题；但下载会慢，README 里可以顺手提一句「安装包较大」。
- **不要**上传 AAB。AAB 不能直接装，只有商店能处理；GitHub 上给人下载必须是 APK。
- Release 说明里建议写清楚：`需要 Android 10+`、`首次录制要授予麦克风/相机/悬浮窗权限`。
- 想省事也可以装 `gh` 后用一条命令：
  ```bash
  gh release create v1.0 app/build/outputs/dist/LecturePal-1.0.apk \
    --title "LecturePal 1.0" --notes-file CHANGELOG.md
  ```

---

## 7. 常见问题

**Q: 想换口令 / 换机器怎么办？**
`android_key\1` 是 PKCS12 格式，**密钥口令和库口令是同一个，而且不能分开改**（`keytool -keypasswd` 会直接拒绝）。只能改库口令，密钥口令跟着变：
```bash
keytool -storepasswd -keystore "D:\release发布\android_key\1"
```
改完同步更新 `keystore.properties` 里的 `storePassword` 和 `keyPassword`（两个写同一个值）。
换机器就是把密钥文件 + `keystore.properties` 拷过去——**不要重新生成密钥**，那等于换了一个 App。

**Q: 能不能让 GitHub Actions 自动出包？**
可以（把 keystore base64 存成 Actions Secret，签名口令存另一个 Secret），但 Secret 一旦泄露等于密钥泄露，而且本项目 300MB 的包在 Actions 上构建很慢。**建议先手动发几版，熟了再上 CI。**

**Q: 商店（华为/小米/vivo）要的也是这个 keystore 吗？**
是。商店收 AAB（`./gradlew :app:bundleRelease`），用同一套签名配置。**AAB 一旦上架，签名就锁死了**（Play 用 Upload Key 机制，国内商店多数没有），所以务必先把第 1 步的备份做好。

**Q: 为什么不用 `~/.android/debug.keystore` 签名？**
它是公开的（口令 `android`、别名 `androiddebugkey`），谁都能拿它签一个冒充你 App 的更新包。只适合自己调试。
