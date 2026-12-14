@echo off
REM ============================================================
REM Sherpa-ONNX 中文（中英双语）流式模型下载脚本
REM
REM 模型: sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20
REM       (Zipformer transducer, int8 encoder/joiner + fp32 decoder, ~95MB)
REM 下载后把 4 个文件放入:
REM   app/src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20/
REM      encoder-epoch-99-avg-1.int8.onnx
REM      decoder-epoch-99-avg-1.onnx
REM      joiner-epoch-99-avg-1.int8.onnx
REM      tokens.txt
REM
REM 来源: k2-fsa/sherpa-onnx 官方 GitHub Release (asr-models 标签)
REM 若网络受限，可改用 huggingface 镜像 hf-mirror.com 下的
REM   csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20
REM ============================================================

set MODEL_NAME=sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20
set MODEL_URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/%MODEL_NAME%.tar.bz2
set MODEL_TAR=%MODEL_NAME%.tar.bz2
set TEMP_DIR=%~dp0_%MODEL_NAME%_tmp
set ASSETS_DIR=app\src\main\assets\%MODEL_NAME%

echo Downloading Sherpa model from %MODEL_URL% ...
curl -L -o "%MODEL_TAR%" "%MODEL_URL%"

if %ERRORLEVEL% neq 0 (
    echo.
    echo ERROR: Download failed. Please download manually from:
    echo   %MODEL_URL%
    echo and extract the 4 model files into: %ASSETS_DIR%
    exit /b 1
)

echo.
echo Extracting model (tar.bz2, needs Windows 10 1803+ bsdtar)...
if exist "%TEMP_DIR%" rmdir /s /q "%TEMP_DIR%"
mkdir "%TEMP_DIR%"
tar -xjf "%MODEL_TAR%" -C "%TEMP_DIR%"

if %ERRORLEVEL% neq 0 (
    echo ERROR: Extraction failed. Install bsdtar or extract manually.
    exit /b 1
)

REM 定位解压出来的顶层目录（tar 内可能带一层同名目录）
set SRC_DIR=%TEMP_DIR%\%MODEL_NAME%
if not exist "%SRC_DIR%\tokens.txt" (
    set SRC_DIR=%TEMP_DIR%
)

if not exist "%ASSETS_DIR%" mkdir "%ASSETS_DIR%"

copy /y "%SRC_DIR%\encoder-epoch-99-avg-1.int8.onnx" "%ASSETS_DIR%\" >nul
copy /y "%SRC_DIR%\decoder-epoch-99-avg-1.onnx" "%ASSETS_DIR%\" >nul
copy /y "%SRC_DIR%\joiner-epoch-99-avg-1.int8.onnx" "%ASSETS_DIR%\" >nul
copy /y "%SRC_DIR%\tokens.txt" "%ASSETS_DIR%\" >nul

REM 清理：删除 tar 与临时目录（保留 test_wavs 以节省空间——不拷入 assets）
del "%MODEL_TAR%"
rmdir /s /q "%TEMP_DIR%"

echo.
echo ============================================
echo Model downloaded and extracted successfully!
echo Required files copied to: %ASSETS_DIR%
echo ============================================
dir /b "%ASSETS_DIR%"
