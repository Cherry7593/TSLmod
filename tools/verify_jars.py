#!/usr/bin/env python3
"""从仓库根目录运行，按 gradle/bundled-mods.tsv 逐字节核验成品与全部内嵌上游包。

用法：
  python3 tools/verify_jars.py <tslmod_version> [upstream_parent_dir] [--repo id=/path/to/repo ...]
"""
from dataclasses import dataclass
import io
import json
from pathlib import Path, PureWindowsPath
import sys
import tomllib
from zipfile import ZipFile


@dataclass(frozen=True)
class BundledMod:
    mod_id: str
    repo: str
    version: str
    group: str
    artifact: str
    mc_prefix: str
    mc_dep_mode: str

    @property
    def repo_name(self):
        return self.repo.split("/")[-1]

    def artifact_version(self, mc):
        return f"{self.version}+{self.mc_prefix}{mc}"

    def jar_name(self, mc):
        return f"{self.artifact}-{self.artifact_version(mc)}.jar"


def check(condition, message):
    if not condition:
        raise ValueError(message)


def load_bundled_mods(path=Path("gradle/bundled-mods.tsv")):
    mods = []
    seen = set()
    for raw in path.read_text(encoding="utf-8").splitlines():
        if not raw.strip() or raw.startswith("#"):
            continue
        cols = raw.split("\t")
        check(len(cols) >= 7, f"{path}: 列数不足 {raw!r}")
        mod_id, repo, version, group, artifact, mc_prefix, mc_dep_mode = cols[:7]
        check(mod_id and mod_id not in seen, f"{path}: 重复或空 mod id {mod_id!r}")
        check(mc_dep_mode in ("exact", "any"), f"{path}: 未知 mc_dep_mode {mc_dep_mode!r}")
        seen.add(mod_id)
        mods.append(BundledMod(mod_id, repo, version, group, artifact, mc_prefix, mc_dep_mode))
    check(mods, f"{path}: 清单不能为空")
    return mods


def archive_files(jar, label):
    names = set()
    files = set()
    for entry in jar.infolist():
        name = entry.orig_filename
        path = name.removesuffix("/")
        check(name == entry.filename and "\\" not in name and not PureWindowsPath(name).drive
              and all(part not in ("", ".", "..") for part in path.split("/")),
              f"{label}: 非规范归档路径 {name!r}")
        check(path not in names, f"{label}: 重复条目 {name!r}")
        names.add(path)
        if not entry.is_dir():
            files.add(name)
    return files


def read_manifest(jar, label):
    files = archive_files(jar, label)
    check("fabric.mod.json" in files, f"{label}: 缺少 fabric.mod.json")
    raw = jar.read("fabric.mod.json")
    check(b"${" not in raw, f"{label}: 模板未完全展开")
    meta = json.loads(raw)
    check(isinstance(meta, dict) and isinstance(meta.get("jars"), list), f"{label}: jars 声明有误")
    declared = set()
    for item in meta["jars"]:
        path = item.get("file") if isinstance(item, dict) else None
        check(isinstance(path, str) and path in files, f"{label}: 内嵌文件不存在 {path!r}")
        check(path not in declared, f"{label}: 重复声明 {path!r}")
        declared.add(path)
    undeclared = sorted(name for name in files - declared if name.startswith("META-INF/jars/") and name.endswith(".jar"))
    check(not undeclared, f"{label}: 未声明的内嵌包 {undeclared}")
    return meta, declared


def verify_nested_jar(output, libs_dir, jar, mod, mc, repo):
    artifact_version = mod.artifact_version(mc)
    jar_name = mod.jar_name(mc)
    nested = f"META-INF/jars/{jar_name}"
    nested_bytes = jar.read(nested)
    check(nested_bytes == (repo / libs_dir / jar_name).read_bytes(), f"{output}: 内嵌包 {jar_name} 与原件不同")
    with ZipFile(io.BytesIO(nested_bytes)) as inner_jar:
        inner, declared = read_manifest(inner_jar, jar_name)
        check(inner.get("environment", "*") in ("client", "*"), f"{jar_name}: 不支持客户端")
        mc_dep = inner.get("depends", {}).get("minecraft") if isinstance(inner.get("depends"), dict) else None
        mc_ok = mc_dep == mc if mod.mc_dep_mode == "exact" else isinstance(mc_dep, str) and bool(mc_dep)
        check(inner.get("id") == mod.mod_id and inner.get("version") == artifact_version and mc_ok,
              f"{output}: {mod.repo_name} 版本不匹配")
        protocol = f"META-INF/jars/protocol-{mod.version}.jar"
        check(protocol in declared, f"{jar_name}: 缺少 protocol 声明")
        with ZipFile(io.BytesIO(inner_jar.read(protocol))) as protocol_jar:
            check(archive_files(protocol_jar, protocol), f"{protocol}: 空归档")
            check(protocol_jar.testzip() is None, f"{protocol}: 文件内容损坏")


def verify(mc, java, version, bundled_mods, repos, libs):
    libs_dir = Path(f"mod/versions/{mc}/build/libs")
    output = libs_dir / f"TSLmod-{version}-{mc}.jar"
    expected_nested = {f"META-INF/jars/{mod.jar_name(mc)}" for mod in bundled_mods}
    check(output.is_file() and output.stat().st_size, f"缺少成品：{output}")
    with ZipFile(output) as jar:
        meta, declared = read_manifest(jar, output)
        check(meta.get("environment") == "client", f"{output}: environment 必须为 client")
        entries = meta.get("entrypoints")
        clients = entries.get("client") if isinstance(entries, dict) else None
        check(isinstance(clients, list) and clients, f"{output}: 缺少客户端入口声明")
        for client in clients:
            check(isinstance(client, dict) and client.get("adapter") == "kotlin"
                  and isinstance(client.get("value"), str), f"{output}: Kotlin 客户端入口声明有误")
            entry_class = client["value"].replace(".", "/") + ".class"
            check(entry_class in jar.namelist(), f"{output}: 缺少客户端入口类 {entry_class}")
            with jar.open(entry_class) as entry:
                header = entry.read(8)
            check(len(header) == 8 and header[:4] == b"\xca\xfe\xba\xbe"
                  and 45 <= int.from_bytes(header[6:8], "big") <= 44 + int(java),
                  f"{output}: 入口类不是 Java {java} 可用的 class 版本")
        check((meta["id"], meta["version"]) == ("tslmod", f"{version}+mc{mc}"), f"{output}: id/version 有误")
        check(meta["depends"] == {
            "fabricloader": ">=" + libs["fabric-loader"],
            "fabric-language-kotlin": ">=" + libs["fabric-kotlin"],
            "fabric-api": "*", "minecraft": mc,
            "java": f">={java}",
        }, f"{output}: depends 有误")
        check(len(meta["jars"]) == len(expected_nested) and declared == expected_nested,
              f"{output}: jars 声明有误")
        for mod in bundled_mods:
            check(mod.mod_id in repos, f"{output}: 未提供 {mod.mod_id} 上游仓库路径")
            verify_nested_jar(output, libs_dir, jar, mod, mc, repos[mod.mod_id])
    print(f"通过：{output}")


def parse_args(argv, bundled_mods):
    check(argv, "用法：verify_jars.py <version> [upstream_parent_dir] [--repo id=path ...]")
    version = argv[0]
    parent_dir = None
    overrides = {}
    i = 1
    while i < len(argv):
        arg = argv[i]
        if arg == "--repo":
            check(i + 1 < len(argv) and "=" in argv[i + 1], f"参数格式有误：{arg}")
            mod_id, path = argv[i + 1].split("=", 1)
            overrides[mod_id] = Path(path)
            i += 2
        elif arg.startswith("--repo="):
            mod_id, path = arg.removeprefix("--repo=").split("=", 1)
            overrides[mod_id] = Path(path)
            i += 1
        else:
            check(parent_dir is None, f"多余位置参数：{arg}")
            parent_dir = Path(arg)
            i += 1
    if parent_dir is None:
        parent_dir = Path("..")
    repos = {mod.mod_id: overrides.get(mod.mod_id, parent_dir / mod.repo_name) for mod in bundled_mods}
    return version, repos


if __name__ == "__main__":
    bundled_mods = load_bundled_mods()
    version, repos = parse_args(sys.argv[1:], bundled_mods)
    with Path("gradle/libs.versions.toml").open("rb") as catalog:
        libs = tomllib.load(catalog)["versions"]
    targets = Path("gradle/minecraft-targets.tsv").read_text(encoding="utf-8").splitlines()
    check(targets, "缺少 Minecraft 构建目标")
    for row in targets:
        mc, java, _ = row.split("\t")
        verify(mc, java, version, bundled_mods, repos, libs)
