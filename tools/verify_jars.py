#!/usr/bin/env python3
"""从仓库根目录运行；参数依次为 TSLmod 版本、YuiRoad 版本与仓库、YuiMorph 版本与仓库。"""
import io
import json
from pathlib import Path, PureWindowsPath
import sys
import tomllib
from zipfile import ZipFile


def check(condition, message):
    if not condition:
        raise ValueError(message)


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


def verify_nested_jar(output, libs_dir, jar, mod_id, display_name, base_version, artifact_version, repo, exact_mc=None):
    jar_name = f"{mod_id}-fabric-{artifact_version}.jar"
    nested = f"META-INF/jars/{jar_name}"
    nested_bytes = jar.read(nested)
    check(nested_bytes == (repo / libs_dir / jar_name).read_bytes(), f"{output}: 内嵌包 {jar_name} 与原件不同")
    with ZipFile(io.BytesIO(nested_bytes)) as inner_jar:
        inner, declared = read_manifest(inner_jar, jar_name)
        check(inner.get("environment", "*") in ("client", "*"), f"{jar_name}: 不支持客户端")
        mc_dep = inner.get("depends", {}).get("minecraft") if isinstance(inner.get("depends"), dict) else None
        check(inner.get("id") == mod_id and inner.get("version") == artifact_version
              and (mc_dep == exact_mc if exact_mc is not None else isinstance(mc_dep, str) and bool(mc_dep)),
              f"{output}: {display_name} 版本不匹配")
        protocol = f"META-INF/jars/protocol-{base_version}.jar"
        check(protocol in declared, f"{jar_name}: 缺少 protocol 声明")
        with ZipFile(io.BytesIO(inner_jar.read(protocol))) as protocol_jar:
            check(archive_files(protocol_jar, protocol), f"{protocol}: 空归档")
            check(protocol_jar.testzip() is None, f"{protocol}: 文件内容损坏")


def verify(mc, java, version, road_version, road_repo, morph_version, morph_repo, libs):
    road_artifact_version = f"{road_version}+mc{mc}"
    morph_artifact_version = f"{morph_version}+{mc}"
    libs_dir = Path(f"mod/versions/{mc}/build/libs")
    output = libs_dir / f"TSLmod-{version}-{mc}.jar"
    expected_nested = {
        f"META-INF/jars/yuiroad-fabric-{road_artifact_version}.jar",
        f"META-INF/jars/yuimorph-fabric-{morph_artifact_version}.jar",
    }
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
        verify_nested_jar(output, libs_dir, jar, "yuiroad", "YuiRoad",
                          road_version, road_artifact_version, road_repo, exact_mc=mc)
        verify_nested_jar(output, libs_dir, jar, "yuimorph", "YuiMorph",
                          morph_version, morph_artifact_version, morph_repo)
    print(f"通过：{output}")


if __name__ == "__main__":
    version, road_version, road_repo, morph_version, morph_repo = sys.argv[1:]
    with Path("gradle/libs.versions.toml").open("rb") as catalog:
        libs = tomllib.load(catalog)["versions"]
    targets = Path("gradle/minecraft-targets.tsv").read_text(encoding="utf-8").splitlines()
    check(targets, "缺少 Minecraft 构建目标")
    for row in targets:
        mc, java, _ = row.split("\t")
        verify(mc, java, version, road_version, Path(road_repo), morph_version, Path(morph_repo), libs)
