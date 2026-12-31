package app.whispr.packs

import android.annotation.SuppressLint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

sealed interface PackState {
    data object Absent : PackState
    data class Downloading(val done: Long, val total: Long) : PackState
    data object Checking : PackState
    data class Ready(val bytes: Long) : PackState
    data class Failed(val why: PackProblem) : PackState
}

enum class PackProblem { OFFLINE, SERVER, DAMAGED, NO_SPACE, NOT_A_PACK }

/** Language packs on this phone: download, check, unpack, delete. */
@SuppressLint("UsableSpace") // a download needs little enough; other apps' caches need not go for it
class PackStore(
    private val dir: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val catalog: List<Pack> = Catalog.packs + Translations.packs,
    private val open: (Pack, Long) -> Download = ::download,
) {
    /** [from]: the first byte in [body]; a server may ignore a request to continue. */
    class Download(val body: InputStream, val from: Long, val close: () -> Unit = {})

    private val _states = MutableStateFlow(catalog.associate { it.id to state(it) })
    val states: StateFlow<Map<String, PackState>> = _states
    private val jobs = HashMap<String, Job>()

    init {
        // packs of earlier releases and leftovers of an interrupted unpacking
        val known = catalog.flatMap { listOf(file(it).name, part(it).name) }.toSet()
        dir.listFiles()?.forEach { if (it.name !in known) it.delete() }
    }

    fun file(pack: Pack) = File(dir, pack.fileName)
    fun isReady(d: Direction) = isReady(d.model) && isReady(d.vocabulary)
    fun isReady(pack: Pack) = file(pack).isFile
    private fun part(pack: Pack) = File(dir, "${pack.fileName}.part")
    private fun state(pack: Pack): PackState = file(pack).let { if (it.isFile) PackState.Ready(it.length()) else PackState.Absent }
    private fun set(pack: Pack, s: PackState) = _states.update { it + (pack.id to s) }

    fun fetch(d: Direction) {
        fetch(d.model)
        fetch(d.vocabulary)
    }

    /** Starts or continues a download. */
    fun fetch(pack: Pack) = run(pack) { job ->
        if (dir.usableSpace < pack.bytes * 5 / 2) throw Problem(PackProblem.NO_SPACE)
        val part = part(pack)
        if (part.length() > pack.bytes) part.delete()
        if (part.length() < pack.bytes) {
            set(pack, PackState.Downloading(part.length(), pack.bytes))
            val d = open(pack, part.length())
            try {
                FileOutputStream(part, d.from > 0 && d.from == part.length()).use { out ->
                    var done = if (d.from > 0) d.from else 0
                    copy(d.body, out, job) { n ->
                        done += n
                        if (done > pack.bytes) throw Problem(PackProblem.DAMAGED)
                        set(pack, PackState.Downloading(done, pack.bytes))
                    }
                }
            } finally {
                d.close()
            }
        }
        install(pack, part, job)
    }

    /** Installs a downloaded file the user has picked; its checksum tells which pack it is. */
    fun import(input: () -> InputStream, onDone: (Pack?) -> Unit) {
        scope.launch(io) {
            val copy = File(dir, "import.part")
            val pack = try {
                dir.mkdirs()
                val sha = input().use { i -> FileOutputStream(copy).use { o -> copy(i, o, coroutineContext[Job]) {} } }
                catalog.firstOrNull { it.sha256 == sha }
            } catch (_: IOException) {
                null
            }
            if (pack == null) copy.delete() else {
                stop(pack)
                part(pack).delete()
                copy.renameTo(part(pack))
                fetch(pack)
            }
            onDone(pack)
        }
    }

    fun stop(pack: Pack) {
        synchronized(jobs) { jobs.remove(pack.id) }?.cancel()
    }

    fun delete(pack: Pack) {
        stop(pack)
        file(pack).delete()
        part(pack).delete()
        set(pack, PackState.Absent)
    }

    private fun run(pack: Pack, block: suspend (Job?) -> Unit) {
        synchronized(jobs) {
            if (jobs[pack.id]?.isActive == true || isReady(pack)) return
            jobs[pack.id] = scope.launch(io) {
                // Whoever sees the failure may try again at once, so this job must be out of the way by then. One that was
                // stopped may only notice when its connection times out, and has nothing to say any more.
                fun failed(why: PackProblem) {
                    val mine = synchronized(jobs) { (jobs[pack.id] === coroutineContext[Job]).also { if (it) jobs.remove(pack.id) } }
                    if (mine) set(pack, PackState.Failed(why))
                }
                try {
                    dir.mkdirs()
                    block(coroutineContext[Job])
                } catch (e: CancellationException) {
                    set(pack, state(pack))
                    throw e
                } catch (e: Problem) {
                    if (e.why == PackProblem.DAMAGED) part(pack).delete()
                    failed(e.why)
                } catch (e: IOException) {
                    failed(if (dir.usableSpace < 1_000_000) PackProblem.NO_SPACE else PackProblem.OFFLINE)
                }
            }
        }
    }

    private fun install(pack: Pack, gz: File, job: Job?) {
        set(pack, PackState.Checking)
        val sha = FileInputStream(gz).use { copy(it, null, job) {} }
        if (sha != pack.sha256) throw Problem(PackProblem.DAMAGED)
        if (!pack.zipped) {
            if (!gz.renameTo(file(pack))) throw IOException("cannot rename")
            return set(pack, state(pack))
        }
        val fresh = File(dir, "${pack.fileName}.new")
        try {
            FileOutputStream(fresh).use { out ->
                GZIPInputStream(FileInputStream(gz), 1 shl 16).use { copy(it, out, job) {} }
                out.fd.sync()
            }
            if (!fresh.renameTo(file(pack))) throw IOException("cannot rename")
        } finally {
            fresh.delete()
        }
        gz.delete()
        set(pack, state(pack))
    }

    /** Returns the SHA-256 of what was copied. */
    private fun copy(from: InputStream, to: FileOutputStream?, job: Job?, step: (Int) -> Unit): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val b = ByteArray(1 shl 16)
        while (true) {
            job?.ensureActive()
            val n = from.read(b)
            if (n < 0) break
            sha.update(b, 0, n)
            to?.write(b, 0, n)
            step(n)
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    class Problem(val why: PackProblem) : IOException(why.name)

    private companion object {
        fun download(pack: Pack, from: Long): Download {
            val c = URL(pack.url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "Whispr")
            c.setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            try {
                return when (c.responseCode) {
                    200 -> Download(c.inputStream, 0, c::disconnect)
                    206 -> Download(c.inputStream, from, c::disconnect)
                    else -> throw Problem(PackProblem.SERVER)
                }
            } catch (e: UnknownHostException) {
                throw Problem(PackProblem.OFFLINE)
            } catch (e: IOException) {
                c.disconnect()
                throw e
            }
        }
    }
}
