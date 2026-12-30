package com.lzl.musemulti

import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃日志捕获（fix2 诊断用）：
 * 每个进程（含 :accN 账号子进程）在 attachBaseContext 最早期安装
 * UncaughtExceptionHandler，未捕获异常时把进程名、线程、完整异常链
 * 同步写到 filesDir/crash-last.txt，再交回系统默认处理（照常崩溃）。
 * 主进程 MainActivity 启动/回到前台时若文件存在，弹窗显示全文可复制，
 * 关闭后删除。只写本地文件，不联网、不含账号/登录态信息。
 */
object CrashLog {

    const val FILE_NAME = "crash-last.txt"

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val filesDir = context.filesDir
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(filesDir, thread, error) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                Process.killProcess(Process.myPid())
            }
        }
    }

    /** 主动记录一条非崩溃异常（如后缀设置失败），供主界面弹窗查看。 */
    fun record(context: Context, thread: Thread, error: Throwable) {
        runCatching { write(context.filesDir, thread, error) }
    }

    private fun write(filesDir: File, thread: Thread, error: Throwable) {
        val sw = StringWriter()
        PrintWriter(sw).use { pw ->
            pw.println("time: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            pw.println("process: " + runCatching { android.app.Application.getProcessName() }.getOrNull())
            pw.println("pid: " + Process.myPid())
            pw.println("thread: " + thread.name + " (id=" + thread.id + ")")
            pw.println("device: " + Build.MANUFACTURER + " " + Build.MODEL)
            pw.println("android: " + Build.VERSION.RELEASE + " (sdk=" + Build.VERSION.SDK_INT + ")")
            pw.println("suffixFailed: " + MuseMultiApp.suffixFailed)
            pw.println("--- stack trace ---")
            error.printStackTrace(pw)
        }
        val file = File(filesDir, FILE_NAME)
        file.outputStream().use { out ->
            out.write(sw.toString().toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    fun read(context: Context): String? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }
}
