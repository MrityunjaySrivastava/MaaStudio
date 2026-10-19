package com.maastudio.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal val LocalExportViewModel = staticCompositionLocalOf<ExportViewModel?> { null }

/** Activity-owned: rotations and recompositions cannot launch duplicate renders. */
internal class ExportViewModel(context: Context) : ViewModel() {
    private val contextForCleanup = context.applicationContext
    private val exporter = TimelineExporter(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    var documentPlan: ExportPlan? = null
    private var cancellationMessage = "Export cancelled. Your editing sequence is unchanged."
    private val mutableStatus = MutableStateFlow(ExportStatus())
    val status: StateFlow<ExportStatus> = mutableStatus.asStateFlow()
    val unavailableReason: String? get() = exporter.unavailableReason

    init {
        job = scope.launch(start = CoroutineStart.LAZY) {
            mutableStatus.value = ExportStatus(ExportStage.PREPARING, message = "Checking previous export…")
            try {
                exporter.recover()
                mutableStatus.value = ExportStatus()
            } catch (cancelled: CancellationException) {
                mutableStatus.value = ExportStatus(ExportStage.CANCELLED, message = cancellationMessage)
            } catch (exception: Exception) {
                mutableStatus.value = ExportStatus(ExportStage.FAILED, message = exportErrorMessage(exception))
            } finally { job = null }
        }
        job?.start()
    }

    fun start(plan: ExportPlan, legacyDestination: Uri? = null) {
        if (job != null) return
        unavailableReason?.let {
            mutableStatus.value = ExportStatus(ExportStage.FAILED, message = it)
            return
        }
        cancellationMessage = "Export cancelled. Your editing sequence is unchanged."
        mutableStatus.value = ExportStatus(ExportStage.PREPARING, message = "Preparing export…")
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val uri = exporter.export(plan, legacyDestination) { mutableStatus.value = it }
                mutableStatus.value = ExportStatus(ExportStage.SUCCESS, 100,
                    "Your MP4 is saved and ready to share.", uri.toString(), plan.filename)
            } catch (cancelled: CancellationException) {
                mutableStatus.value = ExportStatus(ExportStage.CANCELLED, message = cancellationMessage)
            } catch (exception: Exception) {
                mutableStatus.value = ExportStatus(ExportStage.FAILED, message = exportErrorMessage(exception))
            } finally { job = null }
        }
        job?.start()
    }

    fun cancel(forBackground: Boolean = false) {
        if (forBackground) cancellationMessage = "Export stopped when Maa Studio left the foreground. Keep the app open and try again."
        job?.cancel()
    }

    fun discardDocument(uri: Uri) {
        scope.launch(NonCancellable + Dispatchers.IO) {
            ExportOutputStore(contextForCleanup).deletePending(uri)
        }
    }

    override fun onCleared() { scope.cancel() }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(ExportViewModel::class.java))
            @Suppress("UNCHECKED_CAST")
            return ExportViewModel(context.applicationContext) as T
        }
    }
}
