@echo off
REM ============================================================
REM Vosk 中文小模型下载脚本
REM
REM 模型: vosk-model-small-cn-0.22 (~42MB)
REM 下载后解压到: app/src/main/assets/vosk-model-small-cn-0.22/
REM
REM 模型目录结构:
REM   vosk-model-small-cn-0.22/
REM     am/final.mdl
REM     conf/model.conf, mfcc.conf
REM     graph/Gr.fst, HCLr.fst, disambig_tid.int, phones.txt, words.txt
REM     ivector/final.ie
REM ============================================================

set MODEL_URL=https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip
set MODEL_ZIP=vosk-model-small-cn-0.22.zip
set ASSETS_DIR=app\src\main\assets\vosk-model-small-cn-0.22

echo Downloading Vosk model from %MODEL_URL% ...
curl -L -o %MODEL_ZIP% %MODEL_URL%

if %ERRORLEVEL% neq 0 (
    echo ERROR: Download failed. Please download manually from:
    echo   %MODEL_URL%
    echo and extract to: %ASSETS_DIR%
    exit /b 1
)

echo Extracting model...
powershell -Command "Expand-Archive -Path '%MODEL_ZIP%' -DestinationPath '%ASSETS_DIR%' -Force"

REM 检查是否嵌套了一层目录（zip 内可能有一个同名目录）
if exist "%ASSETS_DIR%\vosk-model-small-cn-0.22\am" (
    echo Moving files from nested directory...
    move "%ASSETS_DIR%\vosk-model-small-cn-0.22\*" "%ASSETS_DIR%\"
    rmdir "%ASSETS_DIR%\vosk-model-small-cn-0.22"
)

del %MODEL_ZIP%

echo.
echo ============================================
echo Model downloaded and extracted successfully!
echo Location: %ASSETS_DIR%
echo ============================================
dir /s /b %ASSETS_DIR%