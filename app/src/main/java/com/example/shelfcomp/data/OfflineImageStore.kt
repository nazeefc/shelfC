package com.example.shelfcomp.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

enum class ImageKind(val label: String) {
    PLANOGRAM("Planogram"),
    AFTER("After Image")
}

enum class ImageSourceType {
    MISSING,
    REMOTE_URL,
    CONTENT_URI,
    LOCAL_FILE
}

data class OfflineImageEvidence(
    val displayId: String,
    val store: String,
    val team: Int,
    val kind: ImageKind,
    val source: String,
    val localFile: File,
    val sourceVersion: String,
    val contentHash: String,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val isDurable: Boolean
)

data class OfflineDisplayEvidence(
    val displayId: String,
    val store: String,
    val team: Int,
    val planogram: OfflineImageEvidence?,
    val afterImage: OfflineImageEvidence?,
    val issues: List<String>
) {
    val isReadyForOfflineComparison: Boolean
        get() = planogram != null && afterImage != null
}

object ImageVersioning {
    fun sourceType(source: String?): ImageSourceType = when {
        source.isNullOrBlank() -> ImageSourceType.MISSING
        source.startsWith("http://", ignoreCase = true) ||
            source.startsWith("https://", ignoreCase = true) -> ImageSourceType.REMOTE_URL
        source.startsWith("content://", ignoreCase = true) -> ImageSourceType.CONTENT_URI
        else -> ImageSourceType.LOCAL_FILE
    }

    fun cacheKey(displayId: String, kind: ImageKind): String {
        val safeId = displayId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return safeId + "_" + kind.name.lowercase(Locale.US)
    }

    fun contentHash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun localSourceVersion(file: File): String =
        "file|" + file.absolutePath + "|" + file.length() + "|" +
            file.lastModified() + "|" + contentHash(file)

    fun remoteSourceVersion(source: String, version: String?): String =
        "remote|" + source + "|" + (version ?: "")

    fun contentUriSourceVersion(source: String, version: String?): String =
        "content|" + source + "|" + (version ?: "")
}

class OfflineImageStore(context: Context) {
    private val appContext = context.applicationContext
    private val rootDirectory = File(appContext.filesDir, "offline_image_evidence")

    suspend fun resolve(display: DisplayEntity): OfflineDisplayEvidence =
        withContext(Dispatchers.IO) {
            val issues = mutableListOf<String>()
            val planogram = resolveImage(
                display = display,
                kind = ImageKind.PLANOGRAM,
                source = display.planogramUrl,
                version = null,
                issues = issues
            )
            val afterImage = resolveImage(
                display = display,
                kind = ImageKind.AFTER,
                source = display.afterImagePath,
                version = display.afterImageTime,
                issues = issues
            )
            OfflineDisplayEvidence(
                displayId = display.displayId,
                store = display.store,
                team = display.team,
                planogram = planogram,
                afterImage = afterImage,
                issues = issues
            )
        }

    suspend fun prepare(
        display: DisplayEntity,
        forceRefresh: Boolean = false
    ): OfflineDisplayEvidence = withContext(Dispatchers.IO) {
        val issues = mutableListOf<String>()
        val planogram = prepareImage(
            display = display,
            kind = ImageKind.PLANOGRAM,
            source = display.planogramUrl,
            version = null,
            forceRefresh = forceRefresh,
            issues = issues
        )
        val afterImage = prepareImage(
            display = display,
            kind = ImageKind.AFTER,
            source = display.afterImagePath,
            version = display.afterImageTime,
            forceRefresh = forceRefresh,
            issues = issues
        )
        OfflineDisplayEvidence(
            displayId = display.displayId,
            store = display.store,
            team = display.team,
            planogram = planogram,
            afterImage = afterImage,
            issues = issues
        )
    }

    private fun resolveImage(
        display: DisplayEntity,
        kind: ImageKind,
        source: String?,
        version: String?,
        issues: MutableList<String>
    ): OfflineImageEvidence? {
        return when (ImageVersioning.sourceType(source)) {
            ImageSourceType.MISSING -> {
                issues += kind.label + " is missing"
                null
            }

            ImageSourceType.LOCAL_FILE -> {
                val file = localFile(source)
                if (file == null || !file.isFile || !file.canRead()) {
                    issues += kind.label + " local file is unreadable"
                    null
                } else {
                    evidenceFromFile(
                        display = display,
                        kind = kind,
                        source = source.orEmpty(),
                        sourceVersion = ImageVersioning.localSourceVersion(file),
                        file = file,
                        isDurable = isAppPrivate(file)
                    )
                }
            }

            ImageSourceType.REMOTE_URL,
            ImageSourceType.CONTENT_URI -> {
                val sourceText = source.orEmpty()
                val sourceVersion = if (
                    ImageVersioning.sourceType(source) == ImageSourceType.REMOTE_URL
                ) {
                    ImageVersioning.remoteSourceVersion(sourceText, version)
                } else {
                    ImageVersioning.contentUriSourceVersion(sourceText, version)
                }
                val cached = readCachedEvidence(
                    display = display,
                    kind = kind,
                    source = sourceText,
                    sourceVersion = sourceVersion
                )
                if (cached == null) {
                    issues += kind.label + " is not saved for offline use"
                }
                cached
            }
        }
    }

    private fun prepareImage(
        display: DisplayEntity,
        kind: ImageKind,
        source: String?,
        version: String?,
        forceRefresh: Boolean,
        issues: MutableList<String>
    ): OfflineImageEvidence? {
        val type = ImageVersioning.sourceType(source)
        if (type == ImageSourceType.MISSING) {
            issues += kind.label + " is missing"
            return null
        }

        val sourceText = source.orEmpty()
        return try {
            val sourceFile = if (type == ImageSourceType.LOCAL_FILE) localFile(source) else null
            if (type == ImageSourceType.LOCAL_FILE &&
                (sourceFile == null || !sourceFile.isFile || !sourceFile.canRead())
            ) {
                issues += kind.label + " local file is unreadable"
                return null
            }

            val sourceVersion = when (type) {
                ImageSourceType.LOCAL_FILE ->
                    ImageVersioning.localSourceVersion(sourceFile!!)
                ImageSourceType.REMOTE_URL ->
                    ImageVersioning.remoteSourceVersion(sourceText, version)
                ImageSourceType.CONTENT_URI ->
                    ImageVersioning.contentUriSourceVersion(sourceText, version)
                ImageSourceType.MISSING -> error("Missing source handled above")
            }

            val key = ImageVersioning.cacheKey(display.displayId, kind)
            val directory = File(rootDirectory, display.displayId.safeFileName())
            val target = File(directory, key + ".image")
            val metadata = File(directory, key + ".json")

            if (!forceRefresh && target.isFile && metadata.isFile) {
                val cached = readCachedEvidence(
                    display = display,
                    kind = kind,
                    source = sourceText,
                    sourceVersion = sourceVersion
                )
                if (cached != null) return cached
            }

            directory.mkdirs()
            target.delete()
            metadata.delete()

            val localFile = when (type) {
                ImageSourceType.LOCAL_FILE -> {
                    if (isAppPrivate(sourceFile!!)) {
                        sourceFile
                    } else {
                        sourceFile.copyTo(target, overwrite = true)
                        target
                    }
                }

                ImageSourceType.CONTENT_URI -> {
                    val input = appContext.contentResolver.openInputStream(Uri.parse(sourceText))
                        ?: throw IOException("Could not open content URI")
                    input.use { stream ->
                        target.outputStream().buffered().use { output ->
                            stream.copyTo(output)
                        }
                    }
                    target
                }

                ImageSourceType.REMOTE_URL -> {
                    download(sourceText, target)
                    target
                }

                ImageSourceType.MISSING -> error("Missing source handled above")
            }

            val evidence = evidenceFromFile(
                display = display,
                kind = kind,
                source = sourceText,
                sourceVersion = sourceVersion,
                file = localFile,
                isDurable = isAppPrivate(localFile)
            )
            if (localFile == target) {
                writeMetadata(metadata, evidence)
            }
            evidence
        } catch (error: Exception) {
            issues += kind.label + " could not be prepared: " +
                (error.message ?: "unknown error")
            null
        }
    }

    private fun readCachedEvidence(
        display: DisplayEntity,
        kind: ImageKind,
        source: String,
        sourceVersion: String
    ): OfflineImageEvidence? {
        val key = ImageVersioning.cacheKey(display.displayId, kind)
        val directory = File(rootDirectory, display.displayId.safeFileName())
        val target = File(directory, key + ".image")
        val metadataFile = File(directory, key + ".json")
        if (!target.isFile || !metadataFile.isFile) return null

        return try {
            val metadata = JSONObject(metadataFile.readText())
            if (
                metadata.optString("displayId") != display.displayId ||
                metadata.optString("store") != display.store ||
                metadata.optInt("team") != display.team ||
                metadata.optString("kind") != kind.name ||
                metadata.optString("source") != source ||
                metadata.optString("sourceVersion") != sourceVersion ||
                metadata.optString("localPath") != target.absolutePath
            ) {
                return null
            }

            val expectedHash = metadata.optString("contentHash")
            val actualHash = ImageVersioning.contentHash(target)
            if (expectedHash.isBlank() || expectedHash != actualHash) return null

            evidenceFromFile(
                display = display,
                kind = kind,
                source = source,
                sourceVersion = sourceVersion,
                file = target,
                isDurable = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun evidenceFromFile(
        display: DisplayEntity,
        kind: ImageKind,
        source: String,
        sourceVersion: String,
        file: File,
        isDurable: Boolean
    ): OfflineImageEvidence {
        val (width, height) = imageDimensions(file)
        val rotation = try {
            ExifInterface(file).rotationDegrees
        } catch (_: Exception) {
            0
        }
        return OfflineImageEvidence(
            displayId = display.displayId,
            store = display.store,
            team = display.team,
            kind = kind,
            source = source,
            localFile = file,
            sourceVersion = sourceVersion,
            contentHash = ImageVersioning.contentHash(file),
            width = width,
            height = height,
            rotationDegrees = rotation,
            isDurable = isDurable
        )
    }

    private fun writeMetadata(file: File, evidence: OfflineImageEvidence) {
        file.parentFile?.mkdirs()
        file.writeText(
            JSONObject()
                .put("displayId", evidence.displayId)
                .put("store", evidence.store)
                .put("team", evidence.team)
                .put("kind", evidence.kind.name)
                .put("source", evidence.source)
                .put("sourceVersion", evidence.sourceVersion)
                .put("contentHash", evidence.contentHash)
                .put("localPath", evidence.localFile.absolutePath)
                .toString()
        )
    }

    private fun download(source: String, target: File) {
        val connection = (URL(source).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IOException("HTTP " + connection.responseCode)
            }
            connection.inputStream.use { input ->
                target.outputStream().buffered().use { output ->
                    input.copyTo(output)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun localFile(source: String?): File? {
        if (source.isNullOrBlank()) return null
        return if (source.startsWith("file://", ignoreCase = true)) {
            Uri.parse(source).path?.let(::File)
        } else {
            File(source)
        }
    }

    private fun isAppPrivate(file: File): Boolean {
        val privateRoot = appContext.filesDir.canonicalFile
        val candidate = file.canonicalFile
        return candidate.path == privateRoot.path ||
            candidate.path.startsWith(privateRoot.path + File.separator)
    }

    private fun imageDimensions(file: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth.coerceAtLeast(0) to options.outHeight.coerceAtLeast(0)
    }

    private fun String.safeFileName(): String =
        replace(Regex("[^A-Za-z0-9._-]"), "_")
}
