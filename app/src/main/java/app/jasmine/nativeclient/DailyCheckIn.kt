package app.jasmine.nativeclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.TimeZone

private fun serviceDate(): Calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"))

private fun Calendar.dayKey(): Int = get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR)

internal class DailyCheckIn(
    private val gateway: ReaderGateway,
    account: AccountSession?,
    private val preferences: PrivatePreferences,
    private val lifecycle: Lifecycle,
    private val scope: CoroutineScope,
) {
    private val autoKey = account?.let { "daily_auto_${it.uid}" }
    val loggedIn = account != null
    var auto by mutableStateOf<Boolean?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var signed by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    private var dateKey = 0

    suspend fun load() {
        val key = autoKey ?: return
        auto = preferences.load(key) == "true"
    }

    fun setAuto(enabled: Boolean) {
        val key = autoKey ?: return
        if (saving || auto == null) return
        saving = true
        scope.launch {
            try {
                preferences.save(key, if (enabled) "true" else null)
                auto = enabled
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                message = "无法保存自动签到设置"
            } finally {
                saving = false
            }
        }
    }

    fun refresh() = runCheck(manual = false)

    fun sign() = runCheck(manual = true)

    private fun runCheck(manual: Boolean) {
        if (!loggedIn || busy) return
        val date = serviceDate()
        val key = date.dayKey()
        if (dateKey != key) {
            dateKey = key
            signed = false
            message = ""
        }
        if (signed) return
        busy = true
        message = ""
        scope.launch {
            try {
                val day = date.get(Calendar.DAY_OF_MONTH)
                if (manual) {
                    message = gateway.checkIn(day)
                    signed = true
                } else {
                    signed = gateway.dailyCheckInStatus(day)
                    if (!signed && auto == true && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        message = gateway.checkIn(day)
                        signed = true
                    }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                message = if (manual || auto == true) "签到失败，可手动重试" else "暂时无法查询签到状态"
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberDailyCheckIn(
    gateway: ReaderGateway,
    account: AccountSession?,
    preferences: PrivatePreferences,
    lifecycle: Lifecycle,
    settingsVisible: Boolean,
): DailyCheckIn {
    val scope = rememberCoroutineScope()
    val state = remember(gateway, account, lifecycle) { DailyCheckIn(gateway, account, preferences, lifecycle, scope) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { owner, _ ->
            resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state) { state.load() }
    val auto = state.auto
    LaunchedEffect(state, auto, resumed, settingsVisible) {
        if (!resumed || auto == null || (!settingsVisible && !auto)) return@LaunchedEffect
        var day = serviceDate().dayKey()
        state.refresh()
        while (true) {
            delay(30_000)
            val current = serviceDate().dayKey()
            if (day != current && !state.busy) {
                day = current
                state.refresh()
            }
        }
    }
    return state
}

@Composable
internal fun DailyCheckInCard(state: DailyCheckIn) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val canSign = state.loggedIn && state.auto != null && !state.busy && !state.signed
    val toggleEnabled = state.loggedIn && state.auto != null && !state.saving
    val waiting = state.loggedIn && (state.auto == null || state.busy)
    val subtitle = when {
        !state.loggedIn -> "登录后可签到"
        state.signed -> state.message.takeUnless { it == "今日已签到" }.orEmpty()
        state.message.isNotEmpty() -> state.message
        else -> "今日待签到"
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Color.Transparent,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f).heightIn(min = 64.dp)
                    .clickable(enabled = canSign, role = Role.Button, onClick = state::sign)
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val accent = state.loggedIn && (canSign || state.signed)
                JasmineIcon(JasmineGlyph.CheckIn, Modifier.size(22.dp),
                    color = if (accent) colors.primary else colors.onSurfaceVariant)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (state.signed) "今日已签到" else "每日签到", style = typography.titleMedium)
                    if (waiting) {
                        Box(Modifier.height(16.dp), contentAlignment = Alignment.CenterStart) {
                            JasmineLoadingDots("正在处理签到", width = 34.dp)
                        }
                    } else if (subtitle.isNotEmpty()) {
                        Text(subtitle, color = colors.onSurfaceVariant, style = typography.bodySmall)
                    }
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Switch(
                    checked = state.auto == true,
                    onCheckedChange = state::setAuto,
                    enabled = toggleEnabled,
                    modifier = Modifier.semantics { contentDescription = "自动签到" }
                        .drawWithContent { scale(0.85f) { this@drawWithContent.drawContent() } },
                )
                Text(
                    "自动签到",
                    modifier = Modifier.clearAndSetSemantics {},
                    color = colors.onSurfaceVariant,
                    style = typography.labelSmall,
                )
            }
        }
    }
}
