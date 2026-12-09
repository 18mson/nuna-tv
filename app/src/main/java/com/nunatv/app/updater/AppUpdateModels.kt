package com.nunatv.app.updater

data class UpdateAsset(
    val abi: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long = 0L
)

data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val title: String = "",
    val notes: String = "",
    val publishedAt: String = "",
    val mandatory: Boolean = false,
    val assets: List<UpdateAsset> = emptyList()
)

data class UpdateCheckResult(
    val isUpdateAvailable: Boolean,
    val currentVersionCode: Int,
    val currentVersionName: String,
    val manifest: UpdateManifest? = null,
    val matchedAsset: UpdateAsset? = null,
    val errorMessage: String? = null
) {
    val latestVersionName: String?
        get() = manifest?.versionName
}
