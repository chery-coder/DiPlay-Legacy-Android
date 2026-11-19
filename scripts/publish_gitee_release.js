const fs = require('fs');
const path = require('path');

const TOKEN = process.env.GITEE_TOKEN || process.env.GITEE_RELEASE_TOKEN || '<REDACTED_GITEE_TOKEN>';
const OWNER = 'JingRuirui';
const REPO = 'DiPlay-Legacy-Android';
const API = `https://gitee.com/api/v5/repos/${OWNER}/${REPO}`;

async function main() {
    const tag = process.env.RELEASE_TAG || 'v0.3.19-pre6';
    const name = process.env.RELEASE_NAME || 'DiPlay v0.3.19-pre6 — 胶囊按钮触控UI优化、录屏授权智能引导与双轨音频方控闭环';
    const notesPath = process.env.RELEASE_NOTES || path.join(__dirname, '..', 'docs', 'RELEASE-NOTES-0.3.19-pre6.md');
    const apkPath = process.env.RELEASE_APK || path.join(__dirname, '..', 'DiPlay-v0.3.19-pre6-hudtest-debug.apk');
    const shaPath = process.env.RELEASE_SHA || path.join(__dirname, '..', 'checksums', 'DiPlay-v0.3.19-pre6-hudtest-debug.apk.sha256');
    const branch = 'feature/android-mirroring';

    const body = fs.readFileSync(notesPath, 'utf8');

    console.log(`Checking existing release for ${tag}...`);
    let releaseId = null;
    try {
        const checkRes = await fetch(`${API}/releases/tags/${tag}?access_token=${TOKEN}`, {
            headers: { 'User-Agent': 'DiPlay-release-bot' }
        });
        if (checkRes.ok) {
            const data = await checkRes.json();
            if (data && data.id) {
                console.log(`Release ${tag} already exists with id ${data.id}`);
                releaseId = data.id;
            }
        }
    } catch (e) {
        console.log(`Check existing error: ${e.message}`);
    }

    if (!releaseId) {
        console.log(`Creating release for ${tag}: ${name}...`);
        const createRes = await fetch(`${API}/releases`, {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json;charset=UTF-8',
                'Accept': 'application/json',
                'User-Agent': 'DiPlay-release-bot'
            },
            body: JSON.stringify({
                access_token: TOKEN,
                tag_name: tag,
                name: name,
                body: body,
                target_commitish: branch,
                prerelease: true
            })
        });

        console.log('Create HTTP Status:', createRes.status);
        const data = await createRes.json();
        if (!createRes.ok || !data.id) {
            console.error('Create failed:', data);
            process.exit(1);
        }
        releaseId = data.id;
        console.log(`Release created successfully! ID: ${releaseId}, URL: ${data.html_url}`);
    }

    // Upload files
    for (const file of [apkPath, shaPath]) {
        if (!fs.existsSync(file)) {
            console.warn(`File not found: ${file}`);
            continue;
        }
        const basename = path.basename(file);
        console.log(`Uploading ${basename} (${fs.statSync(file).size} bytes)...`);
        const fileBuffer = fs.readFileSync(file);
        const blob = new Blob([fileBuffer]);
        const formData = new FormData();
        formData.append('access_token', TOKEN);
        formData.append('file', blob, basename);

        const uploadRes = await fetch(`${API}/releases/${releaseId}/attach_files`, {
            method: 'POST',
            headers: {
                'Accept': 'application/json',
                'User-Agent': 'DiPlay-release-bot'
            },
            body: formData
        });

        const uploadData = await uploadRes.json();
        console.log(`Upload ${basename} HTTP ${uploadRes.status}:`, uploadData);
    }

    console.log(`\nAll done for ${tag}!`);
}

main().catch(err => {
    console.error('Unhandled error:', err);
    process.exit(1);
});
