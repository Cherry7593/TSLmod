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

from verify_jars import BundledMod, load_bundled_mods, parse_args, verify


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
        for root in (Path('.'), Path('upstream-road'), Path('upstream-morph')):
            (root / self.dir).mkdir(parents=True)
        self.bundled = [
            BundledMod('yuiroad', 'Cherry7593/YuiRoad', '2.0.1', 'moe.yui.road', 'yuiroad-fabric', 'mc', 'exact'),
            BundledMod('yuimorph', 'Cherry7593/YuiMorph', '0.5.0', 'moe.yui.morph', 'yuimorph-fabric', '', 'any'),
        ]
        self.repos = {'yuiroad': Path('upstream-road'), 'yuimorph': Path('upstream-morph')}
        self.road_name = 'yuiroad-fabric-2.0.1+mc26.3.jar'
        self.road_path = 'META-INF/jars/' + self.road_name
        self.road_protocol = 'META-INF/jars/protocol-2.0.1.jar'
        self.morph_name = 'yuimorph-fabric-0.5.0+26.3.jar'
        self.morph_path = 'META-INF/jars/' + self.morph_name
        self.morph_protocol = 'META-INF/jars/protocol-0.5.0.jar'
        self.other = 'META-INF/jars/extra.jar'
        self.client = 'cn.zenoxs.tslmod.client.TslModClient'
        self.outer = dict(schemaVersion=1, id='tslmod', version='0.2.1+mc26.3', environment='client',
                          entrypoints={'client': [{'adapter': 'kotlin', 'value': self.client}]},
                          depends={'fabricloader': '>=1', 'fabric-language-kotlin': '>=2',
                                   'fabric-api': '*', 'minecraft': self.mc, 'java': '>=25'},
                          jars=[{'file': self.road_path}, {'file': self.morph_path}])
        self.road_inner = dict(schemaVersion=1, id='yuiroad', version='2.0.1+mc26.3', depends={'minecraft': self.mc},
                               jars=[{'file': self.road_protocol}, {'file': self.other}])
        self.morph_inner = dict(schemaVersion=1, id='yuimorph', version='0.5.0+26.3', environment='client',
                                depends={'minecraft': '~26.3'},
                                jars=[{'file': self.morph_protocol}])
        self.payload = archive([('protocol.properties', b'payload')])

    def run_check(self, *, java=25, protocol=None, morph_protocol=None, inner_extra=(), morph_extra=(),
                  outer_extra=(), original=None, morph_original=None,
                  client_header=bytes.fromhex('cafebabe 0000 0041')):  # Java 21
        road = archive([('fabric.mod.json', json.dumps(self.road_inner)),
                        (self.road_protocol, self.payload if protocol is None else protocol),
                        (self.other, self.payload), *inner_extra])
        morph = archive([('fabric.mod.json', json.dumps(self.morph_inner)),
                         (self.morph_protocol, self.payload if morph_protocol is None else morph_protocol),
                         *morph_extra])
        (Path('upstream-road') / self.dir / self.road_name).write_bytes(road if original is None else original)
        (Path('upstream-morph') / self.dir / self.morph_name).write_bytes(morph if morph_original is None else morph_original)
        entries = [('fabric.mod.json', json.dumps(self.outer)), (self.road_path, road),
                   (self.morph_path, morph), *outer_extra]
        if client_header is not None:
            entries.append((self.client.replace('.', '/') + '.class', client_header))
        (self.dir / 'TSLmod-0.2.1-26.3.jar').write_bytes(archive(entries))
        with contextlib.redirect_stdout(io.StringIO()):
            verify(self.mc, java, '0.2.1', self.bundled, self.repos, {'fabric-loader': '1', 'fabric-kotlin': '2'})

    def test_loads_manifest_and_parses_repo_overrides(self):
        manifest = Path('bundled-mods.tsv')
        manifest.write_text(
            '# comment\n'
            'yuiroad\tCherry7593/YuiRoad\t2.0.2\tmoe.yui.road\tyuiroad-fabric\tmc\texact\tYUIROAD_READ_TOKEN\n'
            'yuimorph\tCherry7593/YuiMorph\t0.5.0\tmoe.yui.morph\tyuimorph-fabric\t\tany\t\n',
            encoding='utf-8',
        )
        mods = load_bundled_mods(manifest)
        self.assertEqual([m.mod_id for m in mods], ['yuiroad', 'yuimorph'])
        self.assertEqual(mods[0].jar_name('26.3'), 'yuiroad-fabric-2.0.2+mc26.3.jar')
        self.assertEqual(mods[1].jar_name('26.3'), 'yuimorph-fabric-0.5.0+26.3.jar')
        ver, repos, jar_dir = parse_args(['0.2.1', '/parent', '--repo', 'yuimorph=/custom/morph'], mods)
        self.assertEqual(ver, '0.2.1')
        self.assertEqual(repos, {'yuiroad': Path('/parent/YuiRoad'), 'yuimorph': Path('/custom/morph')})
        self.assertIsNone(jar_dir)

    def test_supports_minor_universal_and_protocol_free_mods(self):
        manifest = Path('bundled-mods-ext.tsv')
        manifest.write_text(
            'tobyscamera\ttobyprime/TobysCamera\t0.2.15\tdev.tobyscamera\ttobyscamera\tmc\tany\t\tminor\tnone\tbase\n'
            'mcedia_core_runtime\ttobyprime/Mcedia\t1.3.4\ttop.tobyprime\tmcedia-core-runtime\t\tany\t\tuniversal\tnone\tbase\n'
            'chord\ttobyprime/Chord\t0.8.1\tchord\tchord-fabric\tmc\tany\t\texact\tnone\tbase\tmc_version\n',
            encoding='utf-8',
        )
        mods = load_bundled_mods(manifest)
        self.assertEqual(mods[0].jar_name('26.1.2'), 'tobyscamera-0.2.15+mc26.1.jar')
        self.assertEqual(mods[0].jar_name('1.21.11'), 'tobyscamera-0.2.15+mc1.21.11.jar')
        self.assertEqual(mods[0].expected_mod_version('26.1.2'), '0.2.15')
        self.assertEqual(mods[1].jar_name('26.1.2'), 'mcedia-core-runtime-1.3.4.jar')
        self.assertEqual(mods[1].expected_mod_version('26.1.2'), '1.3.4')
        self.assertEqual(mods[2].jar_name('26.3'), 'chord-fabric-mc26.3-0.8.1.jar')
        self.assertEqual(mods[2].expected_mod_version('26.3'), '0.8.1')
        ver, _, jar_dir = parse_args(['0.3.0', '--jar-dir', '/staged'], mods)
        self.assertEqual(ver, '0.3.0')
        self.assertEqual(jar_dir, Path('/staged'))

    def test_offline_with_additional_upstream_dependency(self):
        with patch.dict(os.environ, PATH=''):
            self.run_check()

    def test_accepts_any_outer_nested_jar_order(self):
        with patch.dict(self.outer, jars=[{'file': self.morph_path}, {'file': self.road_path}]):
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
        for meta, key, value in ((self.outer, 'environment', '*'), (self.road_inner, 'id', 'other'),
                                 (self.road_inner, 'environment', 'server'), (self.road_inner, 'name', '${unexpanded}'),
                                 (self.morph_inner, 'id', 'other'), (self.morph_inner, 'environment', 'server'),
                                 (self.morph_inner, 'version', '0.4.0+26.3'), (self.outer, 'version', 'wrong')):
            with self.subTest(key=key, value=value), patch.dict(meta, {key: value}), self.assertRaises(ValueError):
                self.run_check()

    def test_rejects_duplicate_entries_at_both_levels(self):
        for opt, name in [('outer_extra', 'fabric.mod.json'), ('inner_extra', 'fabric.mod.json'),
                          ('outer_extra', self.road_path), ('outer_extra', self.morph_path),
                          ('inner_extra', self.road_protocol), ('inner_extra', self.road_protocol + '/'),
                          ('morph_extra', self.morph_protocol)]:
            with self.subTest(name=name, opt=opt), self.assertRaisesRegex(ValueError, '重复条目'):
                self.run_check(**{opt: [(name, self.payload)]})

    def test_checks_declarations_and_paths(self):
        for jars in ([{'file': self.other}], self.road_inner['jars'] * 2,
                     self.road_inner['jars'] + [{'file': 'missing.jar'}]):
            with self.subTest(jars=jars), patch.dict(self.road_inner, jars=jars), self.assertRaises(ValueError):
                self.run_check()
        for opt in ('outer_extra', 'inner_extra', 'morph_extra'):
            for name in ('META-INF/jars/../jars/ghost.jar', 'META-INF/jars/ghost.jar'):
                with self.subTest(name=name, opt=opt), self.assertRaises(ValueError):
                    self.run_check(**{opt: [(name, self.payload)]})

    def test_rejects_declared_alias_even_if_present(self):
        for path in ('../extra.jar', '/extra.jar', 'jars\\extra.jar', 'jars//extra.jar', 'C:extra.jar'):
            with self.subTest(path=path), patch.dict(self.road_inner, jars=self.road_inner['jars'] + [{'file': path}]), self.assertRaises(ValueError):
                self.run_check(inner_extra=[(path, self.payload)])

    def test_rejects_invalid_protocol(self):
        for payload in (b'', b'not a jar', archive([]), archive([('dir/', b'')]), self.payload.replace(b'payload', b'corrupt')):
            with self.subTest(payload=payload[:10]), self.assertRaises((ValueError, BadZipFile)):
                self.run_check(protocol=payload)
            with self.subTest(morph_payload=payload[:10]), self.assertRaises((ValueError, BadZipFile)):
                self.run_check(morph_protocol=payload)

    def test_requires_byte_identical_upstream(self):
        with self.assertRaises(ValueError):
            self.run_check(original=b'different')
        with self.assertRaises(ValueError):
            self.run_check(morph_original=b'different')


if __name__ == '__main__':
    unittest.main()
