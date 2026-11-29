#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""
Fast, zero-Gradle reproducible Android APK builder for Odin3 Color Manager (奥丁3色彩管家).
Uses OpenJDK 17 + Android SDK build-tools (aapt2, d8, zipalign, apksigner).
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from version import APP_VERSION, VERSION_CODE  # noqa: E402

TOOLCHAIN_CANDIDATES = [
    ROOT / ".toolchain",
    ROOT.parent / "Fit8E-ColorTuner" / ".toolchain",
]
APP_DIR = ROOT / "app"
TESTS_DIR = ROOT / "tests"
BUILD_DIR = ROOT / "build"
RELEASE_DIR = ROOT / "release"
APK_NAME = f"Odin3-ColorManager-v{APP_VERSION}.apk"


def find_jdk_bin() -> Path:
    exe = "javac.exe" if os.name == "nt" else "javac"
    for tc in TOOLCHAIN_CANDIDATES:
        if tc.is_dir():
            for cand in sorted(tc.glob("jdk*/bin")):
                if (cand / exe).is_file():
                    return cand
    env_home = os.environ.get("JAVA_HOME")
    if env_home:
        p = Path(env_home) / "bin"
        if (p / exe).is_file():
            return p
    which = shutil.which("javac")
    if which:
        return Path(which).resolve().parent
    raise FileNotFoundError("JDK 17+ not found in .toolchain/jdk*, JAVA_HOME, or PATH")


def _version_key(name: str) -> tuple[int, ...]:
    nums = [int(x) for x in re.findall(r"\d+", name)]
    return tuple(nums) if nums else (0,)


def find_sdk() -> tuple[Path, Path]:
    candidates: list[Path] = []
    for tc in TOOLCHAIN_CANDIDATES:
        if (tc / "sdk").is_dir():
            candidates.append(tc / "sdk")
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        v = os.environ.get(env_key)
        if v:
            candidates.append(Path(v))
    for sdk in candidates:
        platforms_dir = sdk / "platforms"
        bt_dir = sdk / "build-tools"
        if not platforms_dir.is_dir() or not bt_dir.is_dir():
            continue
        preferred_jar = platforms_dir / "android-35" / "android.jar"
        if preferred_jar.is_file():
            jar = preferred_jar
        else:
            plats = [p for p in platforms_dir.glob("android-*") if (p / "android.jar").is_file()]
            if not plats:
                continue
            plats.sort(key=lambda p: _version_key(p.name))
            jar = plats[-1] / "android.jar"
        bts = [p for p in bt_dir.iterdir() if p.is_dir()]
        if not bts:
            continue
        bts.sort(key=lambda p: _version_key(p.name))
        return jar, bts[-1]
    raise FileNotFoundError("Android SDK platforms/build-tools not found in .toolchain/sdk or ANDROID_HOME")


def rel(p: Path) -> str:
    """Return relative path from ROOT (stays pure ASCII on Windows even for sibling .toolchain)."""
    try:
        return os.path.relpath(p, ROOT)
    except ValueError:
        return str(p)


def run(cmd: list[str], env: dict[str, str]) -> None:
    print(">>", " ".join(str(x) for x in cmd))
    res = subprocess.run(cmd, env=env, cwd=str(ROOT))
    if res.returncode != 0:
        sys.exit(res.returncode)


def verify_manifest_version() -> None:
    manifest = (APP_DIR / "AndroidManifest.xml").read_text(encoding="utf-8")
    m_name = re.search(r'android:versionName="([^"]+)"', manifest)
    m_code = re.search(r'android:versionCode="(\d+)"', manifest)
    if not m_name or not m_code:
        raise ValueError("AndroidManifest.xml is missing versionName or versionCode")
    if m_name.group(1) != APP_VERSION or int(m_code.group(1)) != VERSION_CODE:
        raise ValueError(
            f"Version mismatch: scripts/version.py has {APP_VERSION} ({VERSION_CODE}), "
            f"AndroidManifest.xml has {m_name.group(1)} ({m_code.group(1)})"
        )


def run_unit_tests(jdk_bin: Path, android_jar: Path, env: dict[str, str]) -> None:
    exe = ".exe" if os.name == "nt" else ""
    javac = jdk_bin / f"javac{exe}"
    java = jdk_bin / f"java{exe}"
    test_obj = BUILD_DIR / "test_obj"
    if test_obj.exists():
        shutil.rmtree(test_obj)
    test_obj.mkdir(parents=True, exist_ok=True)
    try:
        pkg = APP_DIR / "src" / "com" / "odin3" / "palette"
        sources = [
            rel(pkg / "ColorMath.java"),
            rel(pkg / "InterferenceAuditor.java"),
            rel(pkg / "PServerExecutor.java"),
            rel(pkg / "TunerPrefs.java"),
            rel(pkg / "BootReceiver.java"),
            rel(pkg / "SurfaceFlingerEngine.java"),
            rel(TESTS_DIR / "stubs" / "android" / "graphics" / "Color.java"),
            rel(TESTS_DIR / "Odin3PaletteTest.java"),
        ]
        run([
            str(javac),
            "--release", "11",
            "-encoding", "UTF-8",
            "-classpath", rel(android_jar),
            "-d", rel(test_obj),
            *sources,
        ], env)
        # Put test_obj BEFORE android.jar so our Color.rgb stub shadows android.jar's stub!
        cp = f"{rel(test_obj)}{os.pathsep}{rel(android_jar)}"
        run([str(java), "-cp", cp, "Odin3PaletteTest"], env)
    finally:
        shutil.rmtree(test_obj, ignore_errors=True)


def ensure_keystore(keytool: Path, keystore: Path, alias: str, store_pass: str, key_pass: str, env: dict[str, str]) -> None:
    if keystore.is_file():
        return
    keystore.parent.mkdir(parents=True, exist_ok=True)
    run([
        str(keytool), "-genkeypair", "-v",
        "-keystore", rel(keystore),
        "-alias", alias,
        "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
        "-storepass", store_pass, "-keypass", key_pass,
        "-dname", "CN=Odin3 Color Manager, OU=Community, O=Odin3, L=Handheld, ST=CN, C=CN",
    ], env)


def build_apk(jdk_bin: Path, android_jar: Path, bt: Path, env: dict[str, str], keep_work: bool) -> Path:
    verify_manifest_version()

    exe = ".exe" if os.name == "nt" else ""
    bat = ".bat" if os.name == "nt" else ""

    javac = jdk_bin / f"javac{exe}"
    keytool = jdk_bin / f"keytool{exe}"
    aapt2 = bt / f"aapt2{exe}"
    d8 = bt / f"d8{bat}"
    zipalign = bt / f"zipalign{exe}"
    apksigner = bt / f"apksigner{bat}"

    work = BUILD_DIR / "work"
    if work.exists():
        shutil.rmtree(work)
    gen_dir = work / "gen"
    obj_dir = work / "obj"
    dex_dir = work / "dex"
    for d in (gen_dir, obj_dir, dex_dir, RELEASE_DIR):
        d.mkdir(parents=True, exist_ok=True)

    try:
        # 1. Compile resources with aapt2
        res_zip = work / "resources.zip"
        run([str(aapt2), "compile", "--dir", rel(APP_DIR / "res"), "-o", rel(res_zip)], env)

        # 2. Link resources + bundled assets (-A app/assets) & generate R.java + base APK
        unaligned_apk = work / "unaligned.apk"
        run([
            str(aapt2), "link",
            "-I", rel(android_jar),
            "-A", rel(APP_DIR / "assets"),
            "--manifest", rel(APP_DIR / "AndroidManifest.xml"),
            "--java", rel(gen_dir),
            "--min-sdk-version", "31",
            "--target-sdk-version", "35",
            "-o", rel(unaligned_apk),
            rel(res_zip),
        ], env)

        # 3. Compile Java sources
        java_files = sorted(rel(p) for p in (APP_DIR / "src").rglob("*.java"))
        java_files += sorted(rel(p) for p in gen_dir.rglob("*.java"))
        run([
            str(javac),
            "--release", "11",
            "-encoding", "UTF-8",
            "-classpath", rel(android_jar),
            "-d", rel(obj_dir),
            *java_files,
        ], env)

        # 4. Convert bytecode to DEX via d8
        class_files = sorted(rel(p) for p in obj_dir.rglob("*.class"))
        run([
            str(d8),
            "--min-api", "31",
            "--lib", rel(android_jar),
            "--output", rel(dex_dir),
            *class_files,
        ], env)

        # 5. Package classes.dex into APK
        with zipfile.ZipFile(unaligned_apk, "a", compression=zipfile.ZIP_DEFLATED) as zf:
            for dex in sorted(dex_dir.glob("*.dex")):
                zf.write(dex, arcname=dex.name)

        # 6. Zipalign APK
        aligned_apk = work / "aligned.apk"
        run([str(zipalign), "-f", "-p", "4", rel(unaligned_apk), rel(aligned_apk)], env)

        # 7. Sign APK
        keystore = Path(os.environ.get("KEYSTORE_PATH") or (BUILD_DIR / "odin3_palette.jks"))
        alias = os.environ.get("KEY_ALIAS") or "odin3palette"
        store_pass = os.environ.get("KEYSTORE_PASS") or "odin3palette"
        key_pass = os.environ.get("KEY_PASS") or store_pass
        ensure_keystore(keytool, keystore, alias, store_pass, key_pass, env)

        final_apk = RELEASE_DIR / APK_NAME
        run([
            str(apksigner), "sign",
            "--v4-signing-enabled", "false",
            "--ks", rel(keystore),
            "--ks-key-alias", alias,
            "--ks-pass", f"pass:{store_pass}",
            "--key-pass", f"pass:{key_pass}",
            "--out", rel(final_apk),
            rel(aligned_apk),
        ], env)

        run([str(apksigner), "verify", "--verbose", rel(final_apk)], env)

        # Verify required bundled assets are inside the signed APK
        with zipfile.ZipFile(final_apk, "r") as zf:
            names = set(zf.namelist())
            for req in ("assets/qdcm_d65.json.gz", "assets/odin3_calib_helper.sh", "classes.dex"):
                if req not in names:
                    raise RuntimeError(f"Missing required entry inside APK: {req}")
        return final_apk
    finally:
        if not keep_work and work.exists():
            shutil.rmtree(work, ignore_errors=True)


def main() -> None:
    parser = argparse.ArgumentParser(description="Build & test Odin3 Color Manager (奥丁3色彩管家) APK")
    parser.add_argument("--test-only", action="store_true", help="Run JVM unit tests only")
    parser.add_argument("--skip-tests", action="store_true", help="Skip unit tests")
    parser.add_argument("--keep-work", action="store_true", help="Keep intermediate build/work files")
    args = parser.parse_args()

    jdk_bin = find_jdk_bin()
    android_jar, bt = find_sdk()
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_bin.parent)
    env["PATH"] = str(jdk_bin) + os.pathsep + env.get("PATH", "")

    if not args.skip_tests:
        run_unit_tests(jdk_bin, android_jar, env)
    if args.test_only:
        return

    final_apk = build_apk(jdk_bin, android_jar, bt, env, keep_work=args.keep_work)
    print(f"\nSUCCESS: {final_apk} ({final_apk.stat().st_size:,} bytes)")


if __name__ == "__main__":
    main()
