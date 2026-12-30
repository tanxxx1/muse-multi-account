package com.lzl.musemulti.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lzl.musemulti.R

/**
 * 账号进程保活前台服务（fix12）。
 *
 * 背景：账号页跑在独立进程 :accN，切后台去邮箱/验证器看验证码时，
 * 红魔等国产 ROM 会很快回收该进程，回来登录流程清零（老大录屏证据）。
 * fix10 的状态恢复救不回 auth 流程页，必须让进程别被回收。
 *
 * 方案：每个槽位一个 Service 子类，Manifest 绑定同一进程 :accN，
 * 账号页存活期间运行前台服务，进程优先级提到前台，系统不回收。
 * - 类型 specialUse（Android 14+ 合规：FOREGROUND_SERVICE_SPECIAL_USE
 *   权限 + Manifest 子类型说明），用途就是保活登录流程。
 * - 通知低调：低重要性渠道，标题「多账号运行中」，同包同 ID，
 *   多账号进程同时运行也只显示一条（后启动的替换先前的）。
 * - 通知权限未授予时降级：startForeground 照常调用，系统隐藏通知
 *   但服务照常运行，不崩、不阻塞登录。
 * - 启停：进账号页启动（进程内静态标记防重复启动）；切号时旧账号页
 *   不 finish，其服务继续保活旧进程；账号页真正退出（返回主界面/
 *   删除当前账号）时停止。删号清理进程直接 killProcess，服务随进程亡。
 * - START_NOT_STICKY：进程真被杀后不自动复活空服务，登录态已落盘，
 *   用户从桌面图标重进即可。
 */
abstract class KeepAliveService : Service() {

    abstract val slot: Int

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val accountId = intent?.getStringExtra(AccountActivity.EXTRA_ACCOUNT_ID)
        val accountName = intent?.getStringExtra(EXTRA_ACCOUNT_NAME)
        // 幂等：重复 start 只刷新通知，不叠加实例（Service 本身单例）。
        runCatching { startForeground(NOTIFICATION_ID, buildNotification(accountId, accountName), foregroundType()) }
            .onFailure {
                // 通知权限/系统限制导致 startForeground 失败时降级：
                // 服务退为普通后台服务尽量保活，绝不崩账号页。
                runCatching { startForeground(NOTIFICATION_ID, buildNotification(accountId, accountName)) }
            }
        started = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        started = false
        super.onDestroy()
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0

    private fun buildNotification(accountId: String?, accountName: String?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    L.t("多账号保活", "Keep-alive"),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = L.t("账号页运行期间保活进程，切后台看验证码回来不掉登录流程", "Keeps the account process alive while switching apps for verification codes")
                    setShowBadge(false)
                }
            )
        }
        // 点通知回到该账号页（带账号 ID，校验不过会回主界面，不串号）。
        val openIntent = Intent(this, Class.forName("com.lzl.musemulti.ui.Acc${slot}Activity"))
            .putExtra(AccountActivity.EXTRA_ACCOUNT_ID, accountId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val pending = PendingIntent.getActivity(
            this, slot, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(L.t("多账号运行中", "Multi-account running"))
            .setContentText(
                if (accountName.isNullOrBlank()) L.t("切后台看验证码，回来继续登录", "Switch apps for codes and come back to continue")
                else L.t("「$accountName」运行中 · 切后台回来不掉流程", "\"$accountName\" running · flow kept when switching apps")
            )
            .setContentIntent(pending)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "keep_alive"
        // 同包同 ID：多进程同时保活也只显示一条通知。
        private const val NOTIFICATION_ID = 1001
        const val EXTRA_ACCOUNT_NAME = "account_name"

        /** 本进程服务是否已启动，防 onResume 反复 start。进程级静态，切号进程互不影响。 */
        @Volatile
        private var started = false

        /** 进账号页时调用。已启动则跳过；后台启动被系统拒绝时静默降级不崩。 */
        fun start(context: Context, slot: Int, accountId: String, accountName: String) {
            if (started) return
            val cls = runCatching { Class.forName("com.lzl.musemulti.ui.KeepAlive${slot}Service") }
                .getOrNull() ?: return
            val intent = Intent(context, cls)
                .putExtra(AccountActivity.EXTRA_ACCOUNT_ID, accountId)
                .putExtra(EXTRA_ACCOUNT_NAME, accountName)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onSuccess { started = true }
            // 失败（如后台启动限制）不置位，下次 onResume 前台时再试。
        }

        /** 账号页真正退出时调用。切号不调用，旧进程继续保活。 */
        fun stop(context: Context, slot: Int) {
            val cls = runCatching { Class.forName("com.lzl.musemulti.ui.KeepAlive${slot}Service") }
                .getOrNull() ?: return
            runCatching { context.stopService(Intent(context, cls)) }
            started = false
        }
    }
}

/** 每槽位一个 Service 子类，Manifest 中绑定独立进程 :accN，与账号页同进程保活。 */
class KeepAlive0Service : KeepAliveService() { override val slot = 0 }
class KeepAlive1Service : KeepAliveService() { override val slot = 1 }
class KeepAlive2Service : KeepAliveService() { override val slot = 2 }
class KeepAlive3Service : KeepAliveService() { override val slot = 3 }
class KeepAlive4Service : KeepAliveService() { override val slot = 4 }
class KeepAlive5Service : KeepAliveService() { override val slot = 5 }
class KeepAlive6Service : KeepAliveService() { override val slot = 6 }
class KeepAlive7Service : KeepAliveService() { override val slot = 7 }
class KeepAlive8Service : KeepAliveService() { override val slot = 8 }
class KeepAlive9Service : KeepAliveService() { override val slot = 9 }
class KeepAlive10Service : KeepAliveService() { override val slot = 10 }
class KeepAlive11Service : KeepAliveService() { override val slot = 11 }
class KeepAlive12Service : KeepAliveService() { override val slot = 12 }
class KeepAlive13Service : KeepAliveService() { override val slot = 13 }
class KeepAlive14Service : KeepAliveService() { override val slot = 14 }
class KeepAlive15Service : KeepAliveService() { override val slot = 15 }
class KeepAlive16Service : KeepAliveService() { override val slot = 16 }
class KeepAlive17Service : KeepAliveService() { override val slot = 17 }
class KeepAlive18Service : KeepAliveService() { override val slot = 18 }
class KeepAlive19Service : KeepAliveService() { override val slot = 19 }
