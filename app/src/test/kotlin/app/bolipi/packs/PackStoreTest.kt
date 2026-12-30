package app.bolipi.packs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class PackStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val model = ByteArray(300_000) { (it * 31 + it / 7).toByte() }
    private val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(model) } }.toByteArray()
    private val pack = Pack("test", gz.size.toLong(), MessageDigest.getInstance("SHA-256").digest(gz).joinToString("") { "%02x".format(it) }, "", true)
    private val asked = ArrayList<Long>()

    private fun store(open: (Long) -> PackStore.Download) = PackStore(File(tmp.root, "packs"), CoroutineScope(Dispatchers.IO), Dispatchers.IO, listOf(pack)) { _, from -> asked += from; open(from) }
    private fun PackStore.settled() = runBlocking { withTimeout(10_000) { states.first { it["test"].let { s -> s is PackState.Ready || s is PackState.Failed } }["test"] } }
    private fun from(at: Long, data: ByteArray = gz) = PackStore.Download(ByteArrayInputStream(data, at.toInt(), data.size - at.toInt()), at)

    @Test fun downloadsChecksAndUnpacks() {
        val s = store { from(it) }
        s.fetch(pack)
        assertEquals(PackState.Ready(model.size.toLong()), s.settled())
        assertArrayEquals(model, s.file(pack).readBytes())
        assertEquals(1, File(tmp.root, "packs").list()!!.size) // nothing left lying about
        s.delete(pack)
        assertFalse(s.isReady(pack))
        assertEquals(PackState.Absent, s.states.value["test"])
    }

    @Test fun continuesWhereItStopped() {
        val half = gz.size / 2
        val s = store { at ->
            if (at > 0) from(at) else PackStore.Download(object : InputStream() {
                var n = 0
                override fun read() = throw IOException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (n >= half) throw IOException("cable pulled")
                    val k = minOf(len, half - n)
                    gz.copyInto(b, off, n, n + k)
                    n += k
                    return k
                }
            }, 0)
        }
        s.fetch(pack)
        assertEquals(PackState.Failed(PackProblem.OFFLINE), s.settled())
        s.fetch(pack)
        runBlocking { withTimeout(10_000) { s.states.first { it["test"] is PackState.Ready } } }
        assertEquals(listOf(0L, half.toLong()), asked)
    }

    @Test fun startsOverIfTheServerDoes() {
        File(tmp.root, "packs").mkdirs()
        val s = store { from(0) }
        File(tmp.root, "packs/${pack.fileName}.part").writeBytes(gz.copyOf(1000))
        s.fetch(pack)
        assertTrue(s.settled() is PackState.Ready)
    }

    @Test fun damagedFilesAreNotUsed() {
        val bad = gz.clone().also { it[gz.size / 2] = (it[gz.size / 2] + 1).toByte() }
        val s = store { from(0, bad) }
        s.fetch(pack)
        assertEquals(PackState.Failed(PackProblem.DAMAGED), s.settled())
        assertFalse(s.isReady(pack))
        assertEquals(0, File(tmp.root, "packs").list()!!.size)
    }

    @Test fun installsAFileOfTheUsers() {
        val s = store { throw IOException("offline") }
        s.import({ ByteArrayInputStream(gz) }) {}
        assertTrue(s.settled() is PackState.Ready)
        assertEquals(emptyList<Long>(), asked)
    }

    @Test fun keepsPlainFilesAsTheyAre() {
        val plain = pack.copy(id = "plain", zipped = false)
        val s = PackStore(File(tmp.root, "packs"), CoroutineScope(Dispatchers.IO), Dispatchers.IO, listOf(plain)) { _, at -> from(at) }
        s.fetch(plain)
        runBlocking { withTimeout(10_000) { s.states.first { it["plain"] is PackState.Ready } } }
        assertArrayEquals(gz, s.file(plain).readBytes())
    }

    @Test fun refusesOtherFiles() {
        val s = store { throw IOException() }
        val done = java.util.concurrent.ArrayBlockingQueue<Boolean>(1)
        s.import({ ByteArrayInputStream(ByteArray(10)) }) { done.put(it == null) }
        assertTrue(done.poll(10, java.util.concurrent.TimeUnit.SECONDS)!!)
        assertEquals(0, File(tmp.root, "packs").list()!!.size)
    }

    @Test fun translationGoesThroughEnglish() {
        assertEquals(listOf("hien", "enmr"), Translations.path("hi-Deva", "mr")!!.map { it.id })
        assertEquals(listOf("hien"), Translations.path("hi", "en")!!.map { it.id })
        assertEquals(listOf("enhi"), Translations.path("en", "hi")!!.map { it.id })
        assertEquals(emptyList<Direction>(), Translations.path("hi", "hi"))
        assertEquals(setOf("hien", "enmr"), Translations.needed(listOf("en", "hi", "mr"), "mr").map { it.id }.toSet())
        assertEquals(emptyList<Direction>(), Translations.needed(listOf("en", "hi"), ""))
        for (l in Catalog.languages) for (t in Translations.targets) assertTrue(l.code + t.code, Translations.path(l.code, t.code) != null)
    }

    @Test fun catalogIsSound() {
        assertEquals(Catalog.languages.size, Catalog.languages.map { it.code }.toSet().size)
        assertEquals(Catalog.packs.size, Catalog.packs.map { it.id }.toSet().size)
        val all = Catalog.packs + Translations.packs
        assertEquals(all.size, all.map { it.id }.toSet().size)
        all.forEach { assertTrue(it.sha256.matches(Regex("[0-9a-f]{64}")) && it.url.startsWith("https://")) }
    }
}
