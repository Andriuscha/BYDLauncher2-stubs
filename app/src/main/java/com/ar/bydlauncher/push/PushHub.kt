package com.ar.bydlauncher.push

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.ar.bydlauncher.adb.AdbClient
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/** Одно событие подписки. [name] — имя из [PushFids]; [atMs] — SystemClock.elapsedRealtime приложения. */
data class PushEvent(
    val fid: Int,
    val name: String,
    val intValue: Int,
    val doubleValue: Double,
    val atMs: Long,
)

/**
 * Приложение-сторона подписки на FID (шаг 1: «теневой» режим — только приём, логирование и
 * диагностика; опрос BmsReader остаётся единственным источником данных).
 *
 *  - держит loopback-сервер [PushWire.PORT], к которому подключается демон ([PushDaemon]);
 *  - при отсутствии демона запускает его через [AdbClient] (kill по имени + app_process);
 *  - отправляет демону список FID ([PushFids]), принимает таблицу результатов регистрации и поток событий;
 *  - [latest] / [events] / [dumpLines] — для следующих шагов (TripDetector и т. д.) и диагностики.
 *
 * Запускается из [com.ar.bydlauncher.service.BydBackgroundService]; start() идемпотентен.
 */
object PushHub {

    private const val TAG = "PushHub"
    private const val SUPERVISE_MS = 5_000L
    private const val SPAWN_RETRY_MIN_MS = 45_000L
    private const val SPAWN_RETRY_MAX_MS = 5 * 60_000L
    private const val SOCKET_TIMEOUT_MS = 20_000
    private const val STATUS_EVERY_MS = 60_000L
    // Пауза перед запуском нового демона при старте приложения
    private const val STARTUP_GRACE_MS = 15_000L
    private const val RECONNECT_GRACE_MS = 3_000L

    private class Counter {
        @Volatile var events = 0
        @Volatile var sessionEvents = 0   // с последнего (пере)подключения демона
        @Volatile var lastInt = 0
        @Volatile var lastDouble = 0.0
        @Volatile var lastAt = 0L
    }

    private val lock = Any()
    @Volatile private var running = false
    private lateinit var appContext: Context

    private val counters = ConcurrentHashMap<Int, Counter>()
    @Volatile private var results: List<PushResult> = emptyList()

    @Volatile var connected: Boolean = false
        private set
    @Volatile private var daemonPid = 0
    @Volatile private var daemonUid = -1
    @Volatile private var lastBeatAt = 0L
    @Volatile private var connectedAtMs = 0L
    @Volatile private var sessions = 0
    @Volatile private var spawns = 0
    @Volatile private var totalEvents = 0L
    @Volatile private var current: Socket? = null
    @Volatile private var serverBound = false
    @Volatile private var lastSpawnNote = "-"

    private val _events = MutableSharedFlow<PushEvent>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<PushEvent> = _events

    /** Последнее значение FID из пуша или null, если событий ещё не было. */
    fun latest(fid: Int): PushEvent? {
        val c = counters[fid] ?: return null
        if (c.events == 0) return null
        return PushEvent(fid, PushFids.nameOf(fid), c.lastInt, c.lastDouble, c.lastAt)
    }

    fun start(context: Context) {
        synchronized(lock) {
            if (running) return
            appContext = context.applicationContext
            running = true
            nextSpawnAt = SystemClock.elapsedRealtime() + STARTUP_GRACE_MS
        }
        PushJournal.init(appContext)
        Thread({ serverLoop() }, "push-server").apply { isDaemon = true }.start()
        Thread({ superviseLoop() }, "push-supervisor").apply { isDaemon = true }.start()
        Log.i(TAG, "started (${PushFids.all.size} fids)")
    }

    fun stop() {
        synchronized(lock) {
            if (!running) return
            running = false
        }
        runCatching { current?.close() }
        Log.i(TAG, "stopped")
    }

    // ─────────────────────────────────────────────
    //  Сервер: принимаем демон
    // ─────────────────────────────────────────────

    private var server: ServerSocket? = null

    private fun serverLoop() {
        while (running) {
            val ss = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PushWire.PORT))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "bind ${PushWire.PORT} failed: ${t.message}")
                serverBound = false
                sleepQuiet(10_000)
                continue
            }
            server = ss
            serverBound = true
            try {
                while (running) {
                    val s = ss.accept()
                    // Новый демон вытесняет старого.
                    runCatching { current?.close() }
                    current = s
                    Thread({ session(s) }, "push-session").apply { isDaemon = true }.start()
                }
            } catch (t: Throwable) {
                if (running) Log.w(TAG, "accept failed: ${t.message}")
            } finally {
                serverBound = false
                runCatching { ss.close() }
            }
        }
    }

    private fun session(s: Socket) {
        try {
            s.soTimeout = SOCKET_TIMEOUT_MS
            s.tcpNoDelay = true
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))

            val hello = reader.readLine()?.split(' ') ?: return
            if (hello.firstOrNull() != "HELLO" || hello.size < 4) {
                Log.w(TAG, "bad hello: $hello")
                return
            }
            val stamp = hello[1]
            val expected = PushWire.apkStamp(appContext.packageCodePath)
            if (stamp != "?" && stamp != expected) {
                // Демон из старой сборки: CLASSPATH зафиксирован при запуске — пусть умирает.
                Log.i(TAG, "stale daemon (stamp=$stamp, apk=$expected) -> QUIT")
                PushJournal.conn("stale daemon -> QUIT")
                writer.write("QUIT\n"); writer.flush()
                nextSpawnAt = 0L
                return
            }
            daemonPid = hello[2].toIntOrNull() ?: 0
            daemonUid = hello[3].toIntOrNull() ?: -1

            val sb = StringBuilder("SUB ").append(PushFids.all.size).append('\n')
            for (f in PushFids.all) sb.append(f.fid).append(' ').append(f.devicesCsv).append('\n')
            sb.append("GO\n")
            writer.write(sb.toString()); writer.flush()

            connected = true
            connectedAtMs = SystemClock.elapsedRealtime()
            sessions++
            lastBeatAt = SystemClock.elapsedRealtime()
            spawnFailures = 0
            Log.i(TAG, "daemon connected pid=$daemonPid uid=$daemonUid")
            PushJournal.conn("connected pid=$daemonPid session=$sessions")

            while (true) {
                val line = reader.readLine() ?: break
                lastBeatAt = SystemClock.elapsedRealtime()
                when {
                    line == "H" -> Unit
                    line.startsWith("E ") -> onEvent(line)
                    line.startsWith("RES ") -> {
                        val n = line.substring(4).trim().toInt()
                        val list = ArrayList<PushResult>(n)
                        repeat(n) {
                            val p = (reader.readLine() ?: error("EOF in RES")).split(' ', limit = 3)
                            list += PushResult(p[0].toInt(), p[1].toInt(), p.getOrElse(2) { "?" })
                        }
                        onResults(list)
                    }
                }
            }
        } catch (t: Throwable) {
            if (running) Log.i(TAG, "session ended: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            if (current === s) {
                if (connected) {
                    val upS = (SystemClock.elapsedRealtime() - connectedAtMs) / 1000
                    // Разрешаем быструю повторную попытку запуска/подключения
                    nextSpawnAt = SystemClock.elapsedRealtime() + RECONNECT_GRACE_MS
                    Log.i(TAG, "daemon disconnected after ${upS}s — scheduling quick restart in ${RECONNECT_GRACE_MS}ms")
                    PushJournal.conn("disconnected after ${upS}s")
                }
                connected = false
            }
            runCatching { s.close() }
        }
    }

    private fun onResults(list: List<PushResult>) {
        results = list
        counters.values.forEach { it.sessionEvents = 0 }
        val ok = list.count { it.live }
        Log.i(TAG, "subscription table: ok=$ok failed=${list.size - ok} of ${list.size}")
        for (r in list) {
            Log.i(TAG, "  ${PushFids.nameOf(r.fid)} fid=${r.fid} dev=${r.device} -> ${r.outcome}")
        }
        writeStatusFile()
    }

    private fun onEvent(line: String) {
        // E <fid> <int> <double> <ts>
        val p = line.split(' ')
        if (p.size < 5) return
        val fid = p[1].toIntOrNull() ?: return
        val i = p[2].toIntOrNull() ?: 0
        val d = p[3].toDoubleOrNull() ?: 0.0
        val now = SystemClock.elapsedRealtime()
        val c = counters.getOrPut(fid) { Counter() }
        val first = c.events == 0
        c.lastInt = i; c.lastDouble = d; c.lastAt = now
        c.events++
        c.sessionEvents++
        totalEvents++
        PushJournal.onPushEvent(fid, i, d, p[4].toLongOrNull(), now)
        if (first) Log.i(TAG, "first event ${PushFids.nameOf(fid)} fid=$fid int=$i double=$d")
        _events.tryEmit(PushEvent(fid, PushFids.nameOf(fid), i, d, now))
    }

    // ─────────────────────────────────────────────
    //  Надзор: запуск демона через ADB, статус
    // ─────────────────────────────────────────────

    @Volatile private var nextSpawnAt = 0L
    @Volatile private var spawnFailures = 0

    private fun superviseLoop() {
        var lastStatus = 0L
        while (running) {
            try {
                val now = SystemClock.elapsedRealtime()
                if (!connected && serverBound && now >= nextSpawnAt) {
                    spawnDaemon()
                    val delay = (SPAWN_RETRY_MIN_MS shl spawnFailures.coerceAtMost(3)).coerceAtMost(SPAWN_RETRY_MAX_MS)
                    nextSpawnAt = SystemClock.elapsedRealtime() + delay
                    spawnFailures++
                }
                // Демон молчит дольше таймаута (heartbeat раз в 5 с) — считаем зависшим.
                if (connected && now - lastBeatAt > SOCKET_TIMEOUT_MS) {
                    Log.w(TAG, "daemon silent — dropping connection")
                    runCatching { current?.close() }
                }
                if (now - lastStatus >= STATUS_EVERY_MS) {
                    lastStatus = now
                    logStatus()
                    writeStatusFile()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "supervise error: ${t.javaClass.simpleName}: ${t.message}")
            }
            sleepQuiet(SUPERVISE_MS)
        }
    }

    private fun spawnDaemon() {
        val adb = AdbClient.get(appContext)
        if (!adb.isConnected()) {
            lastSpawnNote = "ADB not connected"
            Log.i(TAG, "spawn skipped: ADB not connected")
            spawnFailures = 0   // это не провал демона — не раздуваем бэкофф
            nextSpawnAt = SystemClock.elapsedRealtime() + SUPERVISE_MS * 2
            return
        }
        spawns++
        // 1) Убиваем возможного зависшего демона по точному имени процесса
        val kill = "for p in \$(ps -A -o PID,NAME | awk '\$2==\"${PushWire.PROCESS_NAME}\"{print \$1}'); do kill -9 \$p; done"
        adb.shell(kill)

        // 2) Спавн процесса через app_process
        val log = PushWire.LOG_PATH
        val cmd = ": >$log; " +
                "CLASSPATH=${appContext.packageCodePath} setsid app_process /system/bin " +
                "--nice-name=${PushWire.PROCESS_NAME} ${PushWire.DAEMON_CLASS} ${PushWire.PORT} " +
                "</dev/null >$log 2>&1 & " +
                "for i in 1 2 3 4 5; do grep -q READY $log 2>/dev/null && break; sleep 1; done"
        val out = adb.shell(cmd)
        lastSpawnNote = if (out == null) "spawn dispatch failed" else "spawned"
        Log.i(TAG, "spawn #$spawns: $lastSpawnNote")
        PushJournal.conn("spawn #$spawns $lastSpawnNote")

        // Если демон не подключился — покажем хвост его лога
        sleepQuiet(3_000)
        if (!connected) {
            val tail = adb.shell("tail -n 15 $log 2>/dev/null")
            Log.w(TAG, "daemon not connected after spawn; log tail:\n${tail ?: "(no log)"}")
        }
    }

    // ─────────────────────────────────────────────
    //  Диагностика
    // ─────────────────────────────────────────────

    /** Таблица для логов / файла статуса / будущего экрана диагностики. */
    fun dumpLines(): List<String> {
        val now = SystemClock.elapsedRealtime()
        val res = results
        val lines = ArrayList<String>()
        val ok = res.count { it.live }
        lines += "push: connected=$connected server=$serverBound daemonPid=$daemonPid uid=$daemonUid " +
                "sessions=$sessions spawns=$spawns lastSpawn=\"$lastSpawnNote\" " +
                "subscribed=$ok/${PushFids.all.size} events=$totalEvents " +
                "sinceConnect=${if (connectedAtMs == 0L || !connected) "-" else "${(now - connectedAtMs) / 1000}s"} " +
                "beatAge=${if (lastBeatAt == 0L) "-" else "${(now - lastBeatAt) / 1000}s"}"
        for (f in PushFids.all) {
            val r = res.firstOrNull { it.fid == f.fid }
            val c = counters[f.fid]
            val age = c?.takeIf { it.events > 0 }?.let { "${(now - it.lastAt) / 1000}s" } ?: "-"
            lines += "${f.name.padEnd(14)} fid=${f.fid} dev=${r?.device ?: "-"} " +
                    "${r?.outcome ?: "no result"} events=${c?.events ?: 0} sess=${c?.sessionEvents ?: 0} " +
                    "int=${c?.lastInt ?: "-"} dbl=${c?.lastDouble ?: "-"} age=$age"
        }
        return lines
    }

    private fun logStatus() {
        val lines = dumpLines()
        Log.i(TAG, lines.first())
    }

    private fun writeStatusFile() {
        runCatching {
            val dir = appContext.getExternalFilesDir(null) ?: return
            File(dir, "push_status.txt").writeText(dumpLines().joinToString("\n") + "\n")
        }
    }

    private fun sleepQuiet(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { }
    }
}