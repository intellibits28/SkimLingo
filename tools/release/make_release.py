#!/usr/bin/env python3
"""Builds, verifies, and packages signed SkimLingo arm64-v8a release files in build/release/<tag>/.

  SkimLingo-<tag>-arm64-v8a-release.apk   signed arm64-v8a release APK, without a bundled GGUF model
  SkimLingo-<tag>.cdx.json                SBOM (CycloneDX 1.6, tools/release/sbom.py)
  SkimLingo-<tag>-symbols.zip             unstripped native libraries and R8 mapping.txt
  SHA256SUMS.txt                          SHA-256 checksums of the release files above
  release-notes.md                        CHANGELOG section, requirements, and upgrade notes

Requires release signing credentials (keystore.properties or VNMT_KEYSTORE_* env vars) and the
Android SDK from local.properties or ANDROID_HOME. Publishing remains a manual step after device
verification; do not invoke Gradle release assembly directly inside Termux.
"""

import argparse
import datetime
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "app/build"
REPO = "intellibits28/SkimLingo"
APP_ID = "ai.skimlingo.app"
ARTIFACT_PREFIX = "SkimLingo"
REQUIRED_ABI = "arm64-v8a"
MIN_SDK = 28
MODEL_GGUF = "https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF"

ALLOWED_PERMISSIONS = frozenset({
    f"{APP_ID}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    "android.permission.INTERNET",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
    "android.permission.POST_NOTIFICATIONS",
})
FORBIDDEN_PERMISSIONS = frozenset({"android.permission.RECORD_AUDIO"})
DEBUG_SIGNER_MARKERS = ("Android Debug", "SkimLingo Debug")
TAG_RE = re.compile(r"^v[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$")
SIGNER_SHA256_RE = re.compile(
    r"^[ \t]*(?:V[0-9]+(?:\.[0-9]+)?[ \t]+)?Signer\b[^\r\n]*\bcertificate[ \t]+SHA-256[ \t]+digest:\s*"
    r"([0-9a-fA-F]{2}(?::?[0-9a-fA-F]{2}){31})[ \t]*$",
    re.M | re.I,
)


def fail(msg):
    sys.exit(f"make_release: {msg}")


def run(*cmd, **kw):
    return subprocess.run(
        [str(c) for c in cmd],
        cwd=ROOT,
        check=True,
        capture_output=True,
        text=True,
        **kw,
    ).stdout


def sdk_dir():
    props = ROOT / "local.properties"
    if props.is_file():
        m = re.search(r"^sdk\.dir=(.+)$", props.read_text(), re.M)
        if m:
            return Path(m.group(1).strip())
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(var):
            return Path(os.environ[var])
    fail("Android SDK not found (local.properties sdk.dir or ANDROID_HOME)")


def parse_changelog_section(text, version):
    m = re.search(
        rf"^## {re.escape(version)} - (\d{{4}}-\d{{2}}-\d{{2}})\n(.*?)(?=^## |\Z)",
        text,
        re.M | re.S,
    )
    if not m:
        raise ValueError(f"CHANGELOG.md has no section '## {version} - YYYY-MM-DD'")
    return m.group(1), m.group(2).strip()


def parse_unreleased_section(text):
    m = re.search(r"^## Unreleased\n(.*?)(?=^## |\Z)", text, re.M | re.S)
    if not m:
        raise ValueError("CHANGELOG.md has no '## Unreleased' section")
    return m.group(1).strip()


def validate_apksigner_output(certs_output):
    if not certs_output.startswith("Verifies") or "(APK Signature Scheme v3): true" not in certs_output:
        raise ValueError("the APK has no valid APK Signature Scheme v3 signature")
    for marker in DEBUG_SIGNER_MARKERS:
        if marker in certs_output:
            raise ValueError(f"the APK is signed with a debug key ({marker})")
    match = SIGNER_SHA256_RE.search(certs_output)
    if not match:
        lines = [line.strip() for line in certs_output.splitlines() if line.strip()][:12]
        sample = " | ".join(lines) if lines else "<empty>"
        raise ValueError(
            f"could not find Signer certificate SHA-256 digest in apksigner output ({sample})"
        )
    return match.group(1).replace(":", "").lower()


def validate_badging(badging_output, expected_version):
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging_output)
    if not m:
        raise ValueError("could not parse package badging from aapt2 output")
    pkg, code_str, ver_name = m.group(1), m.group(2), m.group(3)
    if pkg != APP_ID:
        raise ValueError(f"APK package is {pkg}, expected {APP_ID}")
    if expected_version and ver_name != expected_version:
        raise ValueError(f"APK versionName is {ver_name}, expected {expected_version}")
    return int(code_str), ver_name


def validate_permissions(permissions_output):
    found = re.findall(r"^uses-permission: name='([^']+)'", permissions_output, re.M)
    for perm in found:
        if perm in FORBIDDEN_PERMISSIONS:
            raise ValueError(f"the APK requests forbidden permission {perm}")
        if perm not in ALLOWED_PERMISSIONS:
            raise ValueError(f"the APK requests unexpected permission {perm}")
    return found


def validate_apk_entries(entry_names):
    for name in entry_names:
        if name.lower().endswith(".gguf"):
            raise ValueError(f"the APK bundles a GGUF model ({name}); release builds must not")
        if name.startswith("assets/models/"):
            raise ValueError(f"the APK bundles a model asset ({name}); release builds must not")
        if name.startswith("assets/asr/"):
            raise ValueError(f"the APK bundles a speech asset ({name}); release builds must not")

    so_entries = [name for name in entry_names if name.startswith("lib/") and name.endswith(".so")]
    if not so_entries:
        raise ValueError("the APK contains no native libraries under lib/")
    non_required = [name for name in so_entries if not name.startswith(f"lib/{REQUIRED_ABI}/")]
    if non_required:
        raise ValueError(f"the APK contains non-{REQUIRED_ABI} native libraries: {non_required[0]}")
    return sorted(so_entries)


def release_artifact_names(tag):
    return {
        "apk": f"{ARTIFACT_PREFIX}-{tag}-{REQUIRED_ABI}-release.apk",
        "sbom": f"{ARTIFACT_PREFIX}-{tag}.cdx.json",
        "symbols": f"{ARTIFACT_PREFIX}-{tag}-symbols.zip",
        "checksums": "SHA256SUMS.txt",
        "notes": "release-notes.md",
    }


def format_sha256sums(entries):
    return "".join(f"{digest}  {filename}\n" for digest, filename in entries)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def check_apk(apk, expected_version, sdk):
    """Verify v3 release cert, package, permissions, no model, arm64-v8a-only libs, and 16 KB alignment."""
    tools = sorted((sdk / "build-tools").iterdir(), key=lambda p: [int(x) for x in re.findall(r"\d+", p.name)])[-1]
    certs = run(tools / "apksigner", "verify", "--print-certs", "--verbose", apk)
    try:
        cert = validate_apksigner_output(certs)
        badging = run(tools / "aapt2", "dump", "badging", apk)
        version_code, version_name = validate_badging(badging, expected_version)
        permissions = run(tools / "aapt2", "dump", "permissions", apk)
        validate_permissions(permissions)
        with zipfile.ZipFile(apk) as z:
            so_entries = validate_apk_entries(z.namelist())
            ndk = sorted((sdk / "ndk").iterdir())[-1]
            readelf = next((ndk / "toolchains/llvm/prebuilt").glob("*/bin/llvm-readelf"))
            with tempfile.TemporaryDirectory() as tmpdir:
                tmp_path = Path(tmpdir)
                for entry in so_entries:
                    extracted = Path(z.extract(entry, tmp_path))
                    aligns = re.findall(r"^\s+LOAD\s.*\s(0x[0-9a-f]+)$", run(readelf, "-lW", extracted), re.M)
                    if not aligns or any(int(a, 16) < 0x4000 for a in aligns):
                        raise ValueError(f"{entry} is not aligned to 16 KB pages ({aligns})")
    except ValueError as exc:
        fail(str(exc))
    return version_code, version_name, cert


def render_release_notes(notes, names, size_mb, version, version_code, date, pretty_cert, tag):
    apk_name = names["apk"]
    sbom_name = names["sbom"]
    symbols_name = names["symbols"]
    sums_name = names["checksums"]
    return f"""{notes}

## Download

- `{apk_name}` ({size_mb:.1f} MB): `arm64-v8a` Android phones running Android 9 (`minSdk {MIN_SDK}`) or later.
  No `.gguf` model is bundled: download `VoxNexus-MT-0.6B-Q4_0.gguf` from
  [voxnexusai/VoxNexus-MT-0.6B-GGUF]({MODEL_GGUF}) (accept the repository license first) and import it inside
  the app under Import model (see [README](https://github.com/{REPO}#requirements--model-import)).
- `{sbom_name}`: software bill of materials (CycloneDX 1.6) listing every component and license.
- `{symbols_name}`: unstripped `arm64-v8a` native libraries and R8 `mapping.txt` for crash symbolication.
- `{sums_name}`: SHA-256 checksums for all release files above.

## Upgrade & Verification Notes

- Version `{version}` (`versionCode {version_code}`), packaged `{date}` (`{REQUIRED_ABI}`).
- Signing certificate SHA-256:
  `{pretty_cert}`
- **Upgrading from persistent-debug beta builds (`v0.2.0-beta.1` / `v0.2.0-beta.2`):** Those beta APKs were signed
  with `CN=SkimLingo Debug`. Android rejects cross-key updates, so installing a release-signed APK requires
  uninstalling the beta APK first. Because `android:allowBackup="false"`, uninstalling deletes Room translation jobs,
  cached segments, custom skills, Cloud settings/keys, and the app-private GGUF copy.
- Verify downloads with `sha256sum -c {sums_name}` and `apksigner verify --print-certs {apk_name}`.

Local translation runs offline using your imported model; optional Cloud Mode uses `android.permission.INTERNET`
only for endpoints and API keys you configure explicitly. See
[PRIVACY.md](https://github.com/{REPO}/blob/{tag}/PRIVACY.md),
[LICENSE](https://github.com/{REPO}/blob/{tag}/LICENSE) (MIT), and
[NOTICE](https://github.com/{REPO}/blob/{tag}/NOTICE). Model weights remain governed by the
[VoxNexus MT Community License 1.0]({MODEL_GGUF}/blob/main/LICENSE) and the
[Gemma Terms of Use](https://gemma.ai/resources/terms/).
"""


def resolve_tag_and_version(args):
    if args.tag:
        tag = args.tag.strip()
        if not TAG_RE.fullmatch(tag):
            fail(f"invalid tag '{tag}': expected vX.Y.Z or vX.Y.Z-suffix")
        return tag, tag[1:]
    if args.allow_untagged or args.allow_dirty:
        tag = run("git", "describe", "--tags", "--match", "v[0-9]*.[0-9]*.[0-9]*", "--always").strip()
        return tag, tag.removeprefix("v")
    tag = run("git", "describe", "--tags", "--exact-match", "--match", "v[0-9]*.[0-9]*.[0-9]*", "HEAD").strip()
    return tag, tag[1:]


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--allow-dirty", action="store_true", help="allow uncommitted changes (testing only)")
    ap.add_argument("--allow-untagged", action="store_true", help="allow packaging a non-tagged commit")
    ap.add_argument("--skip-build", action="store_true", help="skip Gradle build and use --apk")
    ap.add_argument(
        "--apk",
        type=Path,
        default=APP / "outputs/apk/release/app-release.apk",
        help="prebuilt signed release APK (used with --skip-build)",
    )
    ap.add_argument("--tag", help="explicit release tag label (vX.Y.Z or vX.Y.Z-suffix)")
    ap.add_argument("--out-dir", type=Path, help="output directory (default: build/release/<tag>)")
    args = ap.parse_args()

    if run("git", "status", "--porcelain") and not args.allow_dirty:
        fail("the checkout has uncommitted changes")

    tag, version = resolve_tag_and_version(args)
    changelog_text = (ROOT / "CHANGELOG.md").read_text()
    try:
        date, notes = parse_changelog_section(changelog_text, version)
    except ValueError as exc:
        if not (args.allow_untagged or args.allow_dirty):
            fail(str(exc))
        date = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
        try:
            notes = parse_unreleased_section(changelog_text)
        except ValueError as unreleased_exc:
            fail(str(unreleased_exc))

    if not args.skip_build:
        if not (ROOT / "keystore.properties").exists() and not os.environ.get("VNMT_KEYSTORE_FILE"):
            fail("no release signing key (keystore.properties or VNMT_KEYSTORE_FILE)")
        print(f"building {tag} ...", flush=True)
        subprocess.run(
            [
                str(ROOT / "gradlew"),
                "--no-daemon",
                "-q",
                ":app:assembleRelease",
                ":app:releaseDependencies",
                "-PvoxnexusMt.model=",
            ],
            cwd=ROOT,
            check=True,
        )

    built = args.apk if args.apk.is_absolute() else (ROOT / args.apk)
    if not built.is_file():
        fail(f"{built} not found: ensure release signing credentials are configured or pass --apk")

    sdk = sdk_dir()
    expected_version = None if (args.allow_untagged or args.allow_dirty) else version
    version_code, apk_version_name, cert = check_apk(built, expected_version, sdk)

    out = args.out_dir if args.out_dir else (ROOT / "build/release" / tag)
    if not out.is_absolute():
        out = ROOT / out
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)

    names = release_artifact_names(tag)
    apk = out / names["apk"]
    shutil.copy2(built, apk)

    sbom = out / names["sbom"]
    subprocess.run(
        [
            sys.executable,
            str(ROOT / "tools/release/sbom.py"),
            "--apk",
            str(apk),
            "--check",
            "--version",
            apk_version_name,
            "--out",
            str(sbom),
        ],
        cwd=ROOT,
        check=True,
    )

    symbols = out / names["symbols"]
    native_root = APP / "intermediates/merged_native_libs/release"
    seen_so = {}
    for so in sorted(native_root.rglob(f"lib/{REQUIRED_ABI}/*.so")):
        seen_so.setdefault(so.name, so)
    so_files = [seen_so[name] for name in sorted(seen_so)]
    if not so_files:
        fail(f"no unstripped {REQUIRED_ABI} .so files found under {native_root}")
    mapping = APP / "outputs/mapping/release/mapping.txt"
    if not mapping.is_file():
        fail(f"R8 mapping file not found at {mapping}")
    with zipfile.ZipFile(symbols, "w", zipfile.ZIP_DEFLATED) as z:
        for so in so_files:
            z.write(so, f"lib/{REQUIRED_ABI}/{so.name}")
        z.write(mapping, "mapping.txt")

    files = [apk, sbom, symbols]
    sums_text = format_sha256sums([(sha256(f), f.name) for f in files])
    (out / names["checksums"]).write_text(sums_text)

    pretty = ":".join(cert[i:i + 2] for i in range(0, 64, 2)).upper()
    size_mb = apk.stat().st_size / 1e6
    (out / names["notes"]).write_text(
        render_release_notes(notes, names, size_mb, apk_version_name, version_code, date, pretty, tag)
    )

    print(f"\n{out}:")
    for f in sorted(out.iterdir()):
        print(f"  {f.stat().st_size:>12,}  {f.name}")
    print(f"\nsigning certificate SHA-256 {pretty}")
    try:
        rel_out = out.relative_to(ROOT)
        rel_files = [str(f.relative_to(ROOT)) for f in files + [out / names["checksums"]]]
    except ValueError:
        rel_out = out
        rel_files = [str(f) for f in files + [out / names["checksums"]]]
    print(
        "publish (after Xiaomi Mi 11 Lite 5G NE R8 device verification):\n"
        f"  gh release create {tag} --repo {REPO} --title 'SkimLingo {tag}' "
        f"--notes-file {rel_out}/{names['notes']} \\\n    " + " ".join(rel_files)
    )


if __name__ == "__main__":
    main()
