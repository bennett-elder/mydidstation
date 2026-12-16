package com.willingtocode.mydidstation

import android.media.MediaPlayer
import java.io.File
import java.io.IOException

/**
 * Where downloaded recordings wait between plays.
 *
 * The cache is the OS's to evict, so a file going missing is ordinary rather than an
 * error: [existing] reports whether the bytes are still there and the caller downloads
 * again when they are not. Nothing here touches the network.
 *
 * The folder is part of the file name because the API moves a message between INBOX and
 * Old when it is marked listened, so the same message number can describe two different
 * files and a stale copy under the old folder must not be played as the new one.
 */
class VoicemailCache(private val root: File) {

    private fun dir(): File = File(root, "voicemail").apply { mkdirs() }

    /**
     * The file for one recording, named by what the message *is* rather than by where it sits.
     *
     * The provider reuses message numbers: measured 2026-11-29, number 69 held a recording from
     * the 19th in the morning and a new one from the same day in the evening. A name built from
     * the number therefore pointed at another person's message once the slot was reused, so the
     * date and caller are the key instead.
     */
    private fun name(mailbox: String, date: String, callerId: String): String {
        val stamp = date.filter { it.isDigit() }.ifBlank { "nodate" }
        val who = callerId.filter { it.isDigit() }.ifBlank { "unknown" }
        return "$mailbox-$stamp-$who.mp3"
    }

    fun file(mailbox: String, date: String, callerId: String): File =
        File(dir(), name(mailbox, date, callerId))

    /** The file when it still holds bytes, null when it is missing or was evicted. */
    fun existing(mailbox: String, date: String, callerId: String): File? =
        file(mailbox, date, callerId).takeIf { it.isFile && it.length() > 0 }

    /**
     * Writes the bytes and returns the file.
     *
     * A half-written file must never be playable, so the bytes land in a `.part` and are
     * renamed into place. Afterwards the oldest files are dropped until the cache is back
     * under [maxBytes], which is what keeps an always-open Voicemail tab from filling the
     * phone one recording at a time.
     */
    fun write(mailbox: String, date: String, callerId: String, bytes: ByteArray): File {
        val target = file(mailbox, date, callerId)
        val temp = File(target.parentFile, target.name + ".part")
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) throw IOException("could not store ${target.name}")
        }
        trim(target)
        return target
    }

    fun files(): List<File> = dir().listFiles()?.filter { it.isFile } ?: emptyList()

    fun sizeBytes(): Long = files().sumOf { it.length() }

    /** How many recordings are on the device, for the storage row. */
    fun count(): Int = files().size

    fun clear() {
        files().forEach { it.delete() }
    }

    /** Drops the oldest files, never [keep], until the cache is under the cap. */
    private fun trim(keep: File) {
        var total = sizeBytes()
        if (total <= maxBytes) return
        val oldestFirst = files().filter { it != keep }.sortedBy { it.lastModified() }
        for (file in oldestFirst) {
            if (total <= maxBytes) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    companion object {
        /**
         * How much cached audio to hold. A ten minute recording is about 1.8 MB, so this
         * is dozens of messages on a phone where the cache is the smallest place to spend.
         */
        const val MAX_BYTES: Long = 64L * 1024 * 1024
    }

    private val maxBytes: Long = MAX_BYTES
}

/**
 * Whether a download's real length agrees with the length the listing reported.
 *
 * Two voicemails never share a timestamp and a caller, so resolution is what protects playback;
 * this is the last check on the bytes themselves. A length that could not be read is 0, and
 * treating that as a mismatch would refuse a recording the platform simply failed to decode, so
 * only two real numbers can disagree.
 */
internal fun lengthAgrees(listedSeconds: Int, actualSeconds: Int): Boolean {
    if (listedSeconds <= 0 || actualSeconds <= 0) return true
    return kotlin.math.abs(actualSeconds - listedSeconds) <= LENGTH_SLACK_SECONDS
}

/** How far the decoded length may differ from the reported one before the audio is refused. */
internal const val LENGTH_SLACK_SECONDS = 2

/**
 * How long the audio in [file] actually plays, or 0 when it cannot be read.
 *
 * Used to check a download against the length the listing reported. The provider reuses message
 * numbers, so a file fetched by slot alone can be somebody else's message, and the length is the
 * one thing about the bytes that the list's metadata can confirm.
 */
internal fun audioDurationMs(file: File): Int {
    val player = MediaPlayer()
    return try {
        player.setDataSource(file.absolutePath)
        player.prepare()
        player.duration
    } catch (e: Exception) {
        0
    } finally {
        runCatching { player.release() }
    }
}

/**
 * Plays one cached recording at a time.
 *
 * MediaPlayer needs a file rather than the API's base64, which is why playback goes
 * through [VoicemailCache]. Callers must call [stop] when they leave the screen.
 */
class VoicemailPlayer {

    private var player: MediaPlayer? = null

    /**
     * Starts [file], stopping whatever was playing.
     *
     * [onDone] runs when the recording ends or the player fails, so a screen can clear
     * its "playing" state without polling. A failure to start is thrown, not reported:
     * the caller has a screen to say so on.
     */
    fun play(file: File, onDone: () -> Unit) {
        stop()
        val created = MediaPlayer()
        try {
            created.setOnCompletionListener { onDone() }
            created.setOnErrorListener { _, _, _ ->
                stop()
                onDone()
                true
            }
            created.setDataSource(file.absolutePath)
            created.prepare()
            created.start()
        } catch (e: Exception) {
            runCatching { created.release() }
            throw e
        }
        player = created
    }

    fun pause() {
        player?.let { if (it.isPlaying) it.pause() }
    }

    fun resume() {
        player?.let { if (!it.isPlaying) it.start() }
    }

    fun isPaused(): Boolean = player?.let { !it.isPlaying } ?: false

    /**
     * Moves by [seconds] from where it is, clamped to the recording.
     *
     * Long recordings are the reason this exists: scrubbing a two minute message by
     * replaying it from the top is not a usable thing to ask of anyone.
     */
    fun seekBy(seconds: Int) {
        val current = player ?: return
        val duration = runCatching { current.duration }.getOrDefault(0)
        if (duration <= 0) return
        val target = (current.currentPosition + seconds * 1000).coerceIn(0, duration)
        current.seekTo(target)
    }

    fun durationMs(): Int = player?.let { runCatching { it.duration }.getOrDefault(0) } ?: 0

    fun positionMs(): Int = player?.let { runCatching { it.currentPosition }.getOrDefault(0) } ?: 0

    fun stop() {
        player?.let {
            runCatching { if (it.isPlaying) it.stop() }
            runCatching { it.release() }
        }
        player = null
    }
}
