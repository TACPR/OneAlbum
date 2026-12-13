package com.onealbum.app.ui

import android.content.Context
import com.onealbum.app.R

// Earlier builds stored translated messages directly in backup records and work results.
internal fun Context.localizedCloudError(message: String): String {
    val resource = when (message) {
        "上次备份中断，将自动重试" -> R.string.cloud_backup_interrupted
        "OneDrive 云端副本不存在" -> R.string.cloud_backup_remote_missing
        "当前 OneDrive 账号已变化" -> R.string.cloud_backup_account_changed
        "没有照片读取权限" -> R.string.cloud_backup_photo_permission
        "OneDrive 连接或文件读取失败" -> R.string.cloud_backup_connection
        "备份失败" -> R.string.cloud_backup_failed
        "请使用原 OneDrive 账号重试" -> R.string.cloud_offline_original_account
        "请重新登录 OneDrive" -> R.string.cloud_offline_signin
        "离线保存失败，请重试" -> R.string.cloud_offline_save_failed
        "云端原文件已变化，请刷新后重新选择" -> R.string.cloud_offline_changed
        "下载期间云端原文件已变化，请刷新后重新选择" -> R.string.cloud_offline_changed_during
        "原文件大小已变化" -> R.string.cloud_offline_size
        "原文件分片长度无效" -> R.string.cloud_offline_invalid_part
        "原文件分片范围无效" -> R.string.cloud_offline_invalid_range
        "本地离线分片已变化" -> R.string.cloud_offline_local_changed
        "原文件响应超过声明大小" -> R.string.cloud_offline_oversize
        "原文件下载地址无效" -> R.string.cloud_offline_invalid_address
        "原文件下载跳转无效" -> R.string.cloud_offline_invalid_redirect
        "原文件下载跳转次数过多" -> R.string.cloud_offline_too_many_redirects
        "原文件编码不支持续传" -> R.string.cloud_offline_unsupported_encoding
        "未取得原文件下载地址" -> R.string.cloud_offline_no_address
        "原文件下载不完整" -> R.string.cloud_offline_incomplete
        "原文件下载" -> R.string.cloud_offline_http_download
        "复查云端原文件" -> R.string.cloud_offline_http_recheck
        "获取原文件下载地址" -> R.string.cloud_offline_http_address
        "请先绑定当前 OneDrive 账号" -> R.string.cloud_graph_bind
        "此版本只写入当前设备的备份目录" -> R.string.cloud_graph_current_device_only
        "旧备份目录仅供读取" -> R.string.cloud_graph_legacy_readonly
        "云端条目缺少父目录" -> R.string.cloud_graph_missing_parent
        "云端条目不属于当前 Drive" -> R.string.cloud_graph_wrong_drive
        "云端条目已变化，请刷新" -> R.string.cloud_graph_item_changed
        "云端索引需要当前 OneDrive 账号" -> R.string.cloud_graph_require_account
        "OneDrive 增量连接中断" -> R.string.cloud_graph_delta_interrupted
        "云端下载地址已过期，请刷新后重试" -> R.string.cloud_graph_expired_url
        "此版本保留 OneDrive 云端原件" -> R.string.cloud_graph_keep_original
        "备份来源或当前账号无效" -> R.string.cloud_graph_invalid_source
        "备份目标不是当前账号的设备目录" -> R.string.cloud_graph_invalid_destination
        "设备目录已变化" -> R.string.cloud_graph_changed_device_dir
        "无法读取待备份文件" -> R.string.cloud_graph_read_source
        "写入元数据期间云端媒体版本已变化" -> R.string.cloud_graph_metadata_changed
        "旧备份元数据仅供读取" -> R.string.cloud_graph_legacy_metadata_readonly
        "无法在设备上创建恢复文件" -> R.string.cloud_graph_create_local
        "无法写入设备存储" -> R.string.cloud_graph_write_local
        "OneDrive 根目录不可用" -> R.string.cloud_graph_root_unavailable
        "备份目录不存在" -> R.string.cloud_graph_folder_missing
        "备份目录归属已变化" -> R.string.cloud_graph_folder_owner_changed
        "无法确认新建目录" -> R.string.cloud_graph_confirm_folder
        "备份目录存在冲突或归属不匹配" -> R.string.cloud_graph_folder_conflict
        "备份目标已变化" -> R.string.cloud_graph_target_changed
        "OneDrive 上传会话地址无效" -> R.string.cloud_graph_upload_url
        "OneDrive 上传会话连接中断" -> R.string.cloud_graph_upload_interrupted
        "OneDrive 上传会话响应格式无效" -> R.string.cloud_graph_upload_response
        "云端版本已变化" -> R.string.cloud_graph_version_changed
        "云端版本或文件 SHA-256 不匹配" -> R.string.cloud_graph_hash_mismatch
        "无法确认云端文件的目录、大小或版本" -> R.string.cloud_graph_verify_remote
        "下载跳转缺少地址" -> R.string.cloud_graph_redirect_address
        "下载跳转次数超限" -> R.string.cloud_graph_redirect_limit
        "OneDrive 分页地址重复" -> R.string.cloud_graph_repeated_page
        "OneDrive 地址无效" -> R.string.cloud_graph_invalid_url
        "OneDrive API 地址无效" -> R.string.cloud_graph_invalid_api_url
        "OneDrive 登录已切换" -> R.string.cloud_auth_changed
        else -> return localizedCloudHttpError(message) ?: message
    }
    return getString(resource)
}

private val legacyOfflineHttpError = Regex("""(原文件下载|复查云端原文件|获取原文件下载地址) 失败（HTTP (\d{3})）""")
private val legacyGraphHttpError = Regex("""OneDrive 请求失败 \((\d{3})\)""")

private fun Context.localizedCloudHttpError(message: String): String? {
    legacyGraphHttpError.matchEntire(message)?.let { result ->
        return getString(R.string.cloud_graph_http_failed, result.groupValues[1].toInt())
    }
    val result = legacyOfflineHttpError.matchEntire(message) ?: return null
    return getString(
        R.string.cloud_offline_http_failed,
        localizedCloudError(result.groupValues[1]),
        result.groupValues[2].toInt()
    )
}
