"""ZipEntryDelta offline CLI using the QNDELTA1 format. Python 3.11+."""
import argparse
import json
import os
from pathlib import Path
import random
import re
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib

sys.dont_write_bytecode = True
if sys.version_info < (3, 11):
    sys.exit("请使用 Python 3.11 或更高版本。")

from apk_delta import apply, build, digest

ROOT = Path(__file__).resolve().parent


def require(ok, message):
    if not ok:
        raise ValueError(message)


def info(path):
    return {"fileName": path.name, "bytes": path.stat().st_size, "sha256": digest(path)}


def save(path, data):
    with path.open("x", encoding="utf-8") as out:
        json.dump(data, out, ensure_ascii=False, indent=2)
        out.write("\n")


def recommended(data):
    return 5 * data["delta"]["bytes"] < 4 * data["bytes"]


def make_patch(old, new, dest, base_code=None):
    require(not dest.exists(), f"请选择尚不存在的输出目录，已有 {dest}")
    require(old.is_file() and new.is_file(), "找不到旧版或新版文件。")
    require(base_code is None or base_code > 0, "旧版 versionCode 必须为正数。")
    package = info(new)
    base = info(old)
    if base_code is not None:
        require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,180}", new.name),
                "生成 entry.json 时请给新 APK 使用以字母或数字开头的英文文件名，仅含字母、数字、点、下划线和短横线，最长 181 字符。")
    dest.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        work = Path(tmp) / "bundle"
        work.mkdir()
        patch = work / (base["sha256"][:16] + "-" + package["sha256"][:16] + ".qnd")
        build(old, new, patch)
        # The reconstructed APK is temporary. Publish only after a complete read-back.
        apply(old, patch, Path(tmp) / "check.apk", package["sha256"], package["bytes"])
        delta = dict(info(patch), format="qnd1", baseBytes=base["bytes"],
                     baseSha256=base["sha256"], targetSha256=package["sha256"])
        if base_code is not None:
            delta["baseVersionCode"] = base_code
        data = dict(package, delta=delta)
        save(work / "patch.json", data)
        if base_code is not None:
            save(work / "entry.json", data if recommended(data) else package)
        work.rename(dest)
    return data


def read_bundle(old, folder, trusted_sha):
    meta = folder / "patch.json"
    require(meta.stat().st_size <= 65536, "patch.json 过大。")
    data = json.loads(meta.read_text(encoding="utf-8"))
    delta = data["delta"]
    require(delta["format"] == "qnd1", "补丁格式错误。")
    require(type(data["bytes"]) is int and 0 < data["bytes"] < 2**63, "目标大小错误。")
    require(re.fullmatch("[0-9a-f]{64}", data["sha256"]) and delta["targetSha256"] == data["sha256"],
            "目标 SHA-256 无效。")
    if trusted_sha is not None:
        require(trusted_sha.lower() == data["sha256"], "目标 SHA-256 与指定值不符。")
    require(re.fullmatch(r"[0-9a-f]{16}-[0-9a-f]{16}\.qnd", delta["fileName"]), "补丁文件名无效。")
    patch = folder / delta["fileName"]
    require(old.stat().st_size == delta["baseBytes"] and digest(old) == delta["baseSha256"],
            "旧包不匹配，请检查版本、架构及原文件 SHA-256。")
    require(patch.stat().st_size == delta["bytes"] and digest(patch) == delta["sha256"],
            "补丁大小或 SHA-256 不符。")
    return patch, data["sha256"], data["bytes"]


def restore(old, source, target, trusted_sha=None, target_size=None, patch_sha=None):
    require(not os.path.lexists(target), f"拒绝覆盖现有文件 {target}")
    if source.is_file():
        require(trusted_sha and patch_sha and target_size and 0 < target_size < 2**63,
                "直接读取 .qnd 时请提供 --sha256、--bytes 和 --patch-sha256。")
        require(re.fullmatch("[a-fA-F0-9]{64}", trusted_sha), "目标 SHA-256 无效。")
        require(digest(source) == patch_sha.lower(), "补丁 SHA-256 不符。")
        patch, expected = source, trusted_sha.lower()
    else:
        require(target_size is None and patch_sha is None, "补丁目录模式仅接受 --sha256。")
        patch, expected, target_size = read_bundle(old, source, trusted_sha)
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as tmp:
        partial = Path(tmp) / "restored.apk"
        apply(old, patch, partial, expected, target_size)
        if os.name == "nt":
            partial.rename(target)  # Windows rename refuses to replace an existing target.
        else:
            os.link(partial, target)
    return expected


def report(data):
    full, patch = data["bytes"], data["delta"]["bytes"]
    change = f"节省 {1 - patch/full:.2%}" if patch <= full else f"补丁比完整包大 {patch/full - 1:.2%}"
    print(f"完整包 {full:,} 字节，补丁 {patch:,} 字节，{change}。")
    print("建议发布增量和完整包。" if recommended(data) else "补丁占比达到或超过 80%，建议只发布完整包。")
    print("已还原校验，新包 SHA-256 =", data["sha256"])


def demo(jdk):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        old, new = root / "old.zip", root / "new.zip"
        stable = random.Random(42).randbytes(310000)
        for path, changed in [(old, b"v1"), (new, b"v2 with longer content")]:
            with zipfile.ZipFile(path, "w") as archive:
                for name, content in [("changed", changed), ("unchanged", stable)]:
                    archive.writestr(zipfile.ZipInfo(name), content, compress_type=zipfile.ZIP_DEFLATED)
        bundle = root / "bundle"
        data = make_patch(old, new, bundle, 1)
        restored = root / "restored.zip"
        restore(old, bundle, restored, digest(new))
        require(recommended(data) and new.read_bytes() == restored.read_bytes(), "演示还原不一致。")
        report(data)
        patch = bundle / data["delta"]["fileName"]
        if jdk:
            java = jdk / "bin"
            subprocess.run([str(java / "javac"), "-encoding", "UTF-8", "-d", str(root),
                            str(ROOT / "android/ApkDelta.java"), str(ROOT / "android/UpdateTransport.java"),
                            str(ROOT / "tests/CheckDelta.java")], check=True)
            subprocess.run([str(java / "java"), "-cp", str(root), "CheckDelta",
                            str(old), str(patch), str(new), str(root / "java.zip")], check=True)
        for base, error in [(new, "旧包不匹配"), (old, "补丁大小或 SHA-256 不符")]:
            if base == old:
                patch.write_bytes(patch.read_bytes()[:-1])
            try:
                restore(base, bundle, root / "invalid.zip")
            except ValueError as exc:
                require(error in str(exc) and not (root / "invalid.zip").exists(), str(exc))
            else:
                raise ValueError("未拒绝错误的输入。")
    print("离线演示通过。已验证逐字节还原、错误基线和损坏补丁拦截。临时样本已清理。")


def main():
    parser = argparse.ArgumentParser(description="ZipEntryDelta APK 增量工具 · 全程本地处理")
    actions = parser.add_subparsers(dest="action", required=True)
    test = actions.add_parser("demo", help="使用临时 ZIP 样本自测")
    test.add_argument("--java-home", type=Path, help="可选，传入 JDK 17 根目录，加测 Android Java 核心")
    create = actions.add_parser("build", help="生成补丁并还原校验")
    create.add_argument("old", type=Path)
    create.add_argument("new", type=Path)
    create.add_argument("folder", type=Path, help="新建输出目录")
    create.add_argument("--base-code", type=int, help="旧版 versionCode，提供时额外生成单架构 entry.json")
    rebuild = actions.add_parser("apply", help="用旧包和补丁目录或单个 .qnd 文件还原")
    rebuild.add_argument("old", type=Path)
    rebuild.add_argument("source", type=Path, help="补丁目录或 .qnd 文件")
    rebuild.add_argument("output", type=Path, help="新文件，拒绝覆盖")
    rebuild.add_argument("--sha256", help="从可信渠道获得的新版 APK SHA-256")
    rebuild.add_argument("--bytes", type=int, help="单文件模式必填，新版 APK 字节数")
    rebuild.add_argument("--patch-sha256", help="单文件模式必填，补丁 SHA-256")
    args = parser.parse_args()
    if args.action == "demo":
        demo(args.java_home)
    elif args.action == "build":
        report(make_patch(args.old, args.new, args.folder, args.base_code))
        print("输出目录", args.folder.resolve())
    else:
        print("还原完成，SHA-256 =", restore(args.old, args.source, args.output, args.sha256,
                                       args.bytes, args.patch_sha256))


def cli():
    try:
        main()
    except (ValueError, KeyError, TypeError, OSError, EOFError, zipfile.BadZipFile,
            zlib.error, struct.error, subprocess.CalledProcessError) as exc:
        sys.exit(f"操作失败。{exc}")


if __name__ == "__main__":
    cli()
