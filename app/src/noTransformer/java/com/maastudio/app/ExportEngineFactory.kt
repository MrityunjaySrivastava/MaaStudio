package com.maastudio.app

import android.content.Context
import java.io.File

internal fun createExportEngine(context: Context): MediaExportEngine = object : MediaExportEngine {
    override val unavailableReason = "MP4 export is unavailable in this build because the video processing library could not be installed. Use a build with Media3 Transformer enabled."

    override suspend fun render(plan: ExportPlan, output: File, onProgress: (Int?) -> Unit): Unit =
        throw ExportFailure(unavailableReason)
}
