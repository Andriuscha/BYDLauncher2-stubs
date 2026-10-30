package com.ar.bydlauncher.push

import java.io.File

/**
 * Общие константы и протокол между демоном (app_process, uid=shell) и приложением.
 *
 * Транспорт: TCP 127.0.0.1:[PORT]. Сервер — приложение ([PushHub]), клиент — демон.
 * Текстовый протокол, одна строка = одно сообщение (UTF-8, '\n').
 *
 *  демон → app:  HELLO <apkStamp> <pid> <uid>
 *                RES <n>            (далее n строк: "<fid> <dev> <outcome...>")
 *                E <fid> <int> <double> <tsElapsedMs>
 *                H                  (heartbeat, раз в ~5 с)
 *  app → демон:  SUB <n>            (далее n строк: "<fid> <dev1,dev2,...>", затем "GO")
 *                QUIT
 */
internal object PushWire {
    const val PORT = 47931
    const val PROCESS_NAME = "bydlauncher_push"
    const val LOG_PATH = "/data/local/tmp/bydlauncher_push.log"
    const val DAEMON_CLASS = "com.ar.bydlauncher.push.PushDaemon"

    const val HEARTBEAT_MS = 5_000L
    const val FLUSH_MS = 200L

    /**
     * «Отпечаток» APK: размер:mtime(сек). Демон считает его по своему CLASSPATH, приложение —
     * по packageCodePath. Расхождение = демон из старой сборки → приложение шлёт QUIT и спавнит новый.
     */
    fun apkStamp(path: String?): String {
        val f = path?.split(':')?.firstOrNull()?.let { File(it) } ?: return "?"
        if (!f.exists()) return "?"
        return "${f.length()}:${f.lastModified() / 1000}"
    }
}
