#!/usr/bin/env python3
"""Generate and optionally deploy NyxChat's auto-update manifest (version.json).

Examples:
  # Generate version.json from a local release APK and deploy both APK + manifest to Sydney:
  python tools/publish_update.py \
      --apk app/build/outputs/apk/release/app-release.apk \
      --version-code 55 \
      --version-name 0.9.7 \
      --changelog-file CHANGELOG.md \
      --upload-apk \
      --deploy

  # Generate & deploy version.json for an APK already present on the server:
  python tools/publish_update.py \
      --version-code 54 \
      --version-name 0.9.6 \
      --sha256 b69a8752f703bf6a79fa79cffa80b57f51a185fd0a39b62ed09ba4de163df3c5 \
      --size 19103348 \
      --deploy
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile


DEFAULT_HOST = "Sydney"
DEFAULT_WEB_ROOT = "/var/www/awesomekk/chat"
DEFAULT_BASE_URL = "https://awesomekk.top/chat"
HEX_64_RE = re.compile(r"^[0-9a-f]{64}$")


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while chunk := fh.read(65536):
            digest.update(chunk)
    return digest.hexdigest()


def extract_latest_changelog(md_text: str) -> str:
    """Extract bullet items from the topmost release section in CHANGELOG.md."""
    lines = md_text.splitlines()
    in_first_release = False
    collected: list[str] = []
    for raw in lines:
        stripped = raw.strip()
        if stripped.startswith("## "):
            if in_first_release:
                break
            in_first_release = True
            continue
        if in_first_release:
            collected.append(raw)
    text = "\n".join(collected).strip()
    return text or md_text.strip()


def build_manifest(args: argparse.Namespace) -> tuple[dict[str, object], pathlib.Path | None, str]:
    apk_path: pathlib.Path | None = pathlib.Path(args.apk).resolve() if args.apk else None
    remote_filename = args.apk_filename or f"NyxChat-{args.version_name}.apk"

    if apk_path is not None:
        if not apk_path.is_file():
            raise SystemExit(f"APK file not found: {apk_path}")
        sha256 = sha256_file(apk_path).lower()
        apk_size = apk_path.stat().st_size
    else:
        if not args.sha256 or args.size is None:
            raise SystemExit("Either --apk or both --sha256 and --size must be provided.")
        sha256 = args.sha256.strip().lower()
        apk_size = int(args.size)

    if args.version_code <= 0:
        raise SystemExit("--version-code must be positive.")
    if not args.version_name.strip():
        raise SystemExit("--version-name must not be empty.")
    if not HEX_64_RE.match(sha256):
        raise SystemExit(f"Invalid SHA-256 hex digest: {sha256}")
    if apk_size <= 0:
        raise SystemExit(f"Invalid APK size: {apk_size}")

    apk_url = (args.apk_url or f"{args.base_url.rstrip('/')}/downloads/{remote_filename}").strip()
    page_url = (args.page_url or f"{args.base_url.rstrip('/')}/#download").strip()
    if not apk_url.startswith("https://") or not page_url.startswith("https://"):
        raise SystemExit("apkUrl and pageUrl must use https://")

    if args.changelog:
        changelog = args.changelog.replace("\\n", "\n").strip()
    elif args.changelog_file:
        md_path = pathlib.Path(args.changelog_file)
        changelog = extract_latest_changelog(md_path.read_text(encoding="utf-8"))
    else:
        changelog = "- 优化体验并修复已知问题。"

    published_at = args.published_at or dt.date.today().isoformat()

    manifest: dict[str, object] = {
        "versionCode": args.version_code,
        "versionName": args.version_name.strip(),
        "publishedAt": published_at,
        "apkUrl": apk_url,
        "pageUrl": page_url,
        "sha256": sha256,
        "apkSize": apk_size,
        "forceUpdate": bool(args.force_update),
        "changelog": changelog,
    }
    return manifest, apk_path, remote_filename


def deploy_to_server(
    host: str,
    web_root: str,
    manifest_json: str,
    apk_path: pathlib.Path | None,
    upload_apk: bool,
    remote_filename: str,
) -> None:
    if upload_apk:
        if apk_path is None:
            raise SystemExit("--upload-apk requires --apk")
        remote_tmp_apk = f"/tmp/{remote_filename}.upload"
        remote_final_apk = f"{web_root.rstrip('/')}/downloads/{remote_filename}"
        subprocess.run(["scp", str(apk_path), f"{host}:{remote_tmp_apk}"], check=True)
        subprocess.run(
            [
                "ssh",
                host,
                f"sudo install -m 0644 -o root -g root {remote_tmp_apk} {remote_final_apk} && rm -f {remote_tmp_apk}",
            ],
            check=True,
        )

    with tempfile.NamedTemporaryFile("w", encoding="utf-8", suffix=".json", delete=False, newline="\n") as tmp:
        tmp.write(manifest_json)
        local_tmp = pathlib.Path(tmp.name)

    try:
        remote_tmp_json = "/tmp/nyxchat_version.json.upload"
        remote_final_json = f"{web_root.rstrip('/')}/version.json"
        subprocess.run(["scp", str(local_tmp), f"{host}:{remote_tmp_json}"], check=True)
        subprocess.run(
            [
                "ssh",
                host,
                f"sudo install -m 0644 -o root -g root {remote_tmp_json} {remote_final_json} && rm -f {remote_tmp_json}",
            ],
            check=True,
        )
    finally:
        local_tmp.unlink(missing_ok=True)


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Generate and deploy NyxChat version.json")
    parser.add_argument("--apk", help="Path to local APK file to hash and measure")
    parser.add_argument("--sha256", help="Precomputed SHA-256 hex (when --apk is omitted)")
    parser.add_argument("--size", type=int, help="APK size in bytes (when --apk is omitted)")
    parser.add_argument("--version-code", type=int, required=True, help="Android versionCode integer")
    parser.add_argument("--version-name", required=True, help="Human-readable versionName (e.g. 0.9.6)")
    parser.add_argument("--published-at", help="Release date YYYY-MM-DD (defaults to today)")
    parser.add_argument("--apk-filename", help="Remote filename in downloads/ (defaults to NyxChat-<versionName>.apk)")
    parser.add_argument("--apk-url", help="Full HTTPS URL to APK")
    parser.add_argument("--page-url", help="Full HTTPS URL to release page")
    parser.add_argument("--base-url", default=DEFAULT_BASE_URL, help=f"Base HTTPS URL (default: {DEFAULT_BASE_URL})")
    parser.add_argument("--changelog", help="Changelog markdown text")
    parser.add_argument("--changelog-file", help="Path to CHANGELOG.md (extracts latest section)")
    parser.add_argument("--force-update", action="store_true", help="Mark update as mandatory")
    parser.add_argument("--output", help="Write generated version.json to local path")
    parser.add_argument("--deploy", action="store_true", help="Deploy version.json via SSH")
    parser.add_argument("--upload-apk", action="store_true", help="Also upload --apk to remote downloads/ folder")
    parser.add_argument("--host", default=DEFAULT_HOST, help=f"SSH host alias (default: {DEFAULT_HOST})")
    parser.add_argument("--web-root", default=DEFAULT_WEB_ROOT, help=f"Remote web directory (default: {DEFAULT_WEB_ROOT})")
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    manifest, apk_path, remote_filename = build_manifest(args)
    manifest_json = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"

    if args.output:
        out_path = pathlib.Path(args.output)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(manifest_json, encoding="utf-8", newline="\n")
        print(f"Wrote {out_path}", file=sys.stderr)
    else:
        sys.stdout.write(manifest_json)

    if args.deploy:
        deploy_to_server(
            host=args.host,
            web_root=args.web_root,
            manifest_json=manifest_json,
            apk_path=apk_path,
            upload_apk=args.upload_apk,
            remote_filename=remote_filename,
        )
        print(f"Deployed version.json to {args.host}:{args.web_root}/version.json", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
