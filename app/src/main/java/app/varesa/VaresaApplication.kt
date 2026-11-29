package app.varesa

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache

class VaresaApplication : Application(), ImageLoaderFactory {
    override fun newImageLoader(): ImageLoader {
        val appContext = this
        return ImageLoader.Builder(appContext)
            .crossfade(true)
            .memoryCache { MemoryCache.Builder().maxSizePercent(appContext, 0.20).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(appContext.cacheDir.resolve("varesa_image_cache"))
                    .maxSizePercent(0.02)
                    .build()
            }
            .build()
    }
}
