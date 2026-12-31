package dev.trafficlight.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trafficlight.app.BuildConfig
import dev.trafficlight.app.R
import dev.trafficlight.app.domain.DataExplanationUi
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.SourceStatus

@Composable
fun OnboardingScreen(
    declined: Boolean,
    onAuthorize: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val brand = stringResource(R.string.app_name)
    Box(
        modifier.fillMaxSize().background(
            Brush.radialGradient(
                colors = listOf(primary.copy(alpha = .18f), MaterialTheme.colorScheme.background),
                radius = 900f,
            ),
        ),
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.fillMaxWidth().widthIn(max = 520.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(R.drawable.ic_netrecorder_monochrome),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                        Spacer(Modifier.width(9.dp))
                        Text(brand, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = onDecline, enabled = !declined, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (declined) "暂未开启" else "暂不开启", fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(Modifier.height(22.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(112.dp).clip(RoundedCornerShape(38.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_netrecorder_monochrome),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(96.dp),
                        )
                    }
                }
                Spacer(Modifier.height(22.dp))
                Text(
                    "开始记录你的流量",
                    modifier = Modifier.fillMaxWidth().semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    "需要开启 Android 的“用量访问”，才能读取系统按应用汇总的流量。",
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                if (declined) {
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        Text(
                            "记录尚未开启，没有显示伪造的 0 B 首页。准备好后仍可从这里前往系统设置授权。",
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                        OnboardingInfoRow("量", "只读取用量与网络类型", "蜂窝与 Wi‑Fi 分开，不读取通知、消息或浏览内容。")
                        OnboardingInfoRow("安", "数据只保存在本机", "不需要账号，不上传流量历史，也不会进入云端同步。")
                        OnboardingInfoRow("始", "从本次授权后开始", "启用当天会标成部分首日；此前没有记录的时段保持未知。")
                    }
                }
                Spacer(Modifier.height(22.dp))
                Button(
                    onClick = onAuthorize,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("前往系统设置授权", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        Text("→", fontSize = 22.sp)
                    }
                }
                Text(
                    "授权必须由你在系统页面完成；应用不会代替你更改权限。",
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 18.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun OnboardingInfoRow(glyph: String, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            Text(glyph, color = MaterialTheme.colorScheme.onSecondaryContainer, fontWeight = FontWeight.ExtraBold)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun SettingsScreen(
    content: TrafficScreenState.Content,
    onBack: () -> Unit,
    onOpenAccessSettings: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val brand = stringResource(R.string.app_name)
    val context = LocalContext.current
    Column(modifier.fillMaxSize()) {
        SimpleBackHeader("设置", onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SettingsCard("用量访问") {
                Text(
                    if (content.accessPaused) "已暂停更新" else "已授权",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (content.accessPaused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                Text(
                    if (content.accessPaused) "旧记录仍可查看。重新授权后会再次检查并刷新，不会把缺少的数据填成 0。"
                    else "可以读取系统按应用汇总的蜂窝与 Wi‑Fi 用量。你随时可以在系统设置中撤回。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 5.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenAccessSettings, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(if (content.accessPaused) "重新授权" else "打开系统设置")
                    }
                    Button(onClick = onRetry, modifier = Modifier.weight(1f).heightIn(min = 48.dp), enabled = !content.accessPaused) {
                        Text("立即更新")
                    }
                }
            }

            SettingsCard("本机账本") {
                SettingsLine("开始记录", content.meta.startedText)
                SettingsLine("记账时区", content.meta.zoneId)
                SettingsLine("更新节奏", content.meta.scheduleText)
                SettingsLine("账本标识", content.meta.ledgerId)
                Text("时区在首次授权时固定；之后系统时区变化不会悄悄改写已记录日期。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }

            SettingsCard("近期更新") {
                if (content.history.isEmpty()) {
                    Text("暂无更新记录。完成一次刷新后会在这里显示成功或失败。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                } else {
                    content.history.forEach { item ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 5.dp).size(9.dp).clip(CircleShape).background(if (item.successful) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error))
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.description, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(item.occurredText, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"))
                            }
                        }
                    }
                }
            }

            SettingsCard(stringResource(R.string.about_title, brand)) {
                SettingsLine(stringResource(R.string.about_application), brand)
                SettingsLine(stringResource(R.string.about_version), BuildConfig.VERSION_NAME)
                SettingsLine(stringResource(R.string.about_installation), context.packageName)
                SettingsLine(
                    stringResource(R.string.about_distribution),
                    stringResource(
                        if (BuildConfig.DEBUG) R.string.about_distribution_internal
                        else R.string.about_distribution_release,
                    ),
                )
                Text(
                    stringResource(
                        if (BuildConfig.DEBUG) R.string.about_build_note_debug
                        else R.string.about_build_note_release,
                        brand,
                        BuildConfig.VERSION_NAME,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            SettingsCard(stringResource(R.string.about_license_title)) {
                SettingsLine(stringResource(R.string.about_license_label), stringResource(R.string.about_license))
                SettingsLine(stringResource(R.string.about_source_label), stringResource(R.string.about_source_url))
                SettingsLine(stringResource(R.string.about_upstream_label), stringResource(R.string.about_upstream))
                Text(
                    stringResource(R.string.about_upstream_note),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            DataExplanationCard(content.dashboard.explanation)
        }
    }
}

@Composable
fun ExplanationScreen(explanation: DataExplanationUi, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        SimpleBackHeader("数据说明", onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DataExplanationCard(explanation, showTitle = false)
        }
    }
}

@Composable
fun DataExplanationCard(explanation: DataExplanationUi, showTitle: Boolean = true) {
    SettingsCard(if (showTitle) "数据说明" else "流量口径") {
        ExplanationSection("来源", explanation.sources)
        ExplanationSection("覆盖", explanation.coverage)
        ExplanationSection("缺口", explanation.gaps)
        ExplanationSection("对账与冲突", explanation.conflicts)
        Text(explanation.safeNote, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun ExplanationSection(title: String, lines: List<String>) {
    Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp, bottom = 3.dp))
    lines.forEach { line ->
        Row(Modifier.padding(bottom = 4.dp)) {
            Text("•", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(7.dp))
            Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(bottom = 6.dp))
            content()
        }
    }
}

@Composable
private fun SettingsLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
fun SimpleBackHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Text("‹", fontSize = 30.sp, color = MaterialTheme.colorScheme.onSurface)
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, modifier = Modifier.semantics { heading() })
    }
}
