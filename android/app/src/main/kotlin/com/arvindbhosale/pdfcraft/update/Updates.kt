package com.arvindbhosale.pdfcraft.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONException
import org.json.JSONObject

/** A version of the app that can be downloaded. */
data class Release(val versionCode: Int, val versionName: String, val size: Long, val sha256: String)

/** What the person sees of an update. */
sealed interface UpdateState {
    val release: Release

    data class Available(override val release: Release) : UpdateState
    data class Downloading(override val release: Release) : UpdateState
    data class Ready(override val release: Release, val apk: File) : UpdateState
}

/**
 * New versions, from the app's releases on GitHub. The release workflow puts `android-update.json`
 * beside the APK. Android itself refuses an APK that isn't signed with this app's key, so a
 * changed download can't replace the app.
 */
class Updates(private val folder: File, private val releases: String = "https://github.com/arvindbhosale/pdfcraft/releases") {

    /** The latest release if it is newer than `installed`, else null. */
    fun newerThan(installed: Int): Release? {
        val connection = open("$releases/latest/download/android-update.json")
        val text = try {
            // No release yet, or the latest one has nothing for Android.
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_FOUND) return null
            check(connection)
            connection.inputStream.use { String(it.readUpTo(MAX_DESCRIPTION)) }
        } finally {
            connection.disconnect()
        }
        val release = try {
            val json = JSONObject(text)
            Release(json.getInt("versionCode"), json.getString("versionName"), json.getLong("size"), json.getString("sha256"))
        } catch (e: JSONException) {
            throw IOException("the update's description can't be read", e)
        }
        return release.takeIf { it.versionCode > installed }
    }

    /** The APK of `release` if it was already downloaded whole. */
    fun downloaded(release: Release): File? = file(release).takeIf { it.isFile }

    /** Fetch the APK, and keep it only when it is the one that was described. */
    fun download(release: Release): File {
        folder.mkdirs()
        // Earlier versions, and a download that was cut short.
        folder.listFiles()?.forEach { it.delete() }
        val partial = File(folder, "update.partial")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open("$releases/download/android-${release.versionCode}/PDF-Craft.apk")
        try {
            check(connection)
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > release.size) throw IOException("the update is larger than it should be")
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256.lowercase()) throw IOException("the update did not arrive whole")
            val apk = file(release)
            if (!partial.renameTo(apk)) throw IOException("the update can't be stored")
            return apk
        } finally {
            connection.disconnect()
            partial.delete()
        }
    }

    /** Called once the app has been updated: the APK is large. */
    fun clean(installed: Int) {
        folder.listFiles()?.filter { (it.nameWithoutExtension.substringAfterLast('-').toIntOrNull() ?: 0) <= installed }?.forEach { it.delete() }
    }

    private fun file(release: Release) = File(folder, "PDF-Craft-${release.versionCode}.apk")

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 60_000
    }

    private fun check(connection: HttpURLConnection) {
        if (connection.responseCode !in 200..299) throw IOException("GitHub answered with status ${connection.responseCode}")
    }

    private fun InputStream.readUpTo(most: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > most) throw IOException("the update's description is too long")
        }
    }

    private companion object {
        const val MAX_DESCRIPTION = 64 * 1024
    }
}
