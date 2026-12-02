package com.shilapi.xcertplay.browsercast

/**
 * Self-contained offline HTML5 + MSE + WebSocket + Touch Reverse-Control page served directly
 * by [BrowserCastServer] to the head-unit browser over LAN.
 *
 * Visual style: pure black video canvas, neutral dark-gray controls with a single accent color,
 * 4px spacing grid, auto-fading top capsule bar so the projected car UI stays unobstructed.
 */
object BrowserCastWebPage {

    fun html(): String = PAGE_HTML

    private val PAGE_HTML = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover">
<title>DiPlay 浏览器车联投屏</title>
<style>
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%; overflow: hidden;
    background: #000; color: #f5f5f7;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    user-select: none; -webkit-user-select: none; touch-action: none;
    overscroll-behavior: none;
  }
  #stage {
    position: fixed; inset: 0; width: 100%; height: 100%;
    display: flex; align-items: center; justify-content: center;
    background: #000; touch-action: none;
  }
  #video {
    width: 100%; height: 100%; object-fit: contain;
    background: #000; pointer-events: none;
  }
  #touch-layer {
    position: fixed; inset: 0; z-index: 10; touch-action: none; cursor: pointer;
  }
  #waiting {
    position: fixed; inset: 0; z-index: 15;
    display: flex; flex-direction: column; align-items: center; justify-content: center;
    padding: 24px; text-align: center; background: #0a0a0c;
    transition: opacity 0.25s ease;
  }
  #waiting.hidden { opacity: 0; pointer-events: none; }
  .dot {
    width: 16px; height: 16px; border-radius: 50%; background: #0a84ff;
    margin-bottom: 16px; box-shadow: 0 0 0 8px rgba(10, 132, 255, 0.16);
  }
  .dot.ok { background: #30d158; box-shadow: 0 0 0 8px rgba(48, 209, 88, 0.16); }
  .dot.warn { background: #ff9f0a; box-shadow: 0 0 0 8px rgba(255, 159, 10, 0.16); }
  #wait-title { font-size: 20px; font-weight: 600; margin-bottom: 8px; }
  #wait-sub { font-size: 14px; color: #9a9aa0; max-width: 480px; line-height: 1.5; }
  #top-trigger {
    position: fixed; top: 0; left: 50%; transform: translateX(-50%);
    width: 144px; height: 28px; z-index: 25;
    display: flex; align-items: flex-start; justify-content: center; cursor: pointer;
    transition: opacity 0.2s ease;
  }
  #top-trigger.hidden { opacity: 0; pointer-events: none; }
  #top-trigger::after {
    content: ""; width: 44px; height: 4px; margin-top: 8px; border-radius: 4px;
    background: rgba(255,255,255,0.36);
  }
  #bar {
    position: fixed; top: 12px; left: 50%; transform: translateX(-50%);
    z-index: 30; display: flex; flex-wrap: nowrap; align-items: center; gap: 8px;
    padding: 8px 12px; border-radius: 999px;
    background: rgba(24, 24, 28, 0.90); border: 1px solid rgba(255,255,255,0.12);
    backdrop-filter: blur(12px); -webkit-backdrop-filter: blur(12px);
    max-width: calc(100vw - 24px); overflow-x: auto;
    scrollbar-width: none; -ms-overflow-style: none;
    transition: opacity 0.2s ease, transform 0.2s ease;
  }
  #bar::-webkit-scrollbar { display: none; }
  #bar.collapsed { opacity: 0; pointer-events: none; transform: translate(-50%, -12px); }
  @media (max-width: 860px) {
    #bar {
      flex-wrap: wrap; justify-content: center; gap: 6px;
      padding: 8px 10px; border-radius: 20px; overflow-x: visible;
    }
    .btn { height: 28px; padding: 0 9px; font-size: 11px; border-radius: 14px; }
    #proto-pill { font-size: 11px; padding: 3px 8px; }
  }
  #proto-pill {
    font-size: 12px; font-weight: 600; padding: 4px 10px; border-radius: 999px;
    background: rgba(255,255,255,0.08); color: #f5f5f7; white-space: nowrap;
  }
  #proto-pill.ios { color: #64d2ff; background: rgba(100,210,255,0.14); }
  #proto-pill.android { color: #30d158; background: rgba(48,209,88,0.14); }
  .btn {
    border: 0; outline: 0; height: 32px; padding: 0 12px; border-radius: 16px;
    background: rgba(255,255,255,0.10); color: #f5f5f7;
    font-size: 12px; font-weight: 500; white-space: nowrap; cursor: pointer;
  }
  .btn:active { background: rgba(255,255,255,0.22); }
  .btn.accent { background: #0a84ff; color: #fff; }
  .btn.muted { color: #9a9aa0; }
  .ripple {
    position: fixed; width: 32px; height: 32px; margin: -16px 0 0 -16px;
    border-radius: 50%; border: 2px solid rgba(10, 132, 255, 0.85);
    background: rgba(10, 132, 255, 0.22); pointer-events: none; z-index: 12;
    animation: rip 0.24s ease-out forwards;
  }
  #start-play-btn {
    position: fixed; top: 50%; left: 50%; transform: translate(-50%, -50%);
    z-index: 25; border: 0; border-radius: 22px; padding: 12px 24px;
    background: #0a84ff; color: #fff; font-size: 16px; font-weight: 600;
    cursor: pointer; display: none;
  }
  #start-play-btn.show { display: block; }
  @keyframes rip {
    from { transform: scale(0.5); opacity: 0.95; }
    to { transform: scale(1.35); opacity: 0; }
  }
</style>
</head>
<body>
<div id="stage">
  <video id="video" autoplay muted playsinline webkit-playsinline disablepictureinpicture disableremoteplayback></video>
</div>
<div id="touch-layer"></div>
<button id="start-play-btn">开始播放</button>
<div id="waiting">
  <div id="wait-dot" class="dot"></div>
  <div id="wait-title">等待车联连接</div>
  <div id="wait-sub">正在连接局域网投屏服务…</div>
</div>
<div id="top-trigger" title="展开控制栏"></div>
<div id="bar">
  <span id="proto-pill">等待会话</span>
  <button class="btn" data-key="home">主页</button>
  <button class="btn" data-key="back">返回</button>
  <button class="btn" data-key="nav">导航</button>
  <button class="btn" data-key="music">音乐</button>
  <button class="btn" data-key="voice">语音</button>
  <button class="btn" data-key="prev">上一曲</button>
  <button class="btn" data-key="play_pause">播放</button>
  <button class="btn" data-key="next">下一曲</button>
  <button class="btn muted" id="btn-audio">声音: 关</button>
  <button class="btn" id="btn-idr">刷新画面</button>
  <button class="btn" id="btn-full">全屏</button>
</div>
<script>
(function() {
  var video = document.getElementById('video');
  var touchLayer = document.getElementById('touch-layer');
  var waiting = document.getElementById('waiting');
  var waitDot = document.getElementById('wait-dot');
  var waitTitle = document.getElementById('wait-title');
  var waitSub = document.getElementById('wait-sub');
  var bar = document.getElementById('bar');
  var topTrigger = document.getElementById('top-trigger');
  var protoPill = document.getElementById('proto-pill');
  var btnAudio = document.getElementById('btn-audio');
  var btnIdr = document.getElementById('btn-idr');
  var btnFull = document.getElementById('btn-full');
  var startPlayBtn = document.getElementById('start-play-btn');

  var ws = null;
  var reconnectDelay = 1000;
  var mediaSource = null;
  var sourceBuffer = null;
  var mediaObjectUrl = null;
  var mediaSourceTag = null;
  var managedPlayTimer = null;
  var appendQueue = [];
  var currentMime = '';
  var hasVideoFrame = false;
  var currentStatus = { videoWidth: 0, videoHeight: 0, active: false, platform: 'idle' };

  var audioCtx = null;
  var audioEnabled = false;
  var nextAudioTime = 0;

  var barTimer = null;
  function showBar(autoHide) {
    bar.classList.remove('collapsed');
    topTrigger.classList.add('hidden');
    if (barTimer) clearTimeout(barTimer);
    if (autoHide && hasVideoFrame) {
      barTimer = setTimeout(function() {
        bar.classList.add('collapsed');
        topTrigger.classList.remove('hidden');
      }, 4500);
    }
  }
  topTrigger.addEventListener('click', function() { showBar(true); });
  bar.addEventListener('mouseenter', function() { showBar(false); });
  bar.addEventListener('mouseleave', function() { showBar(true); });

  function sendJson(obj) {
    if (ws && ws.readyState === 1) {
      try { ws.send(JSON.stringify(obj)); } catch (e) {}
    }
  }

  function ensureAudio() {
    if (!audioEnabled) return;
    if (!audioCtx) {
      var Ctx = window.AudioContext || window.webkitAudioContext;
      if (Ctx) audioCtx = new Ctx();
    }
    if (audioCtx && audioCtx.state === 'suspended') {
      audioCtx.resume().catch(function(){});
    }
  }

  btnAudio.addEventListener('click', function() {
    audioEnabled = !audioEnabled;
    btnAudio.textContent = audioEnabled ? '声音: 开' : '声音: 关';
    btnAudio.className = audioEnabled ? 'btn accent' : 'btn muted';
    if (audioEnabled) {
      ensureAudio();
      nextAudioTime = 0;
    }
    sendJson({ t: 'audio', enabled: audioEnabled });
    showBar(true);
  });

  btnIdr.addEventListener('click', function() {
    sendJson({ t: 'req_idr' });
    showBar(true);
  });

  btnFull.addEventListener('click', function() {
    var el = document.documentElement;
    if (!document.fullscreenElement && el.requestFullscreen) {
      el.requestFullscreen().catch(function(){});
    } else if (document.fullscreenElement && document.exitFullscreen) {
      document.exitFullscreen().catch(function(){});
    }
    showBar(true);
  });

  var keyBtns = bar.querySelectorAll('[data-key]');
  for (var i = 0; i < keyBtns.length; i++) {
    keyBtns[i].addEventListener('click', function(ev) {
      ensureAudio();
      sendJson({ t: 'key', code: ev.currentTarget.getAttribute('data-key') });
      showBar(true);
    });
  }

  startPlayBtn.addEventListener('click', function() {
    startPlayBtn.classList.remove('show');
    video.play().catch(function() {
      startPlayBtn.classList.add('show');
    });
  });
  video.addEventListener('playing', function() {
    startPlayBtn.classList.remove('show');
  });

  function resetMse(mime, initSegment) {
    appendQueue = [];
    sourceBuffer = null;
    currentMime = mime;
    hasVideoFrame = false;
    startPlayBtn.classList.remove('show');
    if (managedPlayTimer) {
      clearTimeout(managedPlayTimer);
      managedPlayTimer = null;
    }
    var isAppleMobile = /iPhone|iPad|iPod/.test(navigator.userAgent);
    var MS = (isAppleMobile && window.ManagedMediaSource) || window.MediaSource || window.ManagedMediaSource || window.WebKitMediaSource;
    var isManaged = !!(MS && window.ManagedMediaSource && MS === window.ManagedMediaSource);
    if (!MS || (MS.isTypeSupported && !MS.isTypeSupported(mime))) {
      waitDot.className = 'dot warn';
      waitTitle.textContent = '当前浏览器不支持 H.264 MSE';
      waitSub.textContent = 'MIME: ' + mime;
      waiting.classList.remove('hidden');
      return;
    }
    if (video.srcObject) {
      try { video.srcObject = null; } catch (e) {}
    }
    if (mediaSourceTag) {
      try { mediaSourceTag.parentNode && mediaSourceTag.parentNode.removeChild(mediaSourceTag); } catch (e) {}
      mediaSourceTag = null;
    }
    if (mediaObjectUrl) {
      try { URL.revokeObjectURL(mediaObjectUrl); } catch (e) {}
      mediaObjectUrl = null;
    }
    var candidate = new MS();
    mediaSource = candidate;
    candidate.addEventListener('sourceopen', function() {
      if (mediaSource !== candidate) return;
      if (managedPlayTimer) {
        clearTimeout(managedPlayTimer);
        managedPlayTimer = null;
      }
      try {
        sourceBuffer = candidate.addSourceBuffer(mime);
        sourceBuffer.mode = 'segments';
        sourceBuffer.addEventListener('updateend', flushQueue);
        enqueueSegment(initSegment);
      } catch (e) {
        waitDot.className = 'dot warn';
        waitSub.textContent = '初始化解码器失败: ' + e.message;
      }
    }, { once: true });
    if (isManaged) {
      video.disableRemotePlayback = true;
      try {
        video.srcObject = candidate;
      } catch (e) {
        mediaObjectUrl = URL.createObjectURL(candidate);
        mediaSourceTag = document.createElement('source');
        mediaSourceTag.type = 'video/mp4';
        mediaSourceTag.src = mediaObjectUrl;
        video.appendChild(mediaSourceTag);
        video.load();
      }
      video.play().catch(function(e) {
        if (mediaSource === candidate && e && e.name === 'NotAllowedError' && video.paused) {
          startPlayBtn.classList.add('show');
        }
      });
      managedPlayTimer = setTimeout(function() {
        if (mediaSource === candidate && video.paused) {
          startPlayBtn.classList.add('show');
        }
      }, 1500);
    } else {
      mediaObjectUrl = URL.createObjectURL(candidate);
      video.src = mediaObjectUrl;
    }
  }

  function enqueueSegment(u8) {
    if (appendQueue.length > 24) {
      appendQueue.splice(0, appendQueue.length - 4);
    }
    appendQueue.push(u8);
    flushQueue();
  }

  function flushQueue() {
    if (!sourceBuffer || sourceBuffer.updating) return;
    if (mediaSource && mediaSource.readyState !== 'open') return;
    try {
      if (video.buffered && video.buffered.length > 0) {
        var end = video.buffered.end(video.buffered.length - 1);
        var start = video.buffered.start(0);
        if (end - video.currentTime > 0.35) {
          video.currentTime = Math.max(0, end - 0.04);
        }
        if (end - start > 3.0) {
          sourceBuffer.remove(start, end - 1.5);
          return;
        }
      }
      if (appendQueue.length === 0) return;
      var chunk = appendQueue.shift();
      sourceBuffer.appendBuffer(chunk);
      if (video.paused) {
        video.play().catch(function(){});
      }
    } catch (e) {
      appendQueue = [];
    }
  }

  function playPcm(sampleRate, channels, u8) {
    if (!audioEnabled) return;
    ensureAudio();
    if (!audioCtx) return;
    var samplesPerCh = Math.floor(u8.length / (2 * channels));
    if (samplesPerCh <= 0) return;
    var audioBuf = audioCtx.createBuffer(channels, samplesPerCh, sampleRate);
    var dv = new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
    for (var ch = 0; ch < channels; ch++) {
      var out = audioBuf.getChannelData(ch);
      for (var s = 0; s < samplesPerCh; s++) {
        var idx = (s * channels + ch) * 2;
        out[s] = dv.getInt16(idx, true) / 32768.0;
      }
    }
    var src = audioCtx.createBufferSource();
    src.buffer = audioBuf;
    src.connect(audioCtx.destination);
    var now = audioCtx.currentTime;
    if (nextAudioTime < now || nextAudioTime > now + 0.35) {
      nextAudioTime = now + 0.03;
    }
    src.start(nextAudioTime);
    nextAudioTime += audioBuf.duration;
  }

  function applyStatus(st) {
    currentStatus = st || currentStatus;
    var label = st.protocolLabel || '等待车联会话';
    if (st.videoWidth > 0 && st.videoHeight > 0) {
      label += ' · ' + st.videoWidth + '×' + st.videoHeight;
    }
    protoPill.textContent = label;
    protoPill.className = st.platform === 'ios' ? 'ios' : (st.platform === 'android' ? 'android' : '');
    if (!st.active) {
      hasVideoFrame = false;
      waiting.classList.remove('hidden');
      waitDot.className = 'dot';
      waitTitle.textContent = '已连接投屏服务，等待手机车联启动';
      waitSub.textContent = st.hint || '请在车机或手机端启动 CarPlay / 三星车联 / CarLife+ / Android Auto / HiCar';
      showBar(false);
    } else if (!st.videoSupported) {
      hasVideoFrame = false;
      waiting.classList.remove('hidden');
      waitDot.className = 'dot warn';
      waitTitle.textContent = st.protocolLabel + ' 视频流受限';
      waitSub.textContent = st.hint || '当前协议未提供 H.264 裸流';
      showBar(false);
    } else if (!hasVideoFrame) {
      waitDot.className = 'dot ok';
      waitTitle.textContent = st.protocolLabel + ' 已就绪';
      waitSub.textContent = st.hint || '正在请求视频关键帧…';
    }
  }

  function handleBinary(buf) {
    var bytes = new Uint8Array(buf);
    if (bytes.length < 2) return;
    var kind = bytes[0];
    if (kind === 1) {
      var mimeLen = bytes[1];
      if (bytes.length < 2 + mimeLen) return;
      var mime = '';
      for (var i = 0; i < mimeLen; i++) mime += String.fromCharCode(bytes[2 + i]);
      var initSeg = bytes.subarray(2 + mimeLen);
      resetMse(mime, initSeg);
    } else if (kind === 2) {
      if (!hasVideoFrame) {
        hasVideoFrame = true;
        waiting.classList.add('hidden');
        showBar(true);
      }
      enqueueSegment(bytes.subarray(1));
    } else if (kind === 3) {
      if (bytes.length <= 6) return;
      var sr = (bytes[1] << 24) | (bytes[2] << 16) | (bytes[3] << 8) | bytes[4];
      var ch = bytes[5];
      playPcm(sr >>> 0, ch, bytes.subarray(6));
    }
  }

  function connectWs() {
    var proto = location.protocol === 'https:' ? 'wss://' : 'ws://';
    ws = new WebSocket(proto + location.host + '/ws');
    ws.binaryType = 'arraybuffer';
    ws.onopen = function() {
      reconnectDelay = 1000;
      sendJson({ t: 'req_idr' });
      if (audioEnabled) {
        sendJson({ t: 'audio', enabled: true });
      }
    };
    ws.onmessage = function(ev) {
      if (typeof ev.data === 'string') {
        try {
          var msg = JSON.parse(ev.data);
          if (msg.t === 'status') applyStatus(msg);
        } catch (e) {}
      } else {
        handleBinary(ev.data);
      }
    };
    ws.onclose = function() {
      hasVideoFrame = false;
      waiting.classList.remove('hidden');
      waitDot.className = 'dot warn';
      waitTitle.textContent = '连接已断开，正在自动重连…';
      setTimeout(connectWs, reconnectDelay);
      reconnectDelay = Math.min(4000, reconnectDelay * 2);
    };
    ws.onerror = function() {
      try { ws.close(); } catch (e) {}
    };
  }

  // Compute exact letterboxed video display rect so black bars never map off-target.
  function videoContentRect() {
    var vw = video.videoWidth || currentStatus.videoWidth || 16;
    var vh = video.videoHeight || currentStatus.videoHeight || 9;
    var cw = touchLayer.clientWidth || window.innerWidth;
    var ch = touchLayer.clientHeight || window.innerHeight;
    if (cw <= 0 || ch <= 0 || vw <= 0 || vh <= 0) return null;
    var targetRatio = vw / vh;
    var boxRatio = cw / ch;
    var w, h, left, top;
    if (boxRatio > targetRatio) {
      h = ch; w = ch * targetRatio; left = (cw - w) / 2; top = 0;
    } else {
      w = cw; h = cw / targetRatio; left = 0; top = (ch - h) / 2;
    }
    return { left: left, top: top, width: w, height: h };
  }

  function mapPoint(clientX, clientY) {
    var rect = videoContentRect();
    if (!rect) return null;
    var lx = clientX - rect.left;
    var ly = clientY - rect.top;
    if (lx < 0 || ly < 0 || lx > rect.width || ly > rect.height) return null;
    return {
      x: Math.max(0, Math.min(1, lx / rect.width)),
      y: Math.max(0, Math.min(1, ly / rect.height))
    };
  }

  var activePointers = {};
  var pointerIdMap = {};
  var nextSimpleId = 0;
  var lastMoveEmitMs = 0;

  function showRipple(clientX, clientY) {
    var dot = document.createElement('div');
    dot.className = 'ripple';
    dot.style.left = clientX + 'px';
    dot.style.top = clientY + 'px';
    document.body.appendChild(dot);
    setTimeout(function() { if (dot.parentNode) dot.parentNode.removeChild(dot); }, 260);
  }

  function emitTouch(action) {
    if (action === 'move') {
      var now = Date.now();
      if (now - lastMoveEmitMs < 16) return;
      lastMoveEmitMs = now;
    }
    var list = [];
    for (var k in activePointers) {
      if (Object.prototype.hasOwnProperty.call(activePointers, k)) {
        list.push(activePointers[k]);
      }
    }
    if (list.length === 0) return;
    sendJson({ t: 'touch', action: action, pointers: list });
  }

  if (window.PointerEvent) {
    touchLayer.addEventListener('pointerdown', function(e) {
      ensureAudio();
      var pt = mapPoint(e.clientX, e.clientY);
      if (!pt) return;
      showRipple(e.clientX, e.clientY);
      if (touchLayer.setPointerCapture) {
        try { touchLayer.setPointerCapture(e.pointerId); } catch (err) {}
      }
      var sid = pointerIdMap[e.pointerId];
      if (sid === undefined) { sid = nextSimpleId++ % 5; pointerIdMap[e.pointerId] = sid; }
      activePointers[e.pointerId] = { id: sid, x: pt.x, y: pt.y, down: true };
      emitTouch('down');
    });
    touchLayer.addEventListener('pointermove', function(e) {
      if (!activePointers[e.pointerId]) return;
      var pt = mapPoint(e.clientX, e.clientY);
      if (!pt) return;
      activePointers[e.pointerId].x = pt.x;
      activePointers[e.pointerId].y = pt.y;
      activePointers[e.pointerId].down = true;
      emitTouch('move');
    });
    var onPtrEnd = function(action, e) {
      if (!activePointers[e.pointerId]) return;
      var pt = mapPoint(e.clientX, e.clientY);
      if (pt) {
        activePointers[e.pointerId].x = pt.x;
        activePointers[e.pointerId].y = pt.y;
      }
      activePointers[e.pointerId].down = false;
      emitTouch(action);
      delete activePointers[e.pointerId];
      delete pointerIdMap[e.pointerId];
    };
    touchLayer.addEventListener('pointerup', function(e) { onPtrEnd('up', e); });
    touchLayer.addEventListener('pointercancel', function(e) { onPtrEnd('cancel', e); });
  } else {
    touchLayer.addEventListener('touchstart', function(e) {
      ensureAudio();
      e.preventDefault();
      var list = [];
      for (var i = 0; i < e.touches.length && i < 5; i++) {
        var t = e.touches[i];
        var pt = mapPoint(t.clientX, t.clientY);
        if (pt) list.push({ id: i, x: pt.x, y: pt.y, down: true });
      }
      if (list.length > 0) sendJson({ t: 'touch', action: 'down', pointers: list });
    }, { passive: false });
    touchLayer.addEventListener('touchmove', function(e) {
      e.preventDefault();
      var list = [];
      for (var i = 0; i < e.touches.length && i < 5; i++) {
        var t = e.touches[i];
        var pt = mapPoint(t.clientX, t.clientY);
        if (pt) list.push({ id: i, x: pt.x, y: pt.y, down: true });
      }
      if (list.length > 0) sendJson({ t: 'touch', action: 'move', pointers: list });
    }, { passive: false });
    touchLayer.addEventListener('touchend', function(e) {
      e.preventDefault();
      var t = e.changedTouches && e.changedTouches[0];
      var pt = t ? mapPoint(t.clientX, t.clientY) : { x: 0.5, y: 0.5 };
      if (pt) sendJson({ t: 'touch', action: 'up', pointers: [{ id: 0, x: pt.x, y: pt.y, down: false }] });
    }, { passive: false });
    var mouseDown = false;
    touchLayer.addEventListener('mousedown', function(e) {
      ensureAudio();
      var pt = mapPoint(e.clientX, e.clientY);
      if (!pt) return;
      mouseDown = true;
      sendJson({ t: 'touch', action: 'down', pointers: [{ id: 0, x: pt.x, y: pt.y, down: true }] });
    });
    window.addEventListener('mousemove', function(e) {
      if (!mouseDown) return;
      var pt = mapPoint(e.clientX, e.clientY);
      if (pt) sendJson({ t: 'touch', action: 'move', pointers: [{ id: 0, x: pt.x, y: pt.y, down: true }] });
    });
    window.addEventListener('mouseup', function(e) {
      if (!mouseDown) return;
      mouseDown = false;
      var pt = mapPoint(e.clientX, e.clientY) || { x: 0.5, y: 0.5 };
      sendJson({ t: 'touch', action: 'up', pointers: [{ id: 0, x: pt.x, y: pt.y, down: false }] });
    });
  }

  connectWs();
})();
</script>
</body>
</html>
""".trimIndent()
}
