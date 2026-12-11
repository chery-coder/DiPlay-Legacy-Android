#!/usr/bin/env node

/**
 * publish_to_telegram.js
 * 自动向 Telegram 频道推送最新 Release 版本公告与 APK 安装包
 */

const fs = require('fs');
const path = require('path');
const { execSync, spawnSync } = require('child_process');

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
    const test = spawnSync('curl.exe', ['--ssl-no-revoke', '--proxy', PROXY, '-s', '--connect-timeout', '3', `https://api.telegram.org/bot${BOT_TOKEN}/getMe`]);
    if (test.status === 0 && test.stdout.toString().includes('"ok":true')) {
      return ['--ssl-no-revoke', '--proxy', PROXY];
    }
  } catch (e) {}

  // 尝试直接连接
  try {
    const directTest = spawnSync('curl.exe', ['--ssl-no-revoke', '-s', '--connect-timeout', '3', `https://api.telegram.org/bot${BOT_TOKEN}/getMe`]);
    if (directTest.status === 0 && directTest.stdout.toString().includes('"ok":true')) {
      return ['--ssl-no-revoke'];
    }
  } catch (e) {}

  // 默认返回配置的代理
  return ['--ssl-no-revoke', '--proxy', PROXY];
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

// 4. 执行发送
function publish() {
  if (!BOT_TOKEN) {
    console.warn('⚠️ 未检测到 TELEGRAM_BOT_TOKEN（请在环境变量或 .private/telegram.json 中配置），跳过 Telegram 推送。');
    return;
  }
  const version = getVersion();
  console.log(`📦 准备推送 DiPlay v${version} 至 Telegram 频道 [${CHAT_ID}]...`);

  const proxyArgs = getCurlProxyArgs();
  console.log(`🌐 代理配置: ${proxyArgs.length ? proxyArgs.join(' ') : '直连 (Direct)'}`);

  const message = buildReleaseMessage(version);

  // 1) 发送文本公告
  console.log('📨 发送版本公告文本...');
  const tmpJsonPath = path.resolve(__dirname, '../.tmp_tg_msg.json');
  fs.writeFileSync(tmpJsonPath, JSON.stringify({
    chat_id: CHAT_ID,
    parse_mode: 'HTML',
    text: message,
    disable_web_page_preview: true
  }), 'utf8');

  const sendMsgArgs = [
    ...proxyArgs,
    '-s',
    '-X', 'POST',
    '-H', 'Content-Type: application/json; charset=utf-8',
    `https://api.telegram.org/bot${BOT_TOKEN}/sendMessage`,
    '--data-binary', `@${tmpJsonPath}`
  ];

  const msgRes = spawnSync('curl.exe', sendMsgArgs, { encoding: 'utf8' });
  try {
    if (fs.existsSync(tmpJsonPath)) {
      fs.unlinkSync(tmpJsonPath);
    }
  } catch (e) {}

  let msgSuccess = false;
  try {
    const json = JSON.parse(msgRes.stdout);
    if (json.ok) {
      console.log(`✅ 版本公告已成功发送至频道 (Message ID: ${json.result.message_id})`);
      msgSuccess = true;
    } else {
      console.error(`⚠️ 发送公告失败:`, json.description);
    }
  } catch (e) {
    console.error(`⚠️ 解析公告返回失败:`, msgRes.stdout || msgRes.stderr);
  }

  // 2) 发送 APK 附件（若文件存在且在 50MB 以内）
  const apkPath = path.resolve(__dirname, `../DiPlay-v${version}-legacy-release.apk`);
  if (fs.existsSync(apkPath)) {
    const stats = fs.statSync(apkPath);
    const sizeMb = (stats.size / (1024 * 1024)).toFixed(2);
    console.log(`📤 发送 APK 附件 [${apkPath}] (${sizeMb} MB)...`);

    const curlApkPath = apkPath.replace(/\\/g, '/');
    const sendDocArgs = [
      ...proxyArgs,
      '-s',
      '--connect-timeout', '30',
      '--max-time', '600',
      '-X', 'POST',
      `https://api.telegram.org/bot${BOT_TOKEN}/sendDocument`,
      '-F', `chat_id=${CHAT_ID}`,
      '-F', `document=@${curlApkPath}`,
      '-F', `caption=DiPlay-v${version}-legacy-release.apk (${sizeMb} MB)`
    ];

    const docRes = spawnSync('curl.exe', sendDocArgs, { encoding: 'utf8' });
    try {
      const json = JSON.parse(docRes.stdout);
      if (json.ok) {
        console.log(`✅ APK 附件已成功上传至频道 (Message ID: ${json.result.message_id})`);
      } else {
        console.error(`⚠️ 上传 APK 附件失败:`, json.description);
      }
    } catch (e) {
      console.error(`⚠️ 解析附件上传返回失败:`, docRes.stdout || docRes.stderr);
    }
  } else {
    console.warn(`⚠️ 未找到 APK 文件 [${apkPath}]，跳过附件发送`);
  }

  console.log(`🎉 DiPlay v${version} Telegram 推送流程结束`);
}

publish();
