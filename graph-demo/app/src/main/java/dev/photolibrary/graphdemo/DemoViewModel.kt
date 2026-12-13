package dev.photolibrary.graphdemo

import android.app.Activity
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class RemoteState(
    val busy: Boolean = false,
    val signedIn: Boolean = false,
    val notice: String = "",
    val drive: Drive? = null,
    val folders: DeviceFolders? = null,
    val devices: List<DriveItem> = emptyList(),
    val device: DriveItem? = null,
    val images: List<DriveItem> = emptyList(),
    val image: DriveItem? = null,
    val thumbnail: Bitmap? = null,
    val uploaded: UploadEvidence? = null,
    val downloaded: Digest? = null,
    val requests: List<String> = emptyList(),
)

@HiltViewModel
internal class DemoViewModel @Inject constructor(private val repository: DemoRepository) : ViewModel() {
    val configured = repository.configured
    val local = repository.localState.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val mutable = MutableStateFlow(RemoteState())
    val state = mutable.asStateFlow()

    init {
        run("读取本机状态") {
            repository.initializeLocal()
            val signedIn = repository.signedIn()
            mutable.update { it.copy(signedIn = signedIn, notice = "") }
        }
    }

    fun worker() = run("运行 WorkManager") {
        repository.initializeLocal()
        repository.runWorker()
        success("本地任务已入队")
    }

    fun signIn(activity: Activity) = run("Microsoft 登录") {
        repository.signIn(activity)
        mutable.value = RemoteState(busy = true, signedIn = true, notice = "已登录，可读取 OneDrive")
    }

    fun signOut() = run("退出登录") {
        repository.signOut()
        mutable.value = RemoteState(busy = true, notice = "已退出")
    }

    fun readDrive() = cloud("读取 Drive") { drive ->
        mutable.update { it.copy(drive = drive, notice = "Drive 和根目录读取成功") }
    }

    fun initialize() = cloud("初始化设备目录") { drive ->
        val folders = initialize(drive, repository.uuid())
        mutable.update { it.copy(drive = drive, folders = folders, notice = "本机目录可用") }
    }

    fun upload() = cloud("上传并核验样例") { drive ->
        val uploaded = upload(drive, repository.uuid(), repository.sample())
        mutable.update {
            it.copy(drive = drive, uploaded = uploaded, notice = "独立读取确认了上传文件的 ID、归属和大小")
        }
    }

    fun browse() = cloud("枚举设备目录") { drive ->
        val devices = deviceDirectories(drive)
        mutable.update {
            it.copy(
                drive = drive, devices = devices, device = null, images = emptyList(),
                image = null, thumbnail = null, downloaded = null,
                notice = if (devices.isEmpty()) "没有可浏览的设备目录" else "请选择设备",
            )
        }
    }

    fun selectDevice(device: DriveItem) = cloud("枚举设备样例", requireSameDrive = true) { drive ->
        val images = testImages(drive, device)
        mutable.update {
            it.copy(
                device = device, images = images, image = null, thumbnail = null, downloaded = null,
                notice = if (images.isEmpty()) "该设备没有 Demo 样例" else "请选择图片",
            )
        }
    }

    fun selectImage(device: DriveItem, selected: DriveItem) = cloud("读取图片元数据", requireSameDrive = true) { drive ->
        val image = readImage(drive, device.id, selected.id)
        mutable.update { it.copy(image = image, thumbnail = null, downloaded = null, notice = "已读取图片元数据") }
    }

    fun thumbnail(image: DriveItem) = cloud("获取缩略图", requireSameDrive = true) { drive ->
        val parentId = mutable.value.device?.id ?: throw DemoFailure("请重新选择设备")
        val current = readImage(drive, parentId, image.id)
        if (current.eTag != image.eTag || current.size != image.size) throw DemoFailure("图片已变化，请重新选择")
        val preview = repository.decodeThumbnail(thumbnail(image.id))
        mutable.update { it.copy(thumbnail = preview, notice = "缩略图读取成功") }
    }

    fun download(image: DriveItem) = cloud("下载并校验原图", requireSameDrive = true) { drive ->
        val parentId = mutable.value.device?.id ?: throw DemoFailure("请重新选择设备")
        val bytes = download(drive, parentId, image)
        val actual = repository.persistAndDigest(bytes)
        val source = mutable.value.uploaded?.takeIf { it.item.id == image.id }?.source
        mutable.update {
            it.copy(downloaded = actual, notice = when {
                source == null -> "原图已下载，请用上传设备的 SHA-256 核对"
                source == actual -> "原图与上传源文件的字节数及 SHA-256 一致"
                else -> "原图与上传源文件的校验结果不一致"
            })
        }
    }

    private fun cloud(label: String, requireSameDrive: Boolean = false, action: suspend DemoDrive.(Drive) -> Unit) =
        run(label) {
            repository.withDrive(::appendRequest) { drive ->
                val previous = mutable.value.drive
                if (previous != null && previous != drive) {
                    mutable.update { RemoteState(busy = true, signedIn = it.signedIn, drive = drive, requests = it.requests) }
                    if (requireSameDrive) throw DemoFailure("Drive 已变化，请重新浏览设备")
                }
                action(drive)
            }
        }

    private fun appendRequest(entry: String) {
        mutable.update { it.copy(requests = (it.requests + entry).takeLast(24)) }
    }

    private fun success(message: String) { mutable.update { it.copy(notice = message) } }

    private fun run(label: String, operation: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, notice = label, requests = emptyList()) }
        viewModelScope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: MsalUiRequiredException) {
                mutable.update { it.copy(notice = "会话需要交互授权，请点击 Microsoft 登录后重试") }
            } catch (e: MsalException) {
                val code = e.errorCode?.takeIf { it.matches(Regex("[a-zA-Z0-9_]{1,64}")) }.orEmpty()
                mutable.update { it.copy(notice = "Microsoft 登录或令牌获取失败 $code，可重试") }
            } catch (e: DemoFailure) {
                mutable.update { it.copy(notice = e.message.orEmpty()) }
            } catch (e: HttpFailure) {
                mutable.update { it.copy(notice = e.message.orEmpty()) }
            } catch (_: Exception) {
                mutable.update { it.copy(notice = "$label 失败，请重试") }
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }
}
