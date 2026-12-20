package com.fengkao.timetable

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fengkao.timetable.ui.MainScaffold
import com.fengkao.timetable.ui.MainViewModel
import com.fengkao.timetable.ui.login.FetchProgressScreen
import com.fengkao.timetable.ui.login.LoginScreen
import com.fengkao.timetable.ui.theme.ColdStartSplashHost
import com.fengkao.timetable.ui.theme.TimetableTheme
import com.fengkao.timetable.ui.welcome.WelcomeScreen
import com.fengkao.timetable.widget.WidgetClicks
import com.fengkao.timetable.widget.WidgetUpdater

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var lastWidgetResumeAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleWidgetIntent(intent)
        setContent {
            TimetableTheme {
                AppRoot(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // 从旧版课表页返回时，重新导入旧课表数据到首页
        viewModel.reloadLegacySchedule()
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastWidgetResumeAt == 0L || now - lastWidgetResumeAt >= 4_000L) {
            lastWidgetResumeAt = now
            // 打开 App 即回写桌面 Widget（节流防冷启动连发两次后台刷新）
            WidgetUpdater.requestUpdateAll(this)
        }
    }

    /** 桌面 Widget / 学习通通知深链 */
    private fun handleWidgetIntent(intent: Intent?) {
        when (intent?.action) {
            WidgetClicks.ACTION_OPEN_COURSE -> {
                val key = intent.getStringExtra(WidgetClicks.EXTRA_COURSE_KEY)
                if (!key.isNullOrBlank()) viewModel.openCourseFromWidget(key)
            }
            com.fengkao.timetable.data.xuexitong.XuexitongNotifier.ACTION_OPEN_NOTICES ->
                viewModel.requestOpenNotices()
            com.fengkao.timetable.notify.NoteReminders.ACTION_OPEN_NOTES ->
                intent.getStringExtra(com.fengkao.timetable.notify.NoteReminders.EXTRA_COURSE)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { viewModel.openNotesForCourse(it) }
        }
    }
}

@Composable
private fun AppRoot(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ColdStartSplashHost(ready = state.bootstrapped) {
        // 校园融合：跳过 youwu 的欢迎/登录流程；教务登录在「课表」Tab 的旧版我的课表内完成
        MainScaffold(viewModel)
    }
}