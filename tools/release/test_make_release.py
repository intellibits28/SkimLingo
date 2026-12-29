#!/usr/bin/env python3
"""Unit tests for tools/release/make_release.py."""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import make_release  # noqa: E402


SAMPLE_CHANGELOG = """# Changelog

## Unreleased

- Release automation prep.

## 0.2.0-beta.2 - 2026-12-20

Second beta prerelease.

## 0.2.0-beta.1 - 2026-12-15

First beta prerelease.
"""


class MakeReleaseTests(unittest.TestCase):
    def test_parse_changelog_section_matches_prerelease_and_rejects_missing(self):
        date, body = make_release.parse_changelog_section(SAMPLE_CHANGELOG, "0.2.0-beta.2")
        self.assertEqual(date, "2026-12-20")
        self.assertEqual(body, "Second beta prerelease.")
        with self.assertRaises(ValueError):
            make_release.parse_changelog_section(SAMPLE_CHANGELOG, "9.9.9")

    def test_parse_unreleased_section(self):
        body = make_release.parse_unreleased_section(SAMPLE_CHANGELOG)
        self.assertIn("Release automation prep.", body)

    def test_validate_apksigner_output_accepts_release_v3_and_rejects_debug(self):
        digest = "ab" * 32
        ok = (
            "Verifies\n"
            "Verified using v3 scheme (APK Signature Scheme v3): true\n"
            "Signer #1 certificate DN: CN=SkimLingo Release, O=SkimLingo, C=MM\n"
            f"Signer #1 certificate SHA-256 digest: {digest}\n"
        )
        self.assertEqual(make_release.validate_apksigner_output(ok), digest)

        no_v3 = (
            "Verifies\n"
            "Verified using v3 scheme (APK Signature Scheme v3): false\n"
            f"Signer #1 certificate SHA-256 digest: {digest}\n"
        )
        with self.assertRaises(ValueError):
            make_release.validate_apksigner_output(no_v3)

        for marker in ("Android Debug", "SkimLingo Debug"):
            debug_out = ok.replace("SkimLingo Release", marker)
            with self.assertRaises(ValueError):
                make_release.validate_apksigner_output(debug_out)

    def test_validate_apksigner_output_parses_v3_sdk_range_uppercase_colons_and_diagnostics(self):
        digest = "ab" * 32
        colon_upper = ":".join(digest[i:i + 2].upper() for i in range(0, 64, 2))
        v3_sdk_range = (
            "Verifies\n"
            "Verified using v1 scheme (JAR signing): false\n"
            "Verified using v2 scheme (APK Signature Scheme v2): false\n"
            "Verified using v3 scheme (APK Signature Scheme v3): true\n"
            "Number of signers: 1\n"
            "Signer (minSdkVersion=28, maxSdkVersion=2147483647) certificate DN: CN=SkimLingo Release\n"
            "Signer (minSdkVersion=28, maxSdkVersion=2147483647) certificate SHA-256 digest: "
            f"{colon_upper}\n"
        )
        self.assertEqual(make_release.validate_apksigner_output(v3_sdk_range), digest)

        source_stamp_only = (
            "Verifies\n"
            "Verified using v3 scheme (APK Signature Scheme v3): true\n"
            f"SourceStamp certificate SHA-256 digest: {digest}\n"
        )
        with self.assertRaises(ValueError) as ctx:
            make_release.validate_apksigner_output(source_stamp_only)
        self.assertIn("Verified using v3 scheme (APK Signature Scheme v3): true", str(ctx.exception))

    def test_validate_apksigner_output_parses_v3_dot_prefix_from_build_tools_36(self):
        v3_digest = "4d537f5e8bf04f7c11095a1aca672965438f5c6865d552a37e0ae80f77689bd7"
        build_tools_36 = (
            "Verifies\n"
            "Verified using v1 scheme (JAR signing): false\n"
            "Verified using v2 scheme (APK Signature Scheme v2): false\n"
            "Verified using v3 scheme (APK Signature Scheme v3): true\n"
            "Verified using v3.1 scheme (APK Signature Scheme v3.1): false\n"
            "Verified using v3.2 scheme (APK Signature Scheme v3.2): false\n"
            "Verified using v4 scheme (APK Signature Scheme v4): false\n"
            "Verified for SourceStamp: false\n"
            "Number of signers: 1\n"
            "V3.0 Signer: certificate DN: CN=thant min, OU=skilingo, O=skimlingo, L=Naypyitaw, ST=Naypyitaw, C=MM\n"
            f"V3.0 Signer: certificate SHA-256 digest: {v3_digest}\n"
            "V3.0 Signer: certificate SHA-1 digest: 270bd7061e34cd06868ae1f0bb3c0e4b68f09e2d\n"
        )
        self.assertEqual(make_release.validate_apksigner_output(build_tools_36), v3_digest)
        v31 = build_tools_36.replace("V3.0 Signer:", "V3.1 Signer:")
        self.assertEqual(make_release.validate_apksigner_output(v31), v3_digest)

    def test_validate_badging_checks_skimlingo_app_id_and_version(self):
        badging = "package: name='ai.skimlingo.app' versionCode='200001' versionName='0.2.0-beta.3'\n"
        code, ver = make_release.validate_badging(badging, "0.2.0-beta.3")
        self.assertEqual((code, ver), (200001, "0.2.0-beta.3"))
        self.assertEqual(make_release.validate_badging(badging, None), (200001, "0.2.0-beta.3"))

        upstream = "package: name='ai.voxnexus.mt.demo' versionCode='100' versionName='0.1.0'\n"
        with self.assertRaises(ValueError):
            make_release.validate_badging(upstream, None)
        with self.assertRaises(ValueError):
            make_release.validate_badging(badging, "0.2.0-beta.4")

    def test_validate_permissions_allows_internet_blocks_record_audio_and_unknown(self):
        perms = (
            "package: ai.skimlingo.app\n"
            "uses-permission: name='android.permission.INTERNET'\n"
            "uses-permission: name='android.permission.FOREGROUND_SERVICE'\n"
            "uses-permission: name='android.permission.FOREGROUND_SERVICE_DATA_SYNC'\n"
            "uses-permission: name='android.permission.POST_NOTIFICATIONS'\n"
            "uses-permission: name='ai.skimlingo.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'\n"
        )
        found = make_release.validate_permissions(perms)
        self.assertEqual(len(found), 5)

        with self.assertRaises(ValueError):
            make_release.validate_permissions(perms + "uses-permission: name='android.permission.RECORD_AUDIO'\n")
        with self.assertRaises(ValueError):
            make_release.validate_permissions(perms + "uses-permission: name='android.permission.CAMERA'\n")

    def test_validate_apk_entries_enforces_arm64_only_and_no_models(self):
        valid = [
            "AndroidManifest.xml",
            "classes.dex",
            "lib/arm64-v8a/libvoxnexus_mt_jni.so",
            "lib/arm64-v8a/libllama.so",
        ]
        self.assertEqual(
            make_release.validate_apk_entries(valid),
            ["lib/arm64-v8a/libllama.so", "lib/arm64-v8a/libvoxnexus_mt_jni.so"],
        )

        with self.assertRaises(ValueError):
            make_release.validate_apk_entries(valid + ["lib/armeabi-v7a/libfoo.so"])
        with self.assertRaises(ValueError):
            make_release.validate_apk_entries(valid + ["assets/models/model.gguf"])
        with self.assertRaises(ValueError):
            make_release.validate_apk_entries(["AndroidManifest.xml", "classes.dex"])

    def test_artifact_names_checksums_and_release_notes(self):
        names = make_release.release_artifact_names("v0.2.0-beta.3")
        self.assertEqual(names["apk"], "SkimLingo-v0.2.0-beta.3-arm64-v8a-release.apk")
        self.assertEqual(names["sbom"], "SkimLingo-v0.2.0-beta.3.cdx.json")
        self.assertEqual(names["symbols"], "SkimLingo-v0.2.0-beta.3-symbols.zip")
        self.assertEqual(names["checksums"], "SHA256SUMS.txt")

        sums = make_release.format_sha256sums([
            ("0" * 64, names["apk"]),
            ("f" * 64, names["sbom"]),
        ])
        self.assertEqual(sums, f"{'0' * 64}  {names['apk']}\n{'f' * 64}  {names['sbom']}\n")

        notes = make_release.render_release_notes(
            notes="Release body.",
            names=names,
            size_mb=42.5,
            version="0.2.0-beta.3",
            version_code=200001,
            date="2026-12-29",
            pretty_cert="AA:BB",
            tag="v0.2.0-beta.3",
        )
        self.assertIn("minSdk 28", notes)
        self.assertIn("arm64-v8a", notes)
        self.assertIn('android:allowBackup="false"', notes)
        self.assertIn("SHA256SUMS.txt", notes)
        self.assertIn("intellibits28/SkimLingo", notes)


if __name__ == "__main__":
    unittest.main()
