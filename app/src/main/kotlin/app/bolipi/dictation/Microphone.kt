package app.bolipi.dictation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlin.concurrent.thread

enum class MicProblem {
    NO_PERMISSION, BUSY, BLOCKED,
    /** It worked at first: what was said until then is good. */
    LOST,
}

/** Records 16 kHz mono on a thread of its own. Main thread only; callbacks other than [onAudio] come there too. */
class Microphone(
    private val context: Context,
    private val onAudio: (ShortArray, Int) -> Unit,
    private val onProblem: (MicProblem) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var recording = false
    private var worker: Thread? = null

    @SuppressLint("MissingPermission") // checked first
    fun start(): Boolean {
        check(!recording)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onProblem(MicProblem.NO_PERMISSION)
            return false
        }
        val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(least, RATE)) // half a second
                .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setContext(context) }
                .build()
        } catch (_: UnsupportedOperationException) {
            null
        }
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            onProblem(MicProblem.BUSY)
            return false
        }
        recording = true
        worker = thread(name = "microphone") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                record.startRecording()
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) read(record) else tell(MicProblem.BUSY)
            } catch (_: IllegalStateException) {
                tell(MicProblem.BUSY)
            } finally {
                record.release()
            }
        }
        return true
    }

    /** Returns when the last samples have been handed over. */
    fun stop() {
        recording = false
        worker?.join(500)
        worker = null
    }

    private fun tell(p: MicProblem) {
        Log.w("Bolipi", "microphone: $p")
        if (recording) main.post { if (recording) onProblem(p) }
    }

    private fun read(record: AudioRecord) {
        val pcm = ShortArray(RATE / 50) // 20 ms
        var zeros = 0
        var works = false
        while (recording) {
            val n = record.read(pcm, 0, pcm.size)
            if (n < 0) return tell(if (works) MicProblem.LOST else MicProblem.BUSY)
            onAudio(pcm, n)
            if (works) continue
            // a microphone that has never given anything but zeros is switched off or in another app's hands;
            // later on, zeros may just be a noise filter at work
            for (i in 0 until n) if (pcm[i] != 0.toShort()) works = true
            zeros += n
            if (!works && zeros > 2 * RATE) return tell(MicProblem.BLOCKED)
        }
    }

    companion object { const val RATE = 16_000 }
}

/** Pauses other sound while recording. */
class MusicPause(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .build()
    private var held = false

    fun begin() { held = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
    fun end() {
        if (held) audio.abandonAudioFocusRequest(request)
        held = false
    }
}
