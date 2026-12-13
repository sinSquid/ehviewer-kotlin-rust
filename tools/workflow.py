"""Reuse Jasmine's reference checkouts and host Rust test results."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory


ROOT = Path(__file__).resolve().parents[1]
# Use the exact revisions cited in docs/功能移植候选清单.md.
REFERENCES = {
    "LightNovelReader": (
        "https://github.com/dmzz-yyhyy/LightNovelReader.git",
        "42a9cb4c267964ed930ae1e0a1a645e8e42d4450",
    ),
    "mihon": (
        "https://github.com/mihonapp/mihon.git",
        "3ba8b8d80ebf127db1b56ba46bf356d08c9f0b63",
    ),
}


def output(args, cwd=ROOT):
    return subprocess.check_output(args, cwd=cwd, text=True).strip()


@contextmanager
def lock(cache, name):
    with (cache / f"{name}.lock").open("a") as handle:
        fcntl.flock(handle, fcntl.LOCK_EX)
        yield


def reference(cache, name):
    url, revision = REFERENCES[name]
    key = hashlib.sha256(f"{url}\n{revision}".encode()).hexdigest()[:16]
    checkout = cache / f"{name}-{key}"
    with lock(cache, key):
        if checkout.exists():
            if (
                output(["git", "rev-parse", "HEAD"], checkout) != revision
                or output(["git", "config", "--get", "remote.origin.url"], checkout) != url
                or output(["git", "status", "--porcelain"], checkout)
            ):
                raise ValueError(f"参考检出与固定版本不一致：{checkout}")
            return checkout
        with TemporaryDirectory(dir=cache) as temporary:
            staging = Path(temporary) / "checkout"
            subprocess.run(["git", "init", "--quiet", staging], check=True)
            subprocess.run(["git", "remote", "add", "origin", url], cwd=staging, check=True)
            subprocess.run(
                ["git", "fetch", "--quiet", "--depth", "1", "origin", revision],
                cwd=staging, check=True,
            )
            subprocess.run(
                ["git", "checkout", "--quiet", "--detach", revision], cwd=staging, check=True,
            )
            staging.rename(checkout)
        print(f"已建立参考检出：{name}", file=sys.stderr)
        return checkout


def rust_fingerprint(command, rustc):
    cargo_home = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo"))
    config_dirs = [directory / ".cargo" for directory in (ROOT, *ROOT.parents)]
    config_dirs.append(cargo_home)
    files = [Path(__file__), ROOT / "rust-toolchain.toml"]
    files.extend(ROOT.joinpath("core").glob("Cargo.*"))
    files.extend(path for path in ROOT.joinpath("core", "src").rglob("*") if path.is_file())
    files.extend(
        directory / name for directory in config_dirs for name in ("config", "config.toml")
        if (directory / name).is_file()
    )
    details = [
        command, str(ROOT), platform.platform(),
        output([command[0], "--version", "--verbose"]),
        output([rustc, "--version", "--verbose"]),
        sorted(os.environ.items()),
        [(str(path), hashlib.sha256(path.read_bytes()).hexdigest()) for path in sorted(set(files))],
    ]
    return hashlib.sha256(json.dumps(details).encode()).hexdigest()


def verify_rust(cache, force):
    cargo = shutil.which("cargo") or str(Path.home() / ".cargo/bin/cargo")
    rustc = os.environ.get("RUSTC") or shutil.which("rustc") or str(Path(cargo).with_name("rustc"))
    command = [cargo, "test", "--locked", "--manifest-path", "core/Cargo.toml", "--lib"]
    worktree = hashlib.sha256(str(ROOT).encode()).hexdigest()[:16]
    result = cache / f"rust-tests-{worktree}.sha256"
    with lock(cache, f"rust-tests-{worktree}"):
        digest = rust_fingerprint(command, rustc)
        if not force and result.is_file() and result.read_text().strip() == digest:
            print("复用上次通过的 Rust 单元测试结果。")
            return
        result.unlink(missing_ok=True)
        subprocess.run(command, cwd=ROOT, check=True)
        if rust_fingerprint(command, rustc) == digest:
            result.write_text(digest + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subcommands = parser.add_subparsers(dest="action", required=True)
    references = subcommands.add_parser("references")
    references.add_argument("name", choices=REFERENCES, nargs="?")
    subcommands.add_parser("verify-rust").add_argument("--force", action="store_true")
    args = parser.parse_args()
    try:
        common_dir = output(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"])
        cache = Path(common_dir) / "jasmine-workflow"
        cache.mkdir(exist_ok=True)
        if args.action == "references":
            names = (args.name,) if args.name else tuple(REFERENCES)
            with ThreadPoolExecutor(max_workers=len(names)) as pool:
                for name, checkout in zip(names, pool.map(lambda name: reference(cache, name), names)):
                    print(f"{name}\t{checkout}")
        else:
            verify_rust(cache, args.force)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
