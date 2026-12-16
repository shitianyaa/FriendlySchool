"""Send one published FriendlySchool APK to Telegram, or preview without a bot token."""

import hashlib
import html
import json
import os
import re
import secrets
import subprocess
import urllib.error
import urllib.request

CHANNEL = "@FriendlySchoolRelease"
REPO = "shitianyaa/FriendlySchool"
PROJECT = f"https://github.com/{REPO}"
INLINE = re.compile(r"\*\*([^*\n]+)\*\*|`([^`\n]+)`|\[([^\]]+)\]\((https?://[^\s)]+)\)")


def inline(text):
    def render(match):
        bold, code, label, url = match.groups()
        if bold:
            return f"<b>{inline(bold)}</b>"
        if code:
            return f"<code>{code}</code>"
        return f'<a href="{url}">{label}</a>'

    return INLINE.sub(render, html.escape(text))


def format_line(line):
    if line.startswith("> "):
        return f"<blockquote>{inline(line[2:])}</blockquote>"
    if re.match(r"^#{1,6} ", line):
        return f"<b>{inline(line.split(' ', 1)[1])}</b>"
    if line.startswith(("- ", "* ")):
        return "• " + inline(line[2:])
    return inline(line)


def caption_length(line):
    """Count visible UTF-16 units after Telegram HTML parsing."""
    visible = html.unescape(re.sub(r"<[^>]+>", "", line))
    return len(visible.encode("utf-16-le")) // 2


def caption(tag, body):
    lines = (body or "").strip().splitlines()
    title = f"FriendlySchool {tag}"
    if lines and lines[0].startswith("## " + tag.removeprefix("v") + "（"):
        title = "FriendlySchool v" + lines.pop(0)[3:]
    result = [f"<b>{html.escape(title)}</b>"]
    if lines and lines[0]:
        result.append("")
    result.extend(format_line(line) for line in lines)

    if caption_length("\n".join(result)) > 1024:
        footer = "… 完整更新说明见下方 Release。"
        kept = []
        remaining = 1024 - caption_length(footer) - 2
        for line in result:
            remaining -= caption_length(line) + 1
            if remaining < 0:
                break
            kept.append(line)
        result = kept or [f"<b>FriendlySchool {tag}</b>"]
        result.extend(["", footer])
    return "\n".join(result)


def release_info(tag):
    if tag and not re.fullmatch(r"v\d+\.\d+\.\d+", tag):
        raise SystemExit("请填写正式版标签，例如 v2.5.3。")
    path = f"tags/{tag}" if tag else "latest"
    release = json.loads(subprocess.check_output(["gh", "api", f"repos/{REPO}/releases/{path}"]))
    version = release["tag_name"]
    if release["draft"] or release["prerelease"] or not re.fullmatch(r"v\d+\.\d+\.\d+", version):
        raise SystemExit("仅支持已发布的正式版。")
    name = f"FriendlySchool-LSPosed-{version}.apk"
    assets = [a for a in release["assets"] if a["name"] == name and a["state"] == "uploaded"]
    if len(assets) != 1 or not 0 < assets[0]["size"] <= 50_000_000:
        raise SystemExit(f"需要一个已上传且不超过 50 MB 的 {name}。请检查附件后手动补发。")
    return release, assets[0]


def send_document(token, fields, asset, apk):
    boundary = secrets.token_hex(24)
    parts = []
    for key, value in fields.items():
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode())
    parts.append((
        f'--{boundary}\r\nContent-Disposition: form-data; name="document"; filename="{asset["name"]}"\r\n'
        'Content-Type: application/vnd.android.package-archive\r\n\r\n'
    ).encode())
    parts.extend([apk, f"\r\n--{boundary}--\r\n".encode()])
    request = urllib.request.Request(
        f"https://api.telegram.org/bot{token}/sendDocument",
        data=b"".join(parts),
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
    )
    try:
        with urllib.request.urlopen(request, timeout=90) as response:
            result = json.load(response)
        return result["result"]["message_id"]
    except urllib.error.HTTPError as exc:
        raise SystemExit(f"Telegram 拒绝请求（HTTP {exc.code}），请检查 Bot Token 和频道发帖权限。") from None
    except (OSError, ValueError, KeyError):
        raise SystemExit("发送结果未知。请先检查频道，避免重复发送。") from None


def main():
    release, asset = release_info(os.environ.get("RELEASE_TAG", "").strip())
    tag = release["tag_name"]
    text = caption(tag, release["body"])
    buttons = [[{"text": "GitHub Release", "url": release["html_url"]},
                {"text": "项目主页", "url": PROJECT}]]
    if os.environ.get("SEND", "false").lower() != "true":
        print(f"仅预览 · {CHANNEL} · {asset['name']}\n{text}\n{buttons}")
        return

    token = os.environ.get("TELEGRAM_BOT_TOKEN", "").strip()
    if not re.fullmatch(r"\d+:[\w-]+", token):
        raise SystemExit("请在仓库 Actions Secrets 中配置 TELEGRAM_BOT_TOKEN。")
    apk = subprocess.check_output([
        "gh", "api", "-H", "Accept: application/octet-stream",
        f"repos/{REPO}/releases/assets/{asset['id']}",
    ])
    if (len(apk) != asset["size"] or not apk.startswith(b"PK\x03\x04")
            or asset.get("digest") != "sha256:" + hashlib.sha256(apk).hexdigest()):
        raise SystemExit("APK 大小、格式或 SHA-256 校验失败，请核对 Release 附件及摘要。已取消发送。")
    fields = {"chat_id": CHANNEL, "caption": text, "parse_mode": "HTML",
              "reply_markup": json.dumps({"inline_keyboard": buttons})}
    message = send_document(token, fields, asset, apk)
    print(f"已发送 https://t.me/{CHANNEL[1:]}/{message}")


if __name__ == "__main__":
    main()
