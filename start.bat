@echo off
chcp 65001 >nul
cd /d "%~dp0"

set "JAVAFX_LIB=E:\study\javafx-sdk-17.0.9\lib"

if not exist "%JAVAFX_LIB%" (
    echo [错误] 找不到 JavaFX SDK: %JAVAFX_LIB%
    pause
    exit /b 1
)

powershell -NoProfile -Command "if (Get-Process java,javaw -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -eq 'Family 家庭配对模拟' }) { exit 1 } else { exit 0 }"
if errorlevel 1 (
    echo [提示] 仿真窗口已经在运行，无需重复启动。
    pause
    exit /b 0
)

echo 正在编译 FamilySimulation.java ...
javac --module-path "%JAVAFX_LIB%" --add-modules javafx.controls -encoding UTF-8 FamilySimulation.java
if errorlevel 1 (
    echo [错误] 编译失败，请检查上面的报错信息。
    pause
    exit /b 1
)

echo 正在启动窗口 ...
start "" javaw "-Dprism.order=sw" --module-path "%JAVAFX_LIB%" --add-modules javafx.controls FamilySimulation

timeout /t 6 /nobreak >nul

powershell -NoProfile -Command "$p = Get-Process java,javaw -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -eq 'Family 家庭配对模拟' }; if ($p) { Write-Host ('[OK] 窗口已启动，PID=' + ($p.Id -join ',')) } else { Write-Host '[警告] 未检测到窗口，请确认 JavaFX SDK 路径与显卡驱动' }"
pause
