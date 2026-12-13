package dev.photolibrary.graphdemo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF285B97))) {
                val model: DemoViewModel = viewModel()
                DemoScreen(model) { model.signIn(this@MainActivity) }
            }
        }
    }
}

@Composable
private fun DemoScreen(model: DemoViewModel, signIn: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val local by model.local.collectAsStateWithLifecycle()
    val canUseDrive = model.configured && state.signedIn && !state.busy

    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("OneDrive Graph Demo", style = MaterialTheme.typography.headlineMedium)
                if (!model.configured) {
                    Text("配置 Entra Android 应用后重新构建，即可使用 Microsoft 登录。")
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(signIn, enabled = model.configured && !state.busy) { Text("Microsoft 登录") }
                    if (state.signedIn) {
                        OutlinedButton(model::signOut, enabled = !state.busy) { Text("退出") }
                    }
                }
                if (state.notice.isNotBlank()) Text(state.notice, color = MaterialTheme.colorScheme.primary)
                if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            item { HorizontalDivider() }
            item {
                Text("本机验证", style = MaterialTheme.typography.titleMedium)
                Text("设备 UUID  ${local?.deviceUuid ?: "读取中"}")
                Text("Worker 完成次数  ${local?.workerRuns ?: 0}")
                OutlinedButton(model::worker, enabled = !state.busy && local != null) { Text("运行本地 Worker") }
            }
            item { HorizontalDivider() }
            item {
                Text("OneDrive 验证", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(model::readDrive, enabled = canUseDrive) { Text("读取 Drive") }
                    OutlinedButton(model::initialize, enabled = canUseDrive) { Text("初始化目录") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(model::upload, enabled = canUseDrive) { Text("上传测试 JPEG") }
                    OutlinedButton(model::browse, enabled = canUseDrive) { Text("浏览设备") }
                }
                state.drive?.let { Text("Drive ${it.id.hint()}  ·  根项 ${it.rootId.hint()}") }
                state.folders?.let {
                    Text("PhotoLibrary ${it.libraryId.hint()}  ·  Devices ${it.devicesId.hint()}  ·  本机 ${it.ownId.hint()}")
                }
                state.uploaded?.let {
                    Text("已核验上传项 ${it.item.id.hint()}")
                    DigestText("源文件", it.source)
                }
            }
            items(state.devices, key = { "device-${it.id}" }) { device ->
                val name = device.name + if (device.name.equals(local?.deviceUuid, ignoreCase = true)) "（本机）" else ""
                OutlinedButton({ model.selectDevice(device) }, enabled = canUseDrive) { Text(name) }
            }
            state.device?.let { device ->
                item { Text("设备 ${device.name} 的样例", style = MaterialTheme.typography.titleMedium) }
                items(state.images, key = { "image-${it.id}" }) { image ->
                    TextButton({ model.selectImage(device, image) }, enabled = canUseDrive) { Text(image.name) }
                }
            }
            state.image?.let { image ->
                item {
                    Text("图片 ${image.id.hint()}  ·  ${image.size} 字节")
                    (image.takenAt ?: image.createdAt)?.let { Text("时间  $it") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ model.thumbnail(image) }, enabled = canUseDrive) { Text("获取缩略图") }
                        OutlinedButton({ model.download(image) }, enabled = canUseDrive) { Text("下载原图") }
                    }
                    state.thumbnail?.let {
                        Image(it.asImageBitmap(), contentDescription = "OneDrive 图片缩略图", modifier = Modifier.heightIn(max = 200.dp))
                    }
                    state.downloaded?.let { DigestText("下载文件", it) }
                }
            }
            if (state.requests.isNotEmpty()) {
                item { Text("最近请求", style = MaterialTheme.typography.titleMedium) }
                items(state.requests) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun DigestText(label: String, digest: Digest) {
    Text("$label  ${digest.bytes} 字节 · SHA-256")
    Text(digest.sha256, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
}

private fun String.hint() = if (length > 8) "…${takeLast(6)}" else "…"
