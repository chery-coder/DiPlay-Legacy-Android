#!/usr/bin/env node

/**
 * publish_to_telegram.js
 * 自动向 Telegram 频道推送最新 Release 版本公告与 APK 安装包
 */

const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');

// 读取本地私有配置（在 .gitignore 中忽略）
let privateConfig = {};
const privateConfigPath = path.resolve(__dirname, '../.private/telegram.json');
if (fs.existsSync(privateConfigPath)) {
  try {
    privateConfig = JSON.parse(fs.readFileSync(privateConfigPath, 'utf8'));
  } catch (e) {
    console.warn('⚠️ 读取 .private/telegram.json 失败:', e.message);
  }
}

const BOT_TOKEN = process.env.TELEGRAM_BOT_TOKEN || privateConfig.bot_token || '';
const CHAT_ID = process.env.TELEGRAM_CHAT_ID || privateConfig.chat_id || '-1004490980261'; // DiPlay-Legacy-Android-Release-Bot
const PROXY = process.env.TELEGRAM_PROXY || privateConfig.proxy || 'http://127.0.0.1:7890';
const CURL = process.platform === 'win32' ? 'curl.exe' : 'curl';
const TLS_FLAGS = process.platform === 'win32' ? ['--ssl-no-revoke'] : [];

// 1. 获取当前版本
function getVersion() {
  const gradlePath = path.resolve(__dirname, '../mobile/build.gradle.kts');
  const content = fs.readFileSync(gradlePath, 'utf8');
  const match = content.match(/versionName\s*=\s*"([^"]+)"/);
  if (!match) {
    throw new Error('无法从 mobile/build.gradle.kts 解析 versionName');
  }
  return match[1];
}

// 2. 检查网络与代理
function getCurlProxyArgs() {
  // 测试代理是否可用
  try {
    const test = spawnSync(CURL, [...TLS_FLAGS, '--proxy', PROXY, '-s', '--connect-timeout', '3', `https://api.telegram.org/bot${BOT_TOKEN}/getMe`]);
    if (test.status === 0 && test.stdout.toString().includes('"ok":true')) {
      return [...TLS_FLAGS, '--proxy', PROXY];
    }
  } catch (e) {}

  // 尝试直接连接
  try {
    const directTest = spawnSync(CURL, [...TLS_FLAGS, '-s', '--connect-timeout', '3', `https://api.telegram.org/bot${BOT_TOKEN}/getMe`]);
    if (directTest.status === 0 && directTest.stdout.toString().includes('"ok":true')) {
      return [...TLS_FLAGS];
    }
  } catch (e) {}

  // 默认返回配置的代理
  return [...TLS_FLAGS, '--proxy', PROXY];
}

function escapeHtml(text) {
  return String(text)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}

// 3. 构建发布消息
function buildReleaseMessage(version) {
  const notesPath = path.resolve(__dirname, `../docs/RELEASE-NOTES-${version}.md`);
  let notesContent = '';
  if (fs.existsSync(notesPath)) {
    notesContent = fs.readFileSync(notesPath, 'utf8');
  }

  const shaPath = path.resolve(__dirname, `../checksums/DiPlay-v${version}-legacy-release.apk.sha256`);
  let sha256 = '见附件校验文件';
  if (fs.existsSync(shaPath)) {
    const shaContent = fs.readFileSync(shaPath, 'utf8').trim();
    sha256 = shaContent.split(/\s+/)[0] || shaContent;
  }

  // 提取首行大标题与更新亮点（从 ## 更新内容 到 ## 验证）
  let headline = '';
  let highlights = '';
  let isMajorUpdate = process.env.TELEGRAM_MAJOR_UPDATE === '1';
  if (notesContent) {
    const lines = notesContent.split(/\r?\n/);
    const firstHeading = lines.find(l => l.startsWith('# '));
    if (firstHeading) {
      headline = firstHeading.replace(/^#\s+/, '').trim();
      if (/重大更新|Major/i.test(headline)) {
        isMajorUpdate = true;
      }
    }
    const bodyLines = [];
    let inSection = false;
    for (const line of lines) {
      if (line.startsWith('## 更新内容') || line.startsWith('## 主要修复') || line.startsWith('## 主要新增与优化')) {
        inSection = true;
        continue;
      }
      if (line.startsWith('## 验证') || line.startsWith('## 下载与校验')) {
        break;
      }
      if (inSection && line.trim()) {
        bodyLines.push(line);
      }
    }
    highlights = bodyLines.slice(0, 35).map(l => {
      const trimmed = l.trim();
      if (trimmed.startsWith('### ')) {
        return `\n▸ <b>${escapeHtml(trimmed.slice(4))}</b>`;
      }
      const escaped = escapeHtml(l).replace(/\*\*([^*]+)\*\*/g, '<b>$1</b>');
      return escaped;
    }).join('\n').trim();
  }

  const subtitle = headline.includes('—') ? headline.split('—').slice(1).join('—').trim() : '';
  const headerBlock = isMajorUpdate
    ? `🚨🔥 <b>【重大更新】DiPlay v${version} 正式版发布</b>` + (subtitle ? `\n🎯 <b>${escapeHtml(subtitle)}</b>` : '')
    : `🚗 <b>DiPlay v${version} 正式版发布</b>` + (subtitle ? `\n🎯 ${escapeHtml(subtitle)}` : '');

  const text = `${headerBlock}\n\n` +
    `📌 <b>更新亮点</b>：\n${highlights || '• 请查看 Release 发布日志'}\n\n` +
    `📦 <b>文件信息</b>：\n` +
    `• 文件：<code>DiPlay-v${version}-legacy-release.apk</code>\n` +
    `• SHA-256：<code>${escapeHtml(sha256)}</code>\n\n` +
    `🔗 <b>下载链接</b>：\n` +
    `• <a href="https://gitee.com/JingRuirui/DiPlay-Legacy-Android/releases/tag/v${version}">Gitee Release 页面</a>\n` +
    `• <a href="https://gitee.com/JingRuirui/DiPlay-Legacy-Android/releases/download/v${version}/DiPlay-v${version}-legacy-release.apk">Gitee APK 直接下载</a>\n` +
    `• <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases/tag/v${version}">GitHub Release 页面</a>\n` +
    `• <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases/download/v${version}/DiPlay-v${version}-legacy-release.apk">GitHub APK 直接下载</a>\n`;

  return text;
}

// 4. 正式发布默认同时发送两项。单项重试只补发缺失的公告或 APK。
function deliver(method, args, proxyArgs) {
  const response = spawnSync(CURL, [
    ...proxyArgs, '-sS', '--connect-timeout', '30', '--max-time', '600',
    '-X', 'POST', `https://api.telegram.org/bot${BOT_TOKEN}/${method}`, ...args
  ], { encoding: 'utf8' });
  if (response.status !== 0) throw new Error(`${method} 请求未完成，请核对频道后再重试`);
  let body;
  try {
    body = JSON.parse(response.stdout);
  } catch {
    throw new Error(`${method} 响应格式异常，请先核对频道`);
  }
  const id = body.result?.message_id;
  if (body.ok !== true || !Number.isSafeInteger(id) || id < 1) {
    throw new Error(`${method} 未返回有效的 Message ID (${body.error_code || 'unknown'})`);
  }
  console.log(`${method} Message ID ${id}`);
}

function publish() {
  if (!BOT_TOKEN) throw new Error('未检测到 TELEGRAM_BOT_TOKEN，请检查本地发布配置');
  const only = process.env.TELEGRAM_ONLY || 'both';
  if (!['both', 'announcement', 'apk'].includes(only)) throw new Error('无效的 TELEGRAM_ONLY');
  const version = getVersion();
  const apkPath = path.resolve(__dirname, `../DiPlay-v${version}-legacy-release.apk`);
  if (!fs.existsSync(apkPath) || !fs.statSync(apkPath).size) throw new Error('缺少非空的正式 APK');
  const proxyArgs = getCurlProxyArgs();
  const failed = [];
  if (only !== 'apk') {
    const tmp = path.resolve(__dirname, `../.private/telegram-announcement-${process.pid}.json`);
    try {
      fs.mkdirSync(path.dirname(tmp), { recursive: true });
      fs.writeFileSync(tmp, JSON.stringify({
        chat_id: CHAT_ID, parse_mode: 'HTML', text: buildReleaseMessage(version), disable_web_page_preview: true
      }), 'utf8');
      deliver('sendMessage', ['-H', 'Content-Type: application/json; charset=utf-8', '--data-binary', `@${tmp}`], proxyArgs);
    } catch (e) {
      failed.push('announcement');
      console.error(e.message);
    } finally {
      if (fs.existsSync(tmp)) fs.unlinkSync(tmp);
    }
  }
  if (only !== 'announcement') {
    const sizeMb = (fs.statSync(apkPath).size / (1024 * 1024)).toFixed(2);
    try {
      deliver('sendDocument', [
        '-F', `chat_id=${CHAT_ID}`, '-F', `document=@${apkPath.replace(/\\/g, '/')}`,
        '-F', `caption=DiPlay-v${version}-legacy-release.apk (${sizeMb} MB)`
      ], proxyArgs);
    } catch (e) {
      failed.push('apk');
      console.error(e.message);
    }
  }
  if (failed.length) throw new Error(`请核对频道后补发缺失项。TELEGRAM_ONLY=${failed.length === 2 ? 'both' : failed[0]}`);
  console.log(`DiPlay v${version} Telegram 发送成功 (${only})`);
}

try {
  publish();
} catch (e) {
  console.error(e.message);
  process.exitCode = 1;
}
