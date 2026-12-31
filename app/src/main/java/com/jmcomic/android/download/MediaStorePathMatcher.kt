package com.jmcomic.android.download

/** Pure path comparison used before deleting or skipping a MediaStore entry. */
object MediaStorePathMatcher {

    /**
     * Only an exact relative-path match identifies our own download. Treating
     * an empty stored path as a wildcard matches unrelated files in Download/
     * or the camera roll and can delete them when overwriting.
     */
    fun matches(relativePath: String, storedPath: String?): Boolean {
        val normalized = storedPath.orEmpty().trimEnd('/')
        return normalized == relativePath.trimEnd('/')
    }
}
