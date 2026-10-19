package com.maastudio.app

import java.io.File

internal class ExportFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

internal interface MediaExportEngine {
    val unavailableReason: String?

    /** Suspend until codecs and the MP4 muxer are finalized; cancellation releases them. */
    suspend fun render(plan: ExportPlan, output: File, onProgress: (Int?) -> Unit)
}
