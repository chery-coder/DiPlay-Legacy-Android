"""发布 DiPlay 预发布版本至 Gitee Releases 并上传 APK 和 SHA256 附件。"""

import json
import mimetypes
import os
import sys
import urllib.error
import urllib.request
import uuid

TOKEN = os.environ["GITEE_TOKEN"]
OWNER = "JingRuirui"
REPO = "DiPlay-Legacy-Android"
API = f"https://gitee.com/api/v5/repos/{OWNER}/{REPO}"

OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def post_json(url, payload):
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        method="POST",
        headers={
            "Content-Type": "application/json;charset=UTF-8",
            "Accept": "application/json",
            "User-Agent": "DiPlay-release-bot",
        },
    )
    try:
        with OPENER.open(req, timeout=180) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")
    except Exception as e:
        return -1, f"{type(e).__name__}: {e}"


def build_multipart(fields, file_field, file_path):
    boundary = "----DiPlay" + uuid.uuid4().hex
    parts = []
    for key, value in fields.items():
        parts.append(("--" + boundary + "\r\n").encode())
        parts.append(('Content-Disposition: form-data; name="%s"\r\n\r\n' % key).encode())
        parts.append(str(value).encode("utf-8") + b"\r\n")
    name = os.path.basename(file_path)
    ctype = mimetypes.guess_type(name)[0] or "application/octet-stream"
    parts.append(("--" + boundary + "\r\n").encode())
    parts.append(
        ('Content-Disposition: form-data; name="%s"; filename="%s"\r\n' % (file_field, name)).encode("utf-8")
    )
    parts.append(("Content-Type: %s\r\n\r\n" % ctype).encode())
    with open(file_path, "rb") as fh:
        parts.append(fh.read())
    parts.append(b"\r\n")
    parts.append(("--" + boundary + "--\r\n").encode())
    return b"".join(parts), "multipart/form-data; boundary=" + boundary


def upload_asset(release_id, file_path):
    body, ctype = build_multipart({"access_token": TOKEN}, "file", file_path)
    url = f"{API}/releases/{release_id}/attach_files"
    req = urllib.request.Request(
        url,
        data=body,
        method="POST",
        headers={
            "Content-Type": ctype,
            "Accept": "application/json",
            "User-Agent": "DiPlay-release-bot",
        },
    )
    try:
        with OPENER.open(req, timeout=600) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")[:2000]
    except Exception as e:
        return -1, f"{type(e).__name__}: {e}"


def publish_release(tag, name, notes_path, apk_path, sha_path, branch="feature/android-mirroring"):
    with open(notes_path, "r", encoding="utf-8") as f:
        body = f.read()

    # 先检查该 tag 是否已经存在 release
    check_url = f"{API}/releases/tags/{tag}?access_token={TOKEN}"
    try:
        req = urllib.request.Request(check_url, headers={"User-Agent": "DiPlay-release-bot"})
        with OPENER.open(req, timeout=30) as resp:
            existing = json.loads(resp.read().decode("utf-8", "replace"))
            if existing and "id" in existing:
                print(f"Release for {tag} already exists with id {existing['id']}.")
                release_id = existing["id"]
                upload_files(release_id, [apk_path, sha_path])
                return
    except urllib.error.HTTPError as e:
        if e.code != 404:
            print(f"Error checking release: {e}")

    payload = {
        "access_token": TOKEN,
        "tag_name": tag,
        "name": name,
        "body": body,
        "target_commitish": branch,
        "prerelease": True,
    }

    print(f"Creating release for {tag}: {name}...")
    status, resp = post_json(f"{API}/releases", payload)
    print("Create HTTP Status:", status)
    if not isinstance(resp, dict) or "id" not in resp:
        print("Response error:", resp)
        sys.exit(1)

    release_id = resp["id"]
    print(f"Release created successfully! ID: {release_id}, URL: {resp.get('html_url')}")
    upload_files(release_id, [apk_path, sha_path])


def upload_files(release_id, files):
    for f in files:
        if not os.path.exists(f):
            print(f"Warning: File {f} does not exist, skipping upload.")
            continue
        print(f"Uploading {os.path.basename(f)}...")
        st, rs = upload_asset(release_id, f)
        print(f"Upload {os.path.basename(f)} HTTP {st}: {rs}")


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description="Publish release to Gitee")
    parser.add_argument("--tag", default="v0.3.19-pre6")
    parser.add_argument("--name", default="DiPlay v0.3.19-pre6 — 胶囊按钮触控UI优化、录屏授权智能引导与双轨音频方控闭环")
    parser.add_argument("--notes", default=r"D:\codex\.wt-android-mirroring\docs\RELEASE-NOTES-0.3.19-pre6.md")
    parser.add_argument("--apk", default=r"D:\codex\.wt-android-mirroring\DiPlay-v0.3.19-pre6-hudtest-debug.apk")
    parser.add_argument("--sha", default=r"D:\codex\.wt-android-mirroring\checksums\DiPlay-v0.3.19-pre6-hudtest-debug.apk.sha256")
    args = parser.parse_args()

    publish_release(args.tag, args.name, args.notes, args.apk, args.sha)
