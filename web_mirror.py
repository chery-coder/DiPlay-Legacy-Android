import http.server
import socketserver
import subprocess
import urllib.parse
import os

PORT = 28088
ADB = r"C:\Users\A\AppData\Local\Android\Sdk\platform-tools\adb.exe"

HTML = """<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<title>DiPlay 模拟器实时查看与控制</title>
<style>
  body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #1e1e1e; color: #fff; margin: 0; padding: 20px; display: flex; flex-direction: column; align-items: center; }
  h2 { margin-top: 0; color: #388bfd; }
  .container { display: flex; gap: 20px; }
  .screen-box { position: relative; border: 4px solid #333; border-radius: 12px; overflow: hidden; background: #000; box-shadow: 0 8px 24px rgba(0,0,0,0.5); }
  #screen { display: block; max-height: 75vh; width: auto; cursor: pointer; }
  .controls { display: flex; flex-direction: column; gap: 10px; width: 220px; }
  button { padding: 12px; font-size: 14px; font-weight: bold; border: none; border-radius: 6px; cursor: pointer; background: #238636; color: #fff; transition: 0.2s; }
  button:hover { background: #2ea043; }
  button.secondary { background: #30363d; }
  button.secondary:hover { background: #3c444d; }
  .tip { font-size: 12px; color: #8b949e; line-height: 1.5; margin-top: 10px; }
</style>
</head>
<body>
  <h2>DiPlay 模拟器实时屏幕交互</h2>
  <div class="container">
    <div class="screen-box">
      <img id="screen" src="/screencap.png" alt="Screen" />
    </div>
    <div class="controls">
      <button onclick="refreshScreen()">🔄 刷新画面</button>
      <button class="secondary" onclick="sendKey(4)">⬅️ 返回 (Back)</button>
      <button class="secondary" onclick="sendKey(3)">🏠 主页 (Home)</button>
      <button class="secondary" onclick="openDiPlay()">🚀 重启 DiPlay</button>
      <div class="tip">
        <b>💡 交互说明：</b><br>
        直接用鼠标点击左侧画面，即可像触屏一样点击模拟器中的按钮（如 Connect phone, Settings, 有线连接等）。<br><br>
        每次点击后会自动刷新画面。
      </div>
    </div>
  </div>

  <script>
    const img = document.getElementById('screen');
    function refreshScreen() {
      img.src = '/screencap.png?t=' + Date.now();
    }
    setInterval(refreshScreen, 1500);

    img.addEventListener('click', function(e) {
      const rect = img.getBoundingClientRect();
      const clickX = e.clientX - rect.left;
      const clickY = e.clientY - rect.top;
      const scaleX = 1080 / rect.width;
      const scaleY = 1920 / rect.height;
      const realX = Math.round(clickX * scaleX);
      const realY = Math.round(clickY * scaleY);
      
      fetch('/tap?x=' + realX + '&y=' + realY)
        .then(() => setTimeout(refreshScreen, 300));
    });

    function sendKey(key) {
      fetch('/key?code=' + key).then(() => setTimeout(refreshScreen, 400));
    }
    function openDiPlay() {
      fetch('/launch').then(() => setTimeout(refreshScreen, 800));
    }
  </script>
</body>
</html>
"""

class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/" or parsed.path == "/index.html":
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write(HTML.encode("utf-8"))
        elif parsed.path == "/screencap.png":
            try:
                res = subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True, timeout=5)
                self.send_response(200)
                self.send_header("Content-Type", "image/png")
                self.send_header("Cache-Control", "no-cache, no-store")
                self.end_headers()
                self.wfile.write(res.stdout)
            except Exception as e:
                self.send_response(500)
                self.end_headers()
                self.wfile.write(str(e).encode())
        elif parsed.path == "/tap":
            qs = urllib.parse.parse_qs(parsed.query)
            x = qs.get("x", ["0"])[0]
            y = qs.get("y", ["0"])[0]
            subprocess.run([ADB, "shell", "input", "tap", x, y])
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"OK")
        elif parsed.path == "/key":
            qs = urllib.parse.parse_qs(parsed.query)
            code = qs.get("code", ["4"])[0]
            subprocess.run([ADB, "shell", "input", "keyevent", code])
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"OK")
        elif parsed.path == "/launch":
            subprocess.run([ADB, "shell", "am", "start", "-n", "com.shihab.diplay.hudtest/com.shilapi.xcertplay.CarPlayHostActivity"])
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"OK")
        else:
            self.send_response(404)
            self.end_headers()

def main():
    socketserver.TCPServer.allow_reuse_address = True
    with socketserver.TCPServer(("0.0.0.0", PORT), Handler) as httpd:
        print(f"Server started at http://localhost:{PORT}")
        httpd.serve_forever()

if __name__ == "__main__":
    main()
