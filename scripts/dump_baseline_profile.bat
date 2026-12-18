@echo off
setlocal
REM ============================================================
REM 从真机 dump baseline profile（不依赖 macrobenchmark 录制工具）
REM
REM 背景：`./gradlew :app:generateBaselineProfile` 要求未 debuggable 的包 +
REM       设备 API 33+ 或 root（它用 `pm dump-profiles --dump-classes-and-methods`
REM       读 ART profile，那个参数与 /data/misc/profiles 的读权限都是 API 33 才放开的）。
REM       本机真机是 API 29、未 root，所以改成：直接让设备自己 dump，
REM       API 29 的 `pm dump-profiles <pkg>` 会把**人类可读**的 profile 写到
REM       /data/misc/profman/<pkg>-primary.prof.txt（root:root 0644，shell 可读）。
REM
REM 用法：先正常使用 App 几次（冷启动、翻首页、进播放页），然后跑本脚本。
REM       产物对任意 API 版本通用：profile 只是「哪些方法该 AOT 编译」的名单，
REM       API 29 上由 androidx.profileinstaller 在启动时安装。
REM
REM 需要：adb 在 PATH 上、设备已连接、python 可用
REM ============================================================

set PKG=com.lecturepal.app
set RAW=%TEMP%\lecturepal-profile-raw.txt
set OUT=app\src\main\baselineProfiles\baseline-prof.txt

echo [1/4] 结束当前进程（避免录制/合成中的状态混进 profile）...
adb shell am force-stop %PKG%

echo [2/4] 冷启动一次，让启动路径重新进入 profile...
adb shell am start -W -n %PKG%/.MainActivity
timeout /t 5 /nobreak > nul
adb shell am force-stop %PKG%

echo [3/4] dump profile（API 29 无 --dump-classes-and-methods，直接写 profman 目录）...
adb shell pm dump-profiles %PKG%
if %ERRORLEVEL% neq 0 (
    echo.
    echo ERROR: pm dump-profiles 失败。确认设备已连接且包名正确：%PKG%
    exit /b 1
)
adb exec-out cat /data/misc/profman/%PKG%-primary.prof.txt > "%RAW%"
if %ERRORLEVEL% neq 0 (
    echo ERROR: 读取 /data/misc/profman 失败
    exit /b 1
)

echo [4/4] 转换成构建期格式 -^> %OUT%
python "%~dp0baseline_profile_from_device.py" "%RAW%" "%OUT%"
if %ERRORLEVEL% neq 0 exit /b 1

echo.
echo 完成。接着构建 release 包即可把 profile 打进 assets/dexopt/baseline.prof：
echo     gradlew :app:assembleRelease
endlocal
