#!/usr/bin/env python3
"""Software bill of materials (CycloneDX 1.6 JSON) of the release APK, and the license check.

Inputs: the Maven modules of the release build (./gradlew :app:releaseDependencies), the Gradle cache for their
artifacts and POMs (POMs that Gradle did not need are downloaded from Google Maven or Maven Central), the engine
submodule, and optionally the APK itself. Only the Python standard library is used.

The check fails when
  - a Maven module has no license, or one that is not Apache-2.0 (any other license needs its notice bundled and
    this script's tables updated, after review);
  - the APK contains a native library, a font or an asset that no component of the SBOM accounts for;
  - a license text in licenses/ is missing from the APK, or the APK bundles a model without --allow-model.

  ./gradlew :app:assembleRelease :app:releaseDependencies -PvoxnexusMt.model=
  python tools/release/sbom.py --apk app/build/outputs/apk/release/app-release-unsigned.apk --check
  python tools/release/sbom.py --apk <apk> --out voxnexus-mt-android-v0.1.0.cdx.json
"""

import argparse
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEPS = ROOT / "app/build/outputs/sbom/release-dependencies.txt"
POM_CACHE = ROOT / "app/build/outputs/sbom/poms"
# where POMs come from when Gradle did not download them (modules with Gradle module metadata)
REPOSITORIES = [
    "https://dl.google.com/dl/android/maven2",
    "https://maven-central.storage-download.googleapis.com/maven2",
    "https://repo.maven.apache.org/maven2",
    "https://repo1.maven.org/maven2",
]
APP_ID = "ai.skimlingo.app"
REPO = "intellibits28/SkimLingo"
ENGINE_REPO = "VoxNexusAI/voxnexus-mt.cpp"

# Licenses a Maven module may have without a review: the APK bundles their full text.
MAVEN_ALLOWED = {"Apache-2.0"}

# What the APK contains besides Maven modules. Each entry is reviewed by hand; "files" are the APK paths it accounts
# for (regular expressions).
ENGINE_PARTS = [
    # code inside voxnexus-mt.cpp that comes from other projects: licenses/ggml-third-party.txt
    {"name": "YaRN", "url": "https://github.com/jquesnelle/yarn", "license": "MIT",
     "copyright": "Copyright (c) 2023 Jeffrey Quesnelle and Bowen Peng"},
    {"name": "ggllm.cpp", "url": "https://github.com/cmp-nct/ggllm.cpp", "license": "MIT",
     "copyright": "Copyright (c) 2023 https://github.com/cmp-nct"},
    {"name": "FP16", "url": "https://github.com/Maratyszcza/FP16", "license": "MIT",
     "copyright": "Copyright (c) 2017 Facebook Inc., Copyright (c) 2017 Georgia Institute of Technology, "
                  "Copyright 2019 Google LLC"},
    {"name": "Arm Optimized Routines", "url": "https://github.com/ARM-software/optimized-routines",
     "license": "MIT OR Apache-2.0 WITH LLVM-exception", "copyright": "Copyright (c) 1999-2022, Arm Limited."},
    {"name": "OpenVINO", "url": "https://github.com/openvinotoolkit/openvino", "license": "Apache-2.0",
     "copyright": "Copyright (C) 2018-2026 Intel Corporation"},
]
LICENSE_TEXTS = {
    # SPDX expression -> file in the APK's assets/licenses/ that holds the text
    "MIT": "voxnexus-mt-android.txt",
    "Apache-2.0": "Apache-2.0.txt",
    "Apache-2.0 WITH LLVM-exception": "LLVM-Apache-2.0-with-LLVM-exceptions.txt",
    "MIT OR Apache-2.0 WITH LLVM-exception": "ggml-third-party.txt",
    "OFL-1.1": "NotoSerifCJK-OFL.txt",
}
# APK paths that belong to the app itself or to the Android build, not to a third-party component
APP_FILES = [
    r"AndroidManifest\.xml", r"classes\d*\.dex", r"resources\.arsc", r"res/.*\.(xml|png|webp)",
    r"lib/arm64-v8a/libvoxnexus_mt_jni\.so", r"assets/licenses/.*",
    r"assets/dexopt/.*", r"assets/cloud/.*",
    r"META-INF/.*", r"kotlin/.*\.kotlin_builtins", r"DebugProbesKt\.bin", r"[^/]+\.properties",
    r"kotlin-tooling-metadata\.json",
]


def fail(msg):
    sys.exit(f"sbom: {msg}")


def gradle_cache():
    return Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"


def module_dir(group, name, version):
    return gradle_cache() / group / name / version


def find(group, name, version, ext):
    hits = sorted(module_dir(group, name, version).glob(f"*/{name}-{version}.{ext}"))
    return hits[0] if hits else None


def artifact(group, name, version):
    """The aar or jar that the module contributes at run time, or None (platforms, Kotlin multiplatform roots).

    Kotlin multiplatform modules name their files in Gradle module metadata (androidx.compose.ui:ui-android:1.10.0
    ships ui.aar), and their root modules only point to the platform module ("available-at").
    """
    hit = find(group, name, version, "aar") or find(group, name, version, "jar")
    if hit:
        return hit
    root = False
    for meta in sorted(module_dir(group, name, version).glob(f"*/{name}-{version}.module")):
        for variant in json.loads(meta.read_text()).get("variants", []):
            attrs = variant.get("attributes", {})
            if (attrs.get("org.gradle.usage") != "java-runtime"
                    or attrs.get("org.gradle.category", "library") != "library"
                    or attrs.get("org.jetbrains.kotlin.platform.type", "androidJvm") not in ("androidJvm", "jvm")):
                continue
            if "available-at" in variant:
                root = True
                continue
            for f in variant.get("files", []):
                hits = sorted(module_dir(group, name, version).glob(f"*/{f['name']}"))
                if hits:
                    return hits[0]
    if root:
        return None
    # the module metadata is not always kept in the cache (navigationevent-android 1.0.1 ships navigationevent.aar)
    hits = sorted(p for p in module_dir(group, name, version).glob("*/*")
                  if p.suffix in (".aar", ".jar") and not re.search(r"-(sources|javadoc|samples-sources|metadata)", p.name))
    return hits[0] if len(hits) == 1 else None


def pom(group, name, version):
    hit = find(group, name, version, "pom")
    if hit:
        return hit
    local = POM_CACHE / group / f"{name}-{version}.pom"
    if not local.is_file():
        path = f"{group.replace('.', '/')}/{name}/{version}/{name}-{version}.pom"
        headers = {"User-Agent": f"SkimLingo-sbom/1.0 (+https://github.com/{REPO})"}
        for repo in REPOSITORIES:
            fetched = None
            for attempt in range(2):
                try:
                    req = urllib.request.Request(f"{repo}/{path}", headers=headers)
                    with urllib.request.urlopen(req, timeout=30) as r:
                        data = r.read()
                    if data.lstrip().startswith(b"<"):
                        fetched = data
                        break
                except urllib.error.HTTPError as e:
                    if e.code == 404:
                        break
                    if attempt == 0:
                        time.sleep(0.5)
                except OSError:
                    if attempt == 0:
                        time.sleep(0.5)
            if fetched is not None:
                local.parent.mkdir(parents=True, exist_ok=True)
                local.write_bytes(fetched)
                break
    return local if local.is_file() else None


def pom_licenses(group, name, version, depth=0):
    path = pom(group, name, version)
    if path is None or depth > 5:
        return []
    root = ET.parse(path).getroot()
    ns = {"m": root.tag[1:].split("}")[0]} if root.tag.startswith("{") else {"m": ""}
    q = (lambda p: "/".join(f"m:{x}" for x in p.split("/"))) if ns["m"] else (lambda p: p)
    found = [(e.findtext(q("name"), "", ns), e.findtext(q("url"), "", ns)) for e in root.findall(q("licenses/license"), ns)]
    if found:
        return found
    parent = root.find(q("parent"), ns)
    if parent is not None:
        return pom_licenses(parent.findtext(q("groupId"), "", ns), parent.findtext(q("artifactId"), "", ns),
                            parent.findtext(q("version"), "", ns), depth + 1)
    return []


def spdx(name, url):
    text = f"{name} {url}".lower()
    if "apache" in text and "2.0" in text:
        return "Apache-2.0"
    if re.search(r"\bmit\b", text):
        return "MIT"
    return None


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def git(*args):
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()


def font_version(path):
    """nameID 5 (version string) of an OpenType font, e.g. "2.003"."""
    data = Path(path).read_bytes()
    num_tables = struct.unpack(">H", data[4:6])[0]
    for i in range(num_tables):
        tag, _, offset, _ = struct.unpack(">4sIII", data[12 + 16 * i: 28 + 16 * i])
        if tag != b"name":
            continue
        _, count, strings = struct.unpack(">HHH", data[offset: offset + 6])
        for j in range(count):
            pid, _, _, nid, length, off = struct.unpack(">6H", data[offset + 6 + 12 * j: offset + 18 + 12 * j])
            if nid == 5 and pid == 3:
                s = data[offset + strings + off: offset + strings + off + length].decode("utf-16-be")
                m = re.search(r"(\d+\.\d+)", s)
                return m.group(1) if m else s
    return None


def lic(expr):
    return [{"license": {"id": expr}}] if re.fullmatch(r"[\w.\-]+", expr) else [{"expression": expr}]


def maven_components(deps_file, problems):
    comps = []
    for line in Path(deps_file).read_text().split():
        group, name, version = line.split(":")
        artifact_file = artifact(group, name, version)
        if artifact_file is None:
            continue    # platforms (BOMs) and Kotlin multiplatform root modules ship no code
        names = pom_licenses(group, name, version)
        ids = sorted({spdx(n, u) for n, u in names} - {None})
        if not ids:
            problems.append(f"{line}: no recognised license in its POM ({names or 'none'})")
        for i in ids:
            if i not in MAVEN_ALLOWED:
                problems.append(f"{line}: license {i} needs a review (bundle its notice, update sbom.py)")
        purl = f"pkg:maven/{group}/{name}@{version}" + ("?type=aar" if artifact_file.suffix == ".aar" else "")
        comps.append({
            "type": "library", "bom-ref": purl, "group": group, "name": name, "version": version, "purl": purl,
            "licenses": [x for i in ids for x in lic(i)],
            "hashes": [{"alg": "SHA-256", "content": sha256(artifact_file)}],
        })
    return comps


def other_components():
    engine_commit = git("ls-tree", "HEAD", "third_party/voxnexus-mt.cpp").split()[2]
    header = (ROOT / "third_party/voxnexus-mt.cpp/tools/voxnexus-mt/voxnexus-mt.h").read_text()
    engine_version = re.search(r'#define VOXNEXUS_MT_VERSION "([^"]+)"', header).group(1)
    ndk = re.search(r'ndkVersion = "([^"]+)"', (ROOT / "app/build.gradle.kts").read_text()).group(1)
    font = ROOT / "app/src/main/res/font/song_serif.otf"
    myanmar_font = ROOT / "app/src/main/assets/fonts/epub/NotoSansMyanmar-Regular.otf"
    engine = {
        "type": "library", "bom-ref": "voxnexus-mt.cpp", "name": "voxnexus-mt.cpp", "version": engine_version,
        "description": "Translation engine, a downstream of llama.cpp and ggml; built from source",
        "licenses": lic("MIT"), "copyright": "Copyright (c) 2023-2026 The ggml authors, Copyright (c) 2026 VoxNexus",
        "purl": f"pkg:github/{ENGINE_REPO}@{engine_commit}",
        "externalReferences": [{"type": "vcs", "url": f"https://github.com/{ENGINE_REPO}"}],
        "components": [{
            "type": "library", "bom-ref": f"voxnexus-mt.cpp/{p['name']}", "name": p["name"],
            "licenses": lic(p["license"]), "copyright": p["copyright"],
            "externalReferences": [{"type": "vcs", "url": p["url"]}],
        } for p in ENGINE_PARTS],
        "files": [r"lib/arm64-v8a/lib(voxnexus-mt|llama|ggml|ggml-base|ggml-cpu-android_[\w.]+)\.so"],
    }
    return [
        engine,
        {"type": "library", "bom-ref": "libc++", "name": "LLVM libc++ (libc++_shared.so)", "version": f"NDK {ndk}",
         "licenses": lic("Apache-2.0 WITH LLVM-exception"), "files": [r"lib/arm64-v8a/libc\+\+_shared\.so"]},
        {"type": "library", "bom-ref": "noto-serif-cjk", "name": "Noto Serif CJK SC (subset)",
         "version": font_version(font), "licenses": lic("OFL-1.1"),
         "copyright": "Copyright 2017-2024 Adobe (http://www.adobe.com/), with Reserved Font Name 'Source'",
         "externalReferences": [{"type": "vcs", "url": "https://github.com/notofonts/noto-cjk"}],
         "hashes": [{"alg": "SHA-256", "content": sha256(font)}], "files": [r"res/font/song_serif\.otf"],
         "file_hashes": [sha256(font)]},    # release builds shorten resource names (res/vb.otf)
        {"type": "library", "bom-ref": "noto-sans-myanmar", "name": "Noto Sans Myanmar Regular",
         "version": font_version(myanmar_font), "licenses": lic("OFL-1.1"),
         "copyright": "Copyright 2015 Google Inc. All Rights Reserved.",
         "externalReferences": [{"type": "vcs", "url": "https://github.com/notofonts/myanmar"}],
         "hashes": [{"alg": "SHA-256", "content": sha256(myanmar_font)}],
         "files": [r"assets/fonts/epub/NotoSansMyanmar-Regular\.otf"],
         "file_hashes": [sha256(myanmar_font)]},
        {"type": "library", "bom-ref": "material-icons", "name": "Material Icons (6 outlined icons, vector drawables)",
         "licenses": lic("Apache-2.0"),
         "externalReferences": [{"type": "vcs", "url": "https://github.com/google/material-design-icons"}]},
    ]


# native libraries and resources that Maven modules ship
MAVEN_FILES = {"androidx.graphics:graphics-path": [r"lib/arm64-v8a/libandroidx\.graphics\.path\.so"]}


def check_apk(apk, comps, allow_model, problems):
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
    patterns = list(APP_FILES)
    hashes = set()
    for c in comps:
        patterns += c.pop("files", [])
        patterns += MAVEN_FILES.get(f"{c.get('group')}:{c['name']}", [])
        hashes |= set(c.pop("file_hashes", []))
    if allow_model:
        patterns += [r"assets/models/.*"]
    for n in names:
        if n.endswith("/"):
            continue
        if any(re.fullmatch(p, n) for p in patterns):
            continue
        with zipfile.ZipFile(apk) as z:
            digest = hashlib.sha256(z.read(n)).hexdigest()
        if digest not in hashes:
            problems.append(f"{apk.name}: {n} is not accounted for by any component")
    bundled = {n.split("/", 2)[2] for n in names if n.startswith("assets/licenses/")}
    expected = {p.name for p in (ROOT / "licenses").glob("*.txt")} | {"voxnexus-mt-android.txt", "voxnexus-mt-cpp.txt"}
    expected |= set(LICENSE_TEXTS.values())
    for f in sorted(expected - bundled):
        problems.append(f"{apk.name}: assets/licenses/{f} is missing")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--deps", type=Path, default=DEPS, help="output of ./gradlew :app:releaseDependencies")
    ap.add_argument("--apk", type=Path, help="release APK to check and describe")
    ap.add_argument("--version", help="app version (default: git describe)")
    ap.add_argument("--out", type=Path, help="write the SBOM here")
    ap.add_argument("--check", action="store_true", help="fail on license or content problems")
    ap.add_argument("--allow-model", action="store_true", help="the APK may bundle a model (never for a release)")
    ap.add_argument("--bom-version", type=int, default=1, help="CycloneDX BOM version: 1, plus one for every correction")
    args = ap.parse_args()
    if not args.deps.is_file():
        fail(f"{args.deps} not found: run ./gradlew :app:releaseDependencies first")

    problems = []
    maven = maven_components(args.deps, problems)
    others = other_components()
    if args.apk:
        check_apk(args.apk, maven + others, args.allow_model, problems)
    else:
        for c in others:
            c.pop("files", None)
            c.pop("file_hashes", None)

    used = {e for c in maven + others for x in c.get("licenses", []) for e in [x.get("expression") or x["license"]["id"]]}
    used |= {p["license"] for p in ENGINE_PARTS}
    for expr in sorted(used - set(LICENSE_TEXTS)):
        problems.append(f"license {expr} has no bundled text (LICENSE_TEXTS)")

    describe = git("describe", "--tags", "--match", "v[0-9]*.[0-9]*.[0-9]*", "--always", "--dirty")
    version = args.version or describe.removeprefix("v")
    commit = git("rev-parse", "HEAD")
    when = git("show", "-s", "--format=%cI", "HEAD")
    app = {
        "type": "application", "bom-ref": APP_ID, "name": "SkimLingo", "version": version,
        "licenses": lic("MIT"), "purl": f"pkg:github/{REPO}@{commit}",
        "externalReferences": [{"type": "vcs", "url": f"https://github.com/{REPO}"}],
    }
    if args.apk:
        app["hashes"] = [{"alg": "SHA-256", "content": sha256(args.apk)}]
    comps = sorted(maven, key=lambda c: c["bom-ref"]) + others
    bom = {
        "bomFormat": "CycloneDX", "specVersion": "1.6",
        "serialNumber": f"urn:uuid:{uuid.uuid5(uuid.NAMESPACE_URL, f'https://github.com/{REPO}@{commit}/{version}')}",
        "version": args.bom_version,
        "metadata": {
            "timestamp": when,
            "tools": {"components": [{"type": "application", "name": "tools/release/sbom.py"}]},
            "component": app,
        },
        "components": comps,
        "dependencies": [{"ref": APP_ID, "dependsOn": [c["bom-ref"] for c in comps]}],
    }
    if args.out:
        args.out.write_text(json.dumps(bom, indent=1, ensure_ascii=True) + "\n")
        print(f"{args.out}: {len(comps)} components ({len(maven)} Maven modules)")
    for p in problems:
        print(f"PROBLEM {p}", file=sys.stderr)
    if args.check:
        if problems:
            fail(f"{len(problems)} problem(s)")
        print(f"license check passed: {len(maven)} Maven modules, {len(others)} other components"
              + (f", every file of {args.apk.name} accounted for" if args.apk else ""))


if __name__ == "__main__":
    main()
