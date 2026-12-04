"""离线构造三层归档，不依赖 Gradle、JDK 或真实上游包。"""
import contextlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import warnings
from zipfile import BadZipFile, ZipFile

from verify_jars import verify


def archive(entries):
    data = io.BytesIO()
    with ZipFile(data, 'w') as jar, warnings.catch_warnings():
        warnings.filterwarnings('ignore', message='Duplicate name:')
        for name, value in entries:
            jar.writestr(name, value)
    return data.getvalue()


class VerifyTest(unittest.TestCase):
    def setUp(self):
        temp = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(contextlib.chdir(temp))
        self.mc = '26.3'
        self.dir = Path(f'mod/versions/{self.mc}/build/libs')
        for root in (Path('.'), Path('upstream')):
            (root / self.dir).mkdir(parents=True)
        self.road_name = 'yuiroad-fabric-2.0.1+mc26.3.jar'
        self.road_path = 'META-INF/jars/' + self.road_name
        self.protocol = 'META-INF/jars/protocol-2.0.1.jar'
        self.other = 'META-INF/jars/extra.jar'
        self.client = 'cn.zenoxs.tslmod.client.TslModClient'
        self.outer = dict(schemaVersion=1, id='tslmod', version='0.1.0+mc26.3', environment='client',
                          entrypoints={'client': [{'adapter': 'kotlin', 'value': self.client}]},
                          depends={'fabricloader': '>=1', 'fabric-language-kotlin': '>=2',
                                   'fabric-api': '*', 'minecraft': self.mc, 'java': '>=25'},
                          jars=[{'file': self.road_path}])
        self.inner = dict(schemaVersion=1, id='yuiroad', version='2.0.1+mc26.3', depends={'minecraft': self.mc},
                          jars=[{'file': self.protocol}, {'file': self.other}])
        self.payload = archive([('protocol.properties', b'payload')])

    def run_check(self, *, java=25, protocol=None, inner_extra=(), outer_extra=(), original=None,
                  client_header=bytes.fromhex('cafebabe 0000 0041')):  # Java 21
        road = archive([('fabric.mod.json', json.dumps(self.inner)),
                        (self.protocol, self.payload if protocol is None else protocol),
                        (self.other, self.payload), *inner_extra])
        (Path('upstream') / self.dir / self.road_name).write_bytes(road if original is None else original)
        entries = [('fabric.mod.json', json.dumps(self.outer)), (self.road_path, road), *outer_extra]
        if client_header is not None:
            entries.append((self.client.replace('.', '/') + '.class', client_header))
        (self.dir / 'TSLmod-0.1.0-26.3.jar').write_bytes(archive(entries))
        with contextlib.redirect_stdout(io.StringIO()):
            verify(self.mc, java, '0.1.0', '2.0.1', Path('upstream'), {'fabric-loader': '1', 'fabric-kotlin': '2'})

    def test_offline_with_additional_upstream_dependency(self):
        with patch.dict(os.environ, PATH=''):
            self.run_check()

    def test_requires_packaged_kotlin_client_entrypoint(self):
        for entries in ({}, {'client': []}, {'client': [{'adapter': 'java', 'value': self.client}]}):
            with self.subTest(entries=entries), patch.dict(self.outer, entrypoints=entries), self.assertRaisesRegex(ValueError, '入口'):
                self.run_check()
        with self.assertRaisesRegex(ValueError, '缺少客户端入口类'):
            self.run_check(client_header=None)
        for header in (b'', b'notclass', bytes.fromhex('cafebabe 0000 2d'),  # 截断为 7 字节
                       bytes.fromhex('cafebabe 0000 002c'), bytes.fromhex('cafebabe 0000 0046')):
            with self.subTest(header=header), self.assertRaisesRegex(ValueError, 'class 版本'):
                self.run_check(client_header=header)

    def test_uses_java_target_from_matrix(self):
        with self.assertRaisesRegex(ValueError, 'depends'):
            self.run_check(java=21)
        with patch.dict(self.outer['depends'], java='>=21'):
            for major in (45, 65):  # 最老的 class 和 Java 21 的上限
                self.run_check(java=21, client_header=bytes.fromhex('cafebabe 0000') + major.to_bytes(2, 'big'))
            with self.assertRaisesRegex(ValueError, 'class 版本'):
                self.run_check(java=21, client_header=bytes.fromhex('cafebabe 0000 0042'))

    def test_rejects_wrong_environment_and_identity(self):
        for meta, key, value in ((self.outer, 'environment', '*'), (self.inner, 'id', 'other'),
                                 (self.inner, 'environment', 'server'), (self.inner, 'name', '${unexpanded}'),
                                 (self.outer, 'version', 'wrong')):
            with self.subTest(key=key), patch.dict(meta, {key: value}), self.assertRaises(ValueError):
                self.run_check()

    def test_rejects_duplicate_entries_at_both_levels(self):
        for opt, name in [('outer_extra', 'fabric.mod.json'), ('inner_extra', 'fabric.mod.json'),
                          ('outer_extra', self.road_path), ('inner_extra', self.protocol), ('inner_extra', self.protocol + '/')]:
            with self.subTest(name=name, opt=opt), self.assertRaisesRegex(ValueError, '重复条目'):
                self.run_check(**{opt: [(name, self.payload)]})

    def test_checks_declarations_and_paths(self):
        for jars in ([{'file': self.other}], self.inner['jars'] * 2,
                     self.inner['jars'] + [{'file': 'missing.jar'}]):
            with self.subTest(jars=jars), patch.dict(self.inner, jars=jars), self.assertRaises(ValueError):
                self.run_check()
        for opt in ('outer_extra', 'inner_extra'):
            for name in ('META-INF/jars/../jars/ghost.jar', 'META-INF/jars/ghost.jar'):
                with self.subTest(name=name, opt=opt), self.assertRaises(ValueError):
                    self.run_check(**{opt: [(name, self.payload)]})

    def test_rejects_declared_alias_even_if_present(self):
        for path in ('../extra.jar', '/extra.jar', 'jars\\extra.jar', 'jars//extra.jar', 'C:extra.jar'):
            with self.subTest(path=path), patch.dict(self.inner, jars=self.inner['jars'] + [{'file': path}]), self.assertRaises(ValueError):
                self.run_check(inner_extra=[(path, self.payload)])

    def test_rejects_invalid_protocol(self):
        for payload in (b'', b'not a jar', archive([]), archive([('dir/', b'')]), self.payload.replace(b'payload', b'corrupt')):
            with self.subTest(payload=payload[:10]), self.assertRaises((ValueError, BadZipFile)):
                self.run_check(protocol=payload)

    def test_requires_byte_identical_upstream(self):
        with self.assertRaises(ValueError):
            self.run_check(original=b'different')


if __name__ == '__main__':
    unittest.main()
