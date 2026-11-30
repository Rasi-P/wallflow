#!/usr/bin/env python3
"""Generate the public WALLFLOW Android update feed from a verified release APK."""

import argparse
import hashlib
import json
import re
import subprocess
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit

PACKAGE = "com.wallflow.capture"
MAX_APK_BYTES = 256 * 1024 * 1024


def tool(executable, *arguments):
    return subprocess.run(
        [str(executable), *map(str, arguments)], check=True, capture_output=True, text=True
    ).stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--apk-url", required=True)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--certificate", required=True, help="Permanent signing certificate SHA-256")
    parser.add_argument("--minimum-code", type=int, required=True)
    parser.add_argument("--note", action="append", default=[])
    args = parser.parse_args()

    url = urlsplit(args.apk_url)
    if (url.scheme != "https" or not url.hostname or url.username is not None or url.fragment
            or url.port == 0 or len(args.apk_url) > 4096):
        parser.error("--apk-url must be a public HTTPS APK URL")
    pin = args.certificate.replace(":", "").lower()
    if not re.fullmatch(r"[0-9a-f]{64}", pin):
        parser.error("--certificate must be a SHA-256 fingerprint")
    if not args.apk.is_file() or not 1 <= args.apk.stat().st_size <= MAX_APK_BYTES:
        parser.error("APK is missing or outside the supported size limit")
    if len(args.note) > 12 or any(not note.strip() or len(note) > 400 for note in args.note):
        parser.error("Use up to 12 release notes, each between 1 and 400 characters")

    try:
        signing = tool(args.build_tools / "apksigner", "verify", "--print-certs", args.apk)
        badging = tool(args.build_tools / "aapt", "dump", "badging", args.apk)
    except (OSError, subprocess.CalledProcessError):
        parser.error("Android build tools could not verify the APK")
    signers = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)", signing)
    if [signer.lower() for signer in signers] != [pin] or "CN=Android Debug" in signing:
        parser.error("The APK must be signed by the permanent WALLFLOW release certificate")
    metadata = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.MULTILINE)
    if not metadata or metadata[1] != PACKAGE:
        parser.error("This APK does not use the public WALLFLOW package")
    version_code = int(metadata[2])
    if not 1 <= args.minimum_code <= version_code <= 2_100_000_000:
        parser.error("Invalid APK versionCode or --minimum-code")
    if len(metadata[3]) > 48 or not re.fullmatch(r"[0-9]+(\.[0-9]+){1,3}([+-][A-Za-z0-9.-]+)?", metadata[3]):
        parser.error("Invalid APK versionName")
    with args.apk.open("rb") as apk:
        digest = hashlib.sha256()
        for block in iter(lambda: apk.read(1024 * 1024), b""):
            digest.update(block)

    manifest = {
        "appId": PACKAGE,
        "latestVersion": metadata[3],
        "versionCode": version_code,
        "minimumSupportedVersionCode": args.minimum_code,
        "apkUrl": args.apk_url,
        "sha256": digest.hexdigest(),
        "fileSize": args.apk.stat().st_size,
        "releaseNotes": args.note,
        "publishedAt": datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z"),
    }
    print(json.dumps(manifest, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
