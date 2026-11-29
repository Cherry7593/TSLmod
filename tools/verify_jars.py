#!/usr/bin/env python3
"""从仓库根目录运行；第三个参数是用于字节比对的 YuiRoad 仓库。"""
import io
import json
from pathlib import Path
import subprocess
import sys
import tomllib
from zipfile import ZipFile


def check(condition, message):
    if not condition:
        raise ValueError(message)


def verify(mc, version, road_version, repo, libs):
    artifact_version = f"{version}+mc{mc}"
    libs_dir = Path(f"mod/versions/{mc}/build/libs")
    output = libs_dir / f"tslmod-fabric-{artifact_version}.jar"
    road_name = f"yuiroad-fabric-{road_version}+mc{mc}.jar"
    nested = f"META-INF/jars/{road_name}"
    check(output.is_file() and output.stat().st_size, f"缺少成品：{output}")
    entries = subprocess.check_output(["jar", "tf", output], text=True).splitlines()
    check(entries.count(nested) == 1, f"{output}: 找不到唯一的 {nested}")
    with ZipFile(output) as jar:
        raw = jar.read("fabric.mod.json")
        meta = json.loads(raw)
        check(b"${" not in raw, f"{output}: 模板未完全展开")
        check((meta["id"], meta["version"]) == ("tslmod", artifact_version), f"{output}: id/version 有误")
        check(meta["depends"] == {
            "fabricloader": ">=" + libs["fabric-loader"],
            "fabric-language-kotlin": ">=" + libs["fabric-kotlin"],
            "fabric-api": "*", "minecraft": mc,
            "java": ">=21" if mc == "1.21.11" else ">=25",
        }, f"{output}: depends 有误")
        check(meta["jars"] == [{"file": nested}], f"{output}: jars 声明有误")
        road = jar.read(nested)
    check(road == (repo / libs_dir / road_name).read_bytes(), f"{output}: 内嵌包与原件不同")
    with ZipFile(io.BytesIO(road)) as jar:
        inner = json.loads(jar.read("fabric.mod.json"))
        check((inner["id"], inner["version"], inner["depends"]["minecraft"]) ==
              ("yuiroad", f"{road_version}+mc{mc}", mc), f"{output}: YuiRoad 版本不匹配")
        protocol = f"META-INF/jars/protocol-{road_version}.jar"
        check(protocol in jar.namelist() and {"file": protocol} in inner["jars"],
              f"{output}: 缺少 protocol 文件或声明")
    print(f"通过：{output}")


if __name__ == "__main__":
    version, road_version, repo = sys.argv[1:]
    with Path("gradle/libs.versions.toml").open("rb") as catalog:
        libs = tomllib.load(catalog)["versions"]
    for mc in ("1.21.11", "26.1.2", "26.2", "26.3"):
        verify(mc, version, road_version, Path(repo), libs)
