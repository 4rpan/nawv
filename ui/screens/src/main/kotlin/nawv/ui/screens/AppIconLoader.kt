package nawv.ui.screens

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nawv.data.model.NawvConfig
import nawv.data.model.SavedGitHubRepo
import nawv.ui.LocalArchiveEntry
import nawv.ui.LocalEntryType
import nawv.ui.theme.LocalGitHubColors

internal object AppIconLoader {

    private const val ICON_SIZE_PX = 128
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024

    private val bitmapCache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val missingKeys = ConcurrentHashMap.newKeySet<String>()

    fun peekCached(
        filePath: String? = null,
        uriString: String? = null,
        sizeBytes: Long = 0L,
        lastModifiedMillis: Long = 0L,
        packageName: String? = null,
        versionCode: Long = 0L
    ): Bitmap? {
        val resolvedPath = resolveLocalFilePath(filePath, uriString)
        if (resolvedPath != null) {
            val apkKey = apkCacheKey(resolvedPath, sizeBytes, lastModifiedMillis)
            bitmapCache.get(apkKey)?.takeUnless { it.isRecycled }?.let { return it }
        }
        val pkg = packageName?.takeIf { it.isNotBlank() }
        if (pkg != null) {
            val pkgKey = packageCacheKey(pkg, versionCode)
            bitmapCache.get(pkgKey)?.takeUnless { it.isRecycled }?.let { return it }
        }
        return null
    }

    suspend fun resolveIcon(
        context: Context,
        filePath: String? = null,
        uriString: String? = null,
        sizeBytes: Long = 0L,
        lastModifiedMillis: Long = 0L,
        packageName: String? = null,
        versionCode: Long = 0L
    ): Bitmap? {
        peekCached(
            filePath = filePath,
            uriString = uriString,
            sizeBytes = sizeBytes,
            lastModifiedMillis = lastModifiedMillis,
            packageName = packageName,
            versionCode = versionCode
        )?.let { return it }

        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            val resolvedPath = resolveLocalFilePath(filePath, uriString)
            if (resolvedPath != null) {
                loadFromApkFile(appContext, resolvedPath, sizeBytes, lastModifiedMillis)?.let {
                    return@withContext it
                }
            }
            val pkg = packageName?.takeIf { it.isNotBlank() }
            if (pkg != null) {
                loadFromInstalledPackage(appContext, pkg, versionCode)?.let {
                    return@withContext it
                }
            }
            null
        }
    }

    private fun loadFromApkFile(
        context: Context,
        filePath: String,
        sizeBytes: Long,
        lastModifiedMillis: Long
    ): Bitmap? {
        val key = apkCacheKey(filePath, sizeBytes, lastModifiedMillis)
        bitmapCache.get(key)?.takeUnless { it.isRecycled }?.let { return it }
        if (key in missingKeys) return null

        val file = File(filePath)
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return null
        }

        val pm = context.packageManager
        val bitmap = runCatching {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(filePath, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(filePath, 0)
            } ?: return@runCatching null

            val appInfo = pkgInfo.applicationInfo ?: return@runCatching null
            appInfo.sourceDir = filePath
            appInfo.publicSourceDir = filePath
            if (!hasDeclaredIcon(appInfo)) return@runCatching null

            val drawable = appInfo.loadIcon(pm) ?: return@runCatching null
            drawableToSquareBitmap(drawable, ICON_SIZE_PX)
        }.getOrNull()

        if (bitmap != null) {
            bitmapCache.put(key, bitmap)
            missingKeys.remove(key)
        } else {
            missingKeys.add(key)
        }
        return bitmap
    }

    private fun loadFromInstalledPackage(
        context: Context,
        packageName: String,
        versionCode: Long
    ): Bitmap? {
        val key = packageCacheKey(packageName, versionCode)
        bitmapCache.get(key)?.takeUnless { it.isRecycled }?.let { return it }
        if (key in missingKeys) return null

        val pm = context.packageManager
        val bitmap = runCatching {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            if (!hasDeclaredIcon(appInfo)) return@runCatching null

            val drawable = pm.getApplicationIcon(appInfo)
            drawableToSquareBitmap(drawable, ICON_SIZE_PX)
        }.getOrNull()

        if (bitmap != null) {
            bitmapCache.put(key, bitmap)
            missingKeys.remove(key)
        } else {
            missingKeys.add(key)
        }
        return bitmap
    }

    private fun hasDeclaredIcon(appInfo: ApplicationInfo): Boolean {
        return appInfo.icon != 0 || appInfo.logo != 0
    }

    private fun resolveLocalFilePath(filePath: String?, uriString: String?): String? {
        if (!filePath.isNullOrBlank()) return filePath
        if (uriString.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        return if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    }

    private fun apkCacheKey(filePath: String, sizeBytes: Long, lastModifiedMillis: Long): String =
        "apk:$filePath:$sizeBytes:$lastModifiedMillis"

    private fun packageCacheKey(packageName: String, versionCode: Long): String =
        "pkg:$packageName:$versionCode"

    private fun drawableToSquareBitmap(drawable: Drawable, sizePx: Int): Bitmap? {
        return runCatching {
            if (drawable is BitmapDrawable) {
                val src = drawable.bitmap
                if (src != null && !src.isRecycled && src.width > 0 && src.height > 0) {
                    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    val scale = minOf(sizePx.toFloat() / src.width, sizePx.toFloat() / src.height)
                    val drawW = (src.width * scale).toInt().coerceAtLeast(1)
                    val drawH = (src.height * scale).toInt().coerceAtLeast(1)
                    val left = (sizePx - drawW) / 2
                    val top = (sizePx - drawH) / 2
                    drawable.setBounds(left, top, left + drawW, top + drawH)
                    drawable.draw(canvas)
                    return@runCatching bitmap
                }
            }

            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val isAdaptive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && drawable is AdaptiveIconDrawable
            val iw = drawable.intrinsicWidth
            val ih = drawable.intrinsicHeight
            if (!isAdaptive && iw > 0 && ih > 0 && iw != ih) {
                val scale = minOf(sizePx.toFloat() / iw, sizePx.toFloat() / ih)
                val drawW = (iw * scale).toInt().coerceAtLeast(1)
                val drawH = (ih * scale).toInt().coerceAtLeast(1)
                val left = (sizePx - drawW) / 2
                val top = (sizePx - drawH) / 2
                drawable.setBounds(left, top, left + drawW, top + drawH)
            } else {
                drawable.setBounds(0, 0, sizePx, sizePx)
            }
            drawable.draw(canvas)
            bitmap
        }.getOrNull()
    }
}

/**
 * Finds the best matching local APK entry for a tracked GitHub repo so Import can display
 * its real icon when already downloaded or installed.
 */
internal fun findMatchingApkForRepo(
    repo: SavedGitHubRepo,
    exploreEntries: List<LocalArchiveEntry>
): LocalArchiveEntry? {
    val apks = exploreEntries.filter { it.type == LocalEntryType.APK }
    if (apks.isEmpty()) return null

    if (repo.lastAssetName.isNotBlank()) {
        apks.firstOrNull {
            it.rawFileName.equals(repo.lastAssetName, ignoreCase = true)
        }?.let { return it }
    }

    val normalizedRepo = normalizeToken(repo.repo)
    if (normalizedRepo.length < 4 || normalizedRepo in GENERIC_REPO_NAMES) return null

    return apks.firstOrNull { entry ->
        val fileBase = normalizeToken(entry.displayName)
        val pkgLeaf = normalizeToken(entry.packageName.orEmpty().substringAfterLast('.'))
        fileBase == normalizedRepo ||
            fileBase.startsWith("$normalizedRepo-") ||
            fileBase.startsWith("${normalizedRepo}_") ||
            fileBase.startsWith("$normalizedRepo.") ||
            pkgLeaf == normalizedRepo ||
            (normalizedRepo.endsWith("app") && pkgLeaf == normalizedRepo.removeSuffix("app").trim('-', '_'))
    }
}

internal fun resolveKnownRepoPackageName(
    context: Context,
    repo: SavedGitHubRepo,
    matchedApk: LocalArchiveEntry?
): String? {
    matchedApk?.packageName?.takeIf { it.isNotBlank() }?.let { return it }
    if (repo.owner.equals(NawvConfig.DEFAULT_GITHUB_OWNER, ignoreCase = true) &&
        repo.repo.equals(NawvConfig.DEFAULT_GITHUB_REPO, ignoreCase = true)
    ) {
        return context.packageName
    }
    return null
}

private val GENERIC_REPO_NAMES = setOf("apps", "app", "android", "release", "releases", "client", "mobile")

private fun normalizeToken(raw: String): String =
    raw.trim().lowercase().replace(Regex("[^a-z0-9._-]+"), "")

@Composable
internal fun rememberResolvedAppIcon(
    filePath: String? = null,
    uriString: String? = null,
    sizeBytes: Long = 0L,
    lastModifiedMillis: Long = 0L,
    packageName: String? = null,
    versionCode: Long = 0L
): Bitmap? {
    val context = LocalContext.current
    val initial = remember(filePath, uriString, sizeBytes, lastModifiedMillis, packageName, versionCode) {
        AppIconLoader.peekCached(
            filePath = filePath,
            uriString = uriString,
            sizeBytes = sizeBytes,
            lastModifiedMillis = lastModifiedMillis,
            packageName = packageName,
            versionCode = versionCode
        )
    }
    var bitmap by remember(filePath, uriString, sizeBytes, lastModifiedMillis, packageName, versionCode) {
        mutableStateOf(initial)
    }

    LaunchedEffect(filePath, uriString, sizeBytes, lastModifiedMillis, packageName, versionCode) {
        if (bitmap == null) {
            bitmap = AppIconLoader.resolveIcon(
                context = context,
                filePath = filePath,
                uriString = uriString,
                sizeBytes = sizeBytes,
                lastModifiedMillis = lastModifiedMillis,
                packageName = packageName,
                versionCode = versionCode
            )
        }
    }

    return bitmap
}

@Composable
internal fun AppIconBadge(
    bitmap: Bitmap?,
    contentDescription: String,
    size: Dp,
    cornerRadius: Dp,
    fallbackIconSize: Dp = size * 0.54f,
    fallbackTint: Color? = null,
    fallbackContainerColor: Color? = null,
    showFallbackBorder: Boolean = true,
    isBusy: Boolean = false,
    busyColor: Color? = null,
    modifier: Modifier = Modifier
) {
    val gh = LocalGitHubColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val effectiveFallbackTint = fallbackTint ?: gh.successFg
    val effectiveFallbackBg = fallbackContainerColor ?: gh.surfaceSubtle
    val effectiveBusyColor = busyColor ?: effectiveFallbackTint

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .then(
                if (bitmap != null) {
                    Modifier.background(Color.Transparent)
                } else {
                    Modifier
                        .background(effectiveFallbackBg)
                        .then(
                            if (showFallbackBorder) {
                                Modifier.border(BorderStroke(0.5.dp, gh.border), shape)
                            } else {
                                Modifier
                            }
                        )
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        when {
            isBusy -> CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = effectiveBusyColor,
                modifier = Modifier.size((size * 0.52f).coerceIn(16.dp, 24.dp))
            )
            bitmap != null -> Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
            )
            else -> Icon(
                imageVector = Icons.Filled.Android,
                contentDescription = contentDescription,
                tint = effectiveFallbackTint,
                modifier = Modifier.size(fallbackIconSize)
            )
        }
    }
}
