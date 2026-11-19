@echo off
chcp 65001 >nul
echo 正在检查模拟器进程...
tasklist | findstr /i "qemu-system" >nul
if %errorlevel% equ 0 (
    echo 检测到后台已有模拟器进程运行。
    echo 正在关闭旧实例以确保原生 GUI 窗口能在您的桌面上正常显示...
    taskkill /f /im qemu-system-x86_64.exe >nul 2>&1
    taskkill /f /im emulator.exe >nul 2>&1
    timeout /t 2 >nul
)

echo 正在启动 Android 模拟器 (JingCang_Android11_API30)...
start "" "C:\Users\A\AppData\Local\Android\Sdk\emulator\emulator.exe" -avd JingCang_Android11_API30

echo 正在等待设备连接并启动 DiPlay...
"C:\Users\A\AppData\Local\Android\Sdk\platform-tools\adb.exe" wait-for-device
:wait_boot
for /f "tokens=*" %%a in ('"C:\Users\A\AppData\Local\Android\Sdk\platform-tools\adb.exe" shell getprop sys.boot_completed 2^>nul') do set BOOT=%%a
if not "%BOOT%"=="1" (
    timeout /t 2 >nul
    goto wait_boot
)

echo 模拟器已就绪，正在安装/启动最新版本...
"C:\Users\A\AppData\Local\Android\Sdk\platform-tools\adb.exe" install -r "%~dp0mobile\build\outputs\apk\debug\mobile-debug.apk" >nul 2>&1
"C:\Users\A\AppData\Local\Android\Sdk\platform-tools\adb.exe" shell am start -n com.shihab.diplay.hudtest/com.shilapi.xcertplay.CarPlayHostActivity
echo 完成！模拟器窗口已展示在您的桌面上。
pause
