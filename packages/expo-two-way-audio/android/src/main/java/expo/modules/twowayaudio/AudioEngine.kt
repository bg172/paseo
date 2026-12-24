import android.annotation.SuppressLint
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh
import kotlin.math.sign
import kotlin.math.abs
import java.nio.ByteOrder
import java.nio.ByteBuffer
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.LinkedList
import java.util.Queue
import java.util.concurrent.Executors
import kotlin.math.pow


class AudioEngine (context: Context) {
    private val SAMPLE_RATE = 16000
    private val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    private val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO

    private lateinit var audioRecord: AudioRecord
    private lateinit var audioManager: AudioManager
    @Volatile private lateinit var audioTrack: AudioTrack
    private var musicMode = false
    private var audioFocusRequest: AudioFocusRequest? = null
    // Held only while a reply plays beside music, so the music gets quieter for that long.
    private var duckRequest: AudioFocusRequest? = null
    @Volatile private var callActive = false
    private var modeListener: Any? = null
    private val heldForCall get() = callActive && pauseOnCall
    private val releaseDuck = Runnable { abandonDuck() }
    // For the steps in between the app lowers the media volume itself and lifts its own voice as much.
    private var volumeBeforeDuck: Int? = null
    private var volumeWhileDuck = 0
    private var duckedBy = 0
    @Volatile private var duckCompensation = 1f
    private val audioSampleQueue: Queue<ByteArray> = LinkedList()
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private val executorServiceMicrophone = Executors.newFixedThreadPool(1)
    private val executorServicePlayback = Executors.newFixedThreadPool(1)
    private enum class CaptureMode { CONVERSATION, DICTATION }
    private var captureMode = CaptureMode.CONVERSATION
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var captureSilenced = false
    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            if (!isRecording || !::audioRecord.isInitialized) return
            val config = configs.firstOrNull { it.clientAudioSessionId == audioRecord.audioSessionId }
                ?: return
            setCaptureSilenced(config.isClientSilenced)
        }
    }
    private val deviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) {
            trackHeadsets(outputDevices())
            if (communicationRouteActive) updateAudioRouting()
        }
        override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
            trackHeadsets(outputDevices())
            if (communicationRouteActive) updateAudioRouting()
        }
    }
    private var communicationRouteActive = false

    companion object {
        /** The output picked by hand in the app (an AudioDeviceInfo id); null = automatic. */
        private const val MUSIC_START_MS = 800L
        private const val DUCK_RELEASE_MS = 1500L
        private const val CALL_MODE_MS = 500L

        // A phone call during a conversation: the session stays. Android mutes our microphone for
        // its length anyway; this also holds the reply until the call is over. Outlives an engine.
        @Volatile var pauseOnCall = true

        // How loud the assistant speaks; 1 plays the audio unchanged.
        @Volatile var playbackGain = 1f

        // By how many dB music beside the voice gets quieter while a reply plays. 0 leaves it, 14 is
        // what Android itself does for may-duck focus.
        @Volatile var duckDecibels = SYSTEM_DUCK_DB
        const val SYSTEM_DUCK_DB = 14
        private const val GAIN_SLICE_BYTES = 3200 // 100 ms of 16 kHz PCM16
        private const val KNEE = 0.7
        @Volatile private var chosenOutputId: Int? = null
        /** Connected headsets (AudioDeviceInfo ids), oldest first: the newest one gets the audio. */
        private val headsets = mutableListOf<Int>()
    }

    /** Voice audio goes to exactly one of these at a time; `selected` marks the one it uses. */
    fun getAudioOutputs(): List<Map<String, Any>> {
        val devices = outputDevices()
        val selected = selectOutput(devices)?.id
        return devices.mapNotNull { device ->
            val type = outputType(device.type) ?: return@mapNotNull null
            mapOf(
                "id" to device.id,
                "type" to type,
                "name" to device.productName.toString(),
                "selected" to (device.id == selected),
            )
        }
    }

    fun setAudioOutput(id: Int) {
        // Count what is connected now as known, so only a later connection overrides this pick.
        trackHeadsets(outputDevices())
        chosenOutputId = id
        if (communicationRouteActive) mainHandler.post { updateAudioRouting() }
    }

    @SuppressLint("NewApi")
    private fun outputDevices(): List<AudioDeviceInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.availableCommunicationDevices
        } else {
            // A2DP and SCO are the same headset here; list it once.
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .filter { outputType(it.type) != null }
                .distinctBy { outputType(it.type) }
        }

    private fun outputType(type: Int): String? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb"
        else -> null
    }

    /** A headset that connects takes over, also from an output picked by hand. */
    private fun trackHeadsets(devices: List<AudioDeviceInfo>): Unit = synchronized(headsets) {
        val present = listOf("wired", "usb", "bluetooth").flatMap { wanted ->
            devices.filter { outputType(it.type) == wanted }.map { it.id }
        }
        headsets.retainAll(present)
        val added = present - headsets.toSet()
        if (added.isNotEmpty()) {
            headsets.addAll(added)
            chosenOutputId = null
        }
    }

    /** The picked output while it is there, else the newest headset, else the phone speaker. */
    private fun selectOutput(devices: List<AudioDeviceInfo>): AudioDeviceInfo? {
        trackHeadsets(devices)
        val newest = synchronized(headsets) { headsets.lastOrNull() }
        return devices.firstOrNull { it.id == chosenOutputId }
            ?: devices.firstOrNull { it.id == newest }
            ?: devices.firstOrNull { outputType(it.type) == "speaker" }
    }
    private var bridgeWindowStartedAtMs = System.currentTimeMillis()
    private var micEvents = 0
    private var micBytes = 0L
    private var playbackEvents = 0
    private var playbackQueuedBytes = 0L
    private var playbackWrites = 0
    private var playbackWriteBytes = 0L

    @Volatile var isRecording = false
    private var isRecordingBeforePause = false
    var isPlaying = false

    // Callbacks
    var onMicDataCallback: ((ByteArray) -> Unit)? = null
    var onInputVolumeCallback: ((Float) -> Unit)? = null
    var onOutputVolumeCallback: ((Float) -> Unit)? = null
    var onAudioInterruptionCallback: ((String) -> Unit)? = null

    init {
        initializeAudio(context)
    }

    private fun flushBridgeStats(reason: String) {
        val now = System.currentTimeMillis()
        val elapsedMs = now - bridgeWindowStartedAtMs
        if (elapsedMs < 1000) {
            return
        }
        Log.d(
            "AudioEngine",
            "[bridge] $reason mic=$micEvents" +
                "ev/${micBytes}B playbackQueue=$playbackEvents" +
                "ev/${playbackQueuedBytes}B playbackWrites=$playbackWrites" +
                "ev/${playbackWriteBytes}B windowMs=$elapsedMs"
        )
        bridgeWindowStartedAtMs = now
        micEvents = 0
        micBytes = 0
        playbackEvents = 0
        playbackQueuedBytes = 0
        playbackWrites = 0
        playbackWriteBytes = 0
    }

    @SuppressLint("NewApi")
    private fun initializeAudio(context:Context) {
        audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        // Initialization must not interrupt music before a capture/playback operation owns a session.
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        audioManager.registerAudioRecordingCallback(recordingCallback, mainHandler)
        // Without focus (beside music) only the mode tells about a call.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = AudioManager.OnModeChangedListener { mode -> onCallState(phoneCallInProgress(mode)) }
            audioManager.addOnModeChangedListener(context.mainExecutor, listener)
            modeListener = listener
        }

        audioTrack = createAudioTrack()
    }

    private fun createAudioTrack(): AudioTrack {
        val bufferSize = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AUDIO_FORMAT
        )

        return AudioTrack(
            AudioAttributes.Builder()
                // Beside music the voice is media too: the call stream has its own, separate volume.
                .setUsage(if (musicMode) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setEncoding(AUDIO_FORMAT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            bufferSize,
            AudioTrack.MODE_STREAM,
            audioManager.generateAudioSessionId()
        )
    }

    /**
     * Voice beside the user's music: no audio focus (it pauses or ducks the music) and no call mode
     * (it lowers the music and moves it to the call route). Chosen when music already plays as a
     * conversation starts, or starts during it.
     */
    @SuppressLint("NewApi")
    private fun setMusicMode(enabled: Boolean) {
        if (musicMode == enabled) return
        musicMode = enabled
        if (enabled) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
            releaseCommunicationRoute()
        }
        val old = audioTrack
        val wasPlaying = old.playState == AudioTrack.PLAYSTATE_PLAYING
        audioTrack = createAudioTrack()
        if (wasPlaying) audioTrack.play()
        old.release()
        Log.i("AudioEngine", "Music mode $enabled")
    }

    @SuppressLint("NewApi")
    private fun updateAudioRouting() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // A2DP is a music output, not a microphone route. Android chooses the matching
            // input for a valid communication sink (including SCO and BLE headsets).
            val selected = selectOutput(audioManager.availableCommunicationDevices)
            val routed = try {
                selected != null && audioManager.setCommunicationDevice(selected)
            } catch (_: IllegalArgumentException) {
                // The device disconnected between enumeration and selection.
                false
            }
            if (!routed) audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            // Before Android 12, A2DP signals a connected headset; start SCO to open its mic.
            val type = selectOutput(outputDevices())?.let { outputType(it.type) }
            @Suppress("DEPRECATION")
            if (type == "bluetooth") audioManager.startBluetoothSco() else audioManager.stopBluetoothSco()
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = type == "speaker"
        }
    }

    @SuppressLint("NewApi")
    private fun activateCommunicationRoute() {
        if (musicMode) return
        communicationRouteActive = true
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        updateAudioRouting()
    }

    @SuppressLint("NewApi")
    private fun releaseCommunicationRoute() {
        if (!communicationRouteActive) return
        communicationRouteActive = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
            @Suppress("DEPRECATION")
            audioManager.stopBluetoothSco()
        }
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    /**
     * Give the complete communication session back once we are neither recording nor playing.
     * Focus pauses the user's music, while MODE_IN_COMMUNICATION and the selected communication
     * device can leave Bluetooth earbuds on their narrow-band call route after capture stops.
     */
    @SuppressLint("NewApi")
    fun releaseAudioSession() {
        if (isRecording || isPlaying) {
            return
        }
        audioFocusRequest?.let { request ->
            audioManager.abandonAudioFocusRequest(request)
            audioFocusRequest = null
        }
        if (::audioTrack.isInitialized) {
            audioTrack.pause()
        }
        releaseCommunicationRoute()
    }

    /**
     * Take the audio session back before playing, mirroring iOS `activateAudioSessionIfNeeded()`.
     *
     * `releaseAudioSession()` abandons focus and pauses the track once we go idle, so a playback
     * turn that starts after that release has to reclaim both. Without this, the assistant's
     * response plays with no focus held and competes with whatever the user is listening to.
     * A null [audioFocusRequest] is what "we released" looks like, so it is the guard against
     * re-requesting focus mid-turn.
     *
     * Focus is best effort here, and deliberately not fatal. `playPCMData` is fire-and-forget
     * from JS — `playAudio()` settles on a duration timer, not on a native ack — so refusing to
     * queue would report a chunk as played that nobody heard. Playing unfocused is what this
     * path did before the session was ever released, and it is the better failure. Leaving the
     * request outstanding instead of abandoning it is also what lets a delayed grant arrive
     * later through the listener, which is the point of `setAcceptsDelayedFocusGain(true)`.
     */
    @SuppressLint("NewApi")
    private fun acquireAudioSessionIfNeeded() {
        if (audioFocusRequest != null) {
            return
        }
        activateCommunicationRoute()
        requestAudioFocus()
        if (::audioTrack.isInitialized) {
            audioTrack.play()
        }
    }

    @SuppressLint("NewApi")
    private fun requestAudioFocus(): Boolean {
        if (musicMode) return true
        audioFocusRequest?.let { request ->
            audioManager.abandonAudioFocusRequest(request)
            audioFocusRequest = null
        }

        lateinit var focusRequest: AudioFocusRequest
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener { focusChange ->
                    if (audioFocusRequest !== focusRequest) return@setOnAudioFocusChangeListener
                    when (focusChange) {
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            Log.d("AudioEngine", "Audio focus gained")
                            if (!phoneCallInProgress()) onCallState(false)
                        }
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            Log.d("AudioEngine", "Audio focus lost")
                            // A music player takes focus for good, and starts to sound only after that.
                            mainHandler.postDelayed({
                                if (audioFocusRequest !== focusRequest) return@postDelayed
                                if (captureMode == CaptureMode.CONVERSATION && phoneCallInProgress()) {
                                    onCallState(true)
                                } else if (captureMode == CaptureMode.CONVERSATION && audioManager.isMusicActive) {
                                    setMusicMode(true)
                                } else {
                                    handleAudioFocusBlocked()
                                }
                            }, MUSIC_START_MS)
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            Log.d("AudioEngine", "Audio focus lost transiently")
                            // The call mode can be set just after the focus is taken.
                            mainHandler.postDelayed({
                                if (audioFocusRequest !== focusRequest) return@postDelayed
                                if (captureMode == CaptureMode.CONVERSATION && phoneCallInProgress()) {
                                    onCallState(true)
                                } else {
                                    handleAudioFocusBlocked()
                                }
                            }, CALL_MODE_MS)
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            Log.d("AudioEngine", "Audio focus duck requested")
                        }
                    }
                }
                .build()

        audioFocusRequest = focusRequest
        val result = audioManager.requestAudioFocus(focusRequest)

        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return true
        }

        Log.w("AudioEngine", "Audio focus request was not granted: $result")
        return false
    }

    private fun handleAudioFocusBlocked() {
        // Focus governs playback. Dictation keeps its AudioRecord alive; Android's
        // recording configuration reports real input silencing and restores it after calls.
        if (captureMode == CaptureMode.DICTATION) {
            stopPlayback()
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
            return
        }
        if (isRecording) {
            stopRecording()
        }
        audioFocusRequest?.let { request ->
            audioManager.abandonAudioFocusRequest(request)
            audioFocusRequest = null
        }
        if (::audioTrack.isInitialized) {
            audioTrack.pause()
        }
        releaseCommunicationRoute()
        audioSampleQueue.clear()
        isPlaying = false
        isRecordingBeforePause = false
        onOutputVolumeCallback?.invoke(0.0F)
        onAudioInterruptionCallback?.let { it("blocked") }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    @SuppressLint("MissingPermission")
    private fun startRecording(requestFocus: Boolean = true): Boolean {
        // Not while a reply plays: that is our own sound, and the mode was chosen when it began.
        if (!isPlaying) setMusicMode(captureMode == CaptureMode.CONVERSATION && audioManager.isMusicActive)
        if (captureMode == CaptureMode.CONVERSATION) activateCommunicationRoute()
        if (requestFocus && !requestAudioFocus()) {
            handleAudioFocusBlocked()
            if (captureMode == CaptureMode.CONVERSATION) return false
        }

        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        audioRecord = AudioRecord(
            if (captureMode == CaptureMode.DICTATION) MediaRecorder.AudioSource.VOICE_RECOGNITION
            else MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize
        )

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            throw RuntimeException("Audio Record can't initialize!")
        }

        if (captureMode == CaptureMode.CONVERSATION && AcousticEchoCanceler.isAvailable()){
            echoCanceler = AcousticEchoCanceler.create(audioRecord.audioSessionId)
            if (echoCanceler != null) {
                echoCanceler?.enabled = true
                Log.i("AudioEngine", "Echo Canceler enabled")
            }
        }

        if (captureMode == CaptureMode.CONVERSATION && NoiseSuppressor.isAvailable()){
            noiseSuppressor = NoiseSuppressor.create(audioRecord.audioSessionId)
            if (noiseSuppressor != null) {
                noiseSuppressor?.enabled = true
                Log.i("AudioEngine", "Noise Suppressor enabled")
            }
        }

        audioRecord.startRecording()
        isRecording = true
        setCaptureSilenced(audioRecord.activeRecordingConfiguration?.isClientSilenced ?: false)
        startMicSampleTap(audioRecord)
        return true
    }

    private fun setCaptureSilenced(silenced: Boolean) {
        if (captureSilenced == silenced) return
        captureSilenced = silenced
        if (silenced) onInputVolumeCallback?.invoke(0.0F)
        onAudioInterruptionCallback?.invoke(if (silenced) "capture_paused" else "capture_resumed")
    }

    private fun startMicSampleTap(recorder: AudioRecord){
        executorServiceMicrophone.execute {
            val buffer = ByteArray(1024)
            try {
                while (isRecording && audioRecord === recorder) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (!isRecording || audioRecord !== recorder) break
                    // Nothing of a phone call reaches the assistant.
                    if (callActive) continue
                    if (read < 0) throw IllegalStateException("AudioRecord read failed: $read")
                    if (read > 0 && !captureSilenced) {
                        val data = buffer.copyOf(read)
                        micEvents += 1
                        micBytes += data.size.toLong()
                        flushBridgeStats("mic")
                        val micVolume = calculateRMSLevel(data)
                        onInputVolumeCallback?.invoke(micVolume)
                        onMicDataCallback?.invoke(data)
                    }
                }
                Log.d("AudioEngine", "Mic sample tap stopped.")
            }catch (e: Exception){
                Log.e("AudioEngine", "Error reading mic sample data", e)
                mainHandler.post {
                    if (isRecording && audioRecord === recorder) {
                        stopRecording()
                        releaseAudioSession()
                        onAudioInterruptionCallback?.invoke("blocked")
                    }
                }
            }
        }
    }

    private fun stopRecording() {
        if (!isRecording) return
        isRecording = false
        if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            audioRecord.stop()
        }
        audioRecord.release()
        echoCanceler?.release()
        echoCanceler = null
        noiseSuppressor?.release()
        noiseSuppressor = null
        setCaptureSilenced(false)
        onInputVolumeCallback?.invoke(0.0F)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun startDictation(): Boolean {
        isRecordingBeforePause = false
        if (isRecording) return true
        captureMode = CaptureMode.DICTATION
        return startRecording()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun toggleRecording(value: Boolean): Boolean {
        isRecordingBeforePause = false
        if (value == isRecording) return isRecording

        if (value) {
            captureMode = CaptureMode.CONVERSATION
            return startRecording()
        } else {
            stopRecording()
        }

        isRecording = value
        return isRecording
    }

    @SuppressLint("NewApi")
    private fun duckMusic() {
        mainHandler.removeCallbacks(releaseDuck)
        val decibels = duckDecibels
        // The level was changed since the music was lowered: start again from the user's volume.
        if (duckedBy != 0 && duckedBy != decibels) abandonDuck()
        if (!musicMode || decibels <= 0) return
        if (decibels < SYSTEM_DUCK_DB) {
            lowerMusicVolume(decibels)
            return
        }
        if (duckRequest != null) return
        duckedBy = decibels
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { }
            .build()
        duckRequest = request
        audioManager.requestAudioFocus(request)
    }

    @SuppressLint("NewApi")
    private fun lowerMusicVolume(decibels: Int) {
        // Volume in dB is known from Android 9 on; before that only the system amount exists.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || volumeBeforeDuck != null) return
        val stream = AudioManager.STREAM_MUSIC
        val device = audioTrack.routedDevice?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val current = audioManager.getStreamVolume(stream)
        val currentDb = audioManager.getStreamVolumeDb(stream, current, device)
        var index = current
        while (index > 1 && audioManager.getStreamVolumeDb(stream, index, device) > currentDb - decibels) index--
        if (index == current) return
        duckCompensation = 10f.pow((currentDb - audioManager.getStreamVolumeDb(stream, index, device)) / 20f)
        audioManager.setStreamVolume(stream, index, 0)
        volumeBeforeDuck = current
        volumeWhileDuck = index
        duckedBy = decibels
    }

    private fun restoreMusicVolume() {
        val before = volumeBeforeDuck ?: return
        // Not if the user has turned the volume in the meantime.
        if (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == volumeWhileDuck) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, before, 0)
        }
        volumeBeforeDuck = null
        duckCompensation = 1f
    }

    @SuppressLint("NewApi")
    private fun abandonDuck() {
        mainHandler.removeCallbacks(releaseDuck)
        restoreMusicVolume()
        duckedBy = 0
        duckRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        duckRequest = null
    }

    private fun phoneCallInProgress(mode: Int = audioManager.mode): Boolean =
        mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_CALL_SCREENING

    @SuppressLint("NewApi")
    private fun onCallState(active: Boolean) {
        if (active == callActive) return
        callActive = active
        Log.i("AudioEngine", "Phone call active: $active")
        if (!::audioTrack.isInitialized) return
        if (active) {
            if (pauseOnCall) audioTrack.pause()
            return
        }
        // The call took the route and the focus with it.
        if (captureMode == CaptureMode.CONVERSATION && isRecording) {
            releaseCommunicationRoute()
            activateCommunicationRoute()
            requestAudioFocus()
            audioTrack.play()
        }
    }

    @SuppressLint("NewApi")
    fun playPCMData(data: ByteArray) {
        acquireAudioSessionIfNeeded()
        duckMusic()
        if (!heldForCall) audioTrack.play()
        audioSampleQueue.add(data)
        playbackEvents += 1
        playbackQueuedBytes += data.size.toLong()
        Log.d(
            "AudioEngine",
            "playPCMData queued bytes=${data.size} queueSize=${audioSampleQueue.size} " +
                "head=${data.take(12).joinToString(" ") { byte -> "%02x".format(byte.toInt() and 0xff) }}"
        )
        flushBridgeStats("queue")
        if (!isPlaying) {
            playAudioFromSampleQueue()
        }
    }

    private fun playAudioFromSampleQueue() {
        executorServicePlayback.execute{
            isPlaying = true
            try {
                while (audioSampleQueue.isNotEmpty()){
                    while (heldForCall && isPlaying) Thread.sleep(200)
                    val data = audioSampleQueue.poll()
                    if (data != null){
                        playSample(data)
                        val audioVolume = calculateRMSLevel(data)
                        onOutputVolumeCallback?.invoke(audioVolume)
                    }else{
                        break
                    }
                }
            }catch (e: Exception){
                Log.e("AudioEngine", "Error playing audio", e)
                e.printStackTrace()
            }finally {
                isPlaying = false
                onOutputVolumeCallback?.invoke(0.0F)
                // The track still holds the end of the sentence, and the next one follows shortly.
                mainHandler.postDelayed(releaseDuck, DUCK_RELEASE_MS)
            }
        }
    }

    /** Little-endian PCM16 at the chosen level, peaks rounded off instead of clipped. */
    private fun scaled(data: ByteArray, offset: Int, length: Int): ByteArray {
        val slice = data.copyOfRange(offset, offset + length)
        val gain = playbackGain * duckCompensation
        if (gain == 1f) return slice
        val samples = ByteBuffer.wrap(slice).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until slice.size - 1 step 2) {
            var value = samples.getShort(i) / 32768.0 * gain
            val size = abs(value)
            if (size > KNEE) value = sign(value) * (KNEE + (1 - KNEE) * tanh((size - KNEE) / (1 - KNEE)))
            samples.putShort(i, (value * 32767).roundToInt().toShort())
        }
        return slice
    }

    private fun playSample(data: ByteArray) {
        // Scaled slice by slice as it goes out, so a new level is heard within the sentence.
        var written = 0
        while (written < data.size) {
            val length = minOf(GAIN_SLICE_BYTES, data.size - written)
            val result = audioTrack.write(scaled(data, written, length), 0, length)
            if (result <= 0) break
            written += result
        }
        playbackWrites += 1
        playbackWriteBytes += written.coerceAtLeast(0).toLong()
        Log.d(
            "AudioEngine",
            "playSample wrote=$written requested=${data.size} playState=${audioTrack.playState} " +
                "queueSize=${audioSampleQueue.size}"
        )
        flushBridgeStats("write")
    }

    fun bypassVoiceProcessing(bypass: Boolean) {
        if (bypass) {
            echoCanceler?.enabled = false
            noiseSuppressor?.enabled = false
        } else {
            echoCanceler?.enabled = true
            noiseSuppressor?.enabled = true
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun pauseRecordingAndPlayer() {
        isRecordingBeforePause = isRecording
        stopRecording()
        audioTrack.pause()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun resumeRecordingAndPlayer() {
        val wasRecordingBeforePause = isRecordingBeforePause
        // Only take the session back if something was actually live when we backgrounded. The
        // activity lifecycle listener calls this on every onResume, so requesting
        // AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE unconditionally re-paused the user's music every
        // time the app came to the foreground — the exact symptom this change exists to remove.
        if (!wasRecordingBeforePause && !isPlaying) {
            return
        }
        isRecordingBeforePause = false
        if (wasRecordingBeforePause) {
            // Returning from music controls must not pause music the user explicitly resumed.
            if (!startRecording(requestFocus = captureMode == CaptureMode.CONVERSATION)) return
        } else {
            activateCommunicationRoute()
            if (!requestAudioFocus()) {
                handleAudioFocusBlocked()
                return
            }
        }
        if (captureMode == CaptureMode.CONVERSATION) audioTrack.play()
    }

    fun stopPlayback() {
        abandonDuck()
        audioSampleQueue.clear()
        audioTrack.pause()
        audioTrack.flush()
        isPlaying = false
        onOutputVolumeCallback?.invoke(0.0F)
        Log.d("AudioEngine", "Playback stopped")
    }

    fun pausePlayback() {
        audioTrack.pause()
        Log.d("AudioEngine", "Playback paused")
    }

    @SuppressLint("NewApi")
    fun resumePlayback() {
        acquireAudioSessionIfNeeded()
        audioTrack.play()
        Log.d("AudioEngine", "Playback resumed")
    }

    @SuppressLint("NewApi")
    fun tearDown() {
        abandonDuck()
        stopRecording()
        audioTrack.stop()
        releaseCommunicationRoute()
        audioFocusRequest?.let { request ->
            audioManager.abandonAudioFocusRequest(request)
        }
        audioFocusRequest = null
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        audioManager.unregisterAudioRecordingCallback(recordingCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let { audioManager.removeOnModeChangedListener(it) }
        }
        audioTrack.release()
        executorServiceMicrophone.shutdownNow()
        executorServicePlayback.shutdownNow()
    }


    private fun calculateRMSLevel(buffer: ByteArray): Float {
        val epsilon = 1e-5f // To avoid log(0)

        // Convert ByteArray to FloatArray by treating each pair of bytes as a single 16-bit PCM sample
        val floatBuffer = FloatArray(buffer.size / 2)
        for (i in floatBuffer.indices) {
            // Combine two bytes into a 16-bit signed integer
            val sample = (buffer[i * 2].toInt() or (buffer[i * 2 + 1].toInt() shl 8)).toShort()
            // Normalize sample to -1.0 to 1.0 range for FloatArray
            floatBuffer[i] = sample / 32768.0f
        }

        // Calculate RMS value
        val rmsValue = kotlin.math.sqrt(floatBuffer.fold(0f) { acc, sample -> acc + sample * sample } / floatBuffer.size)

        // Convert to decibels
        val dbValue = 20 * kotlin.math.log10(maxOf(rmsValue, epsilon))

        // Normalize decibel value to 0-1 range
        // Assuming minimum audible is -80dB and maximum is 0dB
        val minDb = -80.0f
        val normalizedValue = maxOf(0.0f, minOf(1.0f, (dbValue - minDb) / kotlin.math.abs(minDb)))

        // Optional: Apply exponential factor to push smaller values down
        val expFactor = 2.0f // Adjust this value to change the curve
        val adjustedValue = normalizedValue.pow(expFactor)

        return adjustedValue
    }

}
