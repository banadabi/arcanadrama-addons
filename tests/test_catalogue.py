"""Offline checks for concurrent Cloudstream shelves, using Gradle's bundled compiler."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
GRADLE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle'))


class CatalogueTests(unittest.TestCase):
    def test_nicehttp_seconds(self):
        for src in ROOT.glob('Arcana*/provider/src/**/*Provider.kt'):
            if src.relative_to(ROOT).parts[0] not in {'Arcana' + n for n in CASES} | {'ArcanaGreatDrama'}:
                continue
            for value in re.findall(r'\btimeout\s*=\s*([0-9_]+)L', src.read_text()):
                self.assertLessEqual(int(value), 120, str(src))

    def test_concurrent_shelves(self):
        libs = list(GRADLE.glob('wrapper/dists/gradle-9.8.1-bin/*/gradle-9.8.1/lib'))
        jars = list(GRADLE.glob('caches/modules-2/files-2.1/org.json/json/20251224/*/*.jar'))
        if not libs or not jars:
            self.skipTest('Needs the Gradle 9.8.1 and org.json 20251224 caches')
        lib = libs[0]
        cp = os.pathsep.join(str(p) for p in [
            *lib.glob('kotlin-stdlib-*.jar'), *lib.glob('kotlinx-coroutines-core-jvm-*.jar'), jars[0]])
        template = Path(__file__).with_name('catalogue_fixture.kt').read_text()
        with tempfile.TemporaryDirectory() as d:
            files = []
            for name, (begin, end, checks) in CASES.items():
                src = next((ROOT / ('Arcana' + name)).rglob('*Provider.kt')).read_text()
                methods = src[src.index(begin):src.index(end, src.index(begin))]
                if name in ("MuseDrama", "MyDrama"):
                    methods = src[src.index("private val catalogueLock"):src.index("override val mainPage")] + methods
                code = template.replace('// PROVIDER', methods).replace('// ASSERTIONS', checks)
                path = Path(d) / (name + '.kt')
                path.write_text('package ' + name.lower() + '\n' + code)
                files.append(path)
            subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                            '-no-stdlib', '-no-reflect', '-cp', cp, '-d', d, *files], check=True)
            for name, path in zip(CASES, files):
                with self.subTest(provider=name):
                    subprocess.run(['java', '-cp', d + os.pathsep + cp,
                                    name.lower() + '.' + path.stem + 'Kt'], check=True, timeout=15)


SERIES = ('private suspend fun getAllSeriesCached', 'override suspend fun getMainPage', '''
    app.reply = { url -> if ("pageToken" in url) """{"documents":[{"name":"b"}]}"""
        else """{"documents":[{"name":"a"}],"nextPageToken":"next"}""" }
    val rows = List(5) { async { getAllSeriesCached() } }.awaitAll()
    check(app.calls.size == 2 && rows.all { it.map { card -> card.name } == listOf("a", "b") })
    SystemClock.now += 900001
    app.reply = { """{"documents":[{"name":"a"}],"nextPageToken":"same"}""" }
    getAllSeriesCached()
    check(app.calls.size == 4)
    app.reply = { """{"documents":[{"name":"fresh"}]}""" }
    check(getAllSeriesCached().single().name == "fresh")
''')
CASES = {
    'MuseDrama': SERIES, 'MyDrama': SERIES,
    'LoveDrama': ('private val homeLock', 'override suspend fun getMainPage', '''
        app.reply = { """{"dramaSummary":{"one":{"name":"A"}}}""" }
        List(8) { async { home() } }.awaitAll()
        check(app.calls.size == 1)
        SystemClock.now += 120001
        home()
        check(app.calls.size == 2)
    '''),
    'MicroDrama': ('private val homeLock', 'override suspend fun getMainPage', '''
        app.reply = { "{}" }
        check(home() == null)
        app.reply = { """{"dassi":{"lspee":[{"dope":"1","ngrand":"A"}]}}""" }
        val rows = List(3) { async { home() } }.awaitAll()
        check(app.calls.size == 2 && rows.all { it?.single()?.name == "A" })
    '''),
    'WioShort': ('data class ShortItem', 'private fun toSearchResponse', '''
        app.reply = { url ->
            if (url.endsWith("bootstrap")) """{"new":[{"id":"1"}],"popular":[{"id":"1"}]}"""
            else {
                val start = if ("cursor" in url) 22 else 1
                val items = (start..start+20).map { JSONObject().put("id", it.toString()).put("title","dublaj altyazı") }
                JSONObject().put("items",items).put("hasMore",true).put("nextCursor","repeat").toString()
            }
        }
        val seed = listOf("new", "popular").map { async { catalogueRow(it, 21) } }.awaitAll()
        check(seed.all { it.size == 1 } && app.calls.size == 1)
        val all = catalogueRow("all", 21)
        check(all.size == 21 && app.calls.size == 2)
        val filtered = listOf("dubbed","subbed").map { async { catalogueRow(it,21) } }.awaitAll()
        check(filtered.all { it.size == 41 } && app.calls.size == 3)
        check(loadAllCatalogue().map { it.id }.distinct().size == 42 && app.calls.size == 3)
    ''')
}
