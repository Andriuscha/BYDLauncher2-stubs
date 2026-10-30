package com.ar.bydlauncher.push

import android.content.Context
import android.os.Looper
import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Демон подписки на FID. Запускается приложением через ADB (uid=shell):
 *
 *   CLASSPATH=<base.apk> setsid app_process /system/bin --nice-name=bydlauncher_push \
 *       com.ar.bydlauncher.push.PushDaemon <port>
 *
 * Под shell-uid autoservice разрешает enableDevice (приложению — нет, SecurityException),
 * поэтому слушатели регистрирует именно демон, а события уходят приложению по loopback-TCP.
 *
 * Жизненный цикл: подключается к приложению (127.0.0.1:port), получает список подписок,
 * регистрирует слушатели и шлёт события пачками. При обрыве — снимает слушатели и переподключается;
 * если приложение недоступно дольше [GIVE_UP_MS] — завершается (приложение при необходимости
 * заспавнит нового).
 */
object PushDaemon {

    private const val TAG = "PushDaemon"
    private const val RECONNECT_MS = 2_000L
    private const val GIVE_UP_MS = 10 * 60_000L

    @JvmStatic
    fun main(args: Array<String>) {
        val port = args.getOrNull(0)?.toIntOrNull() ?: PushWire.PORT
        println("BOOT uid=${android.os.Process.myUid()} pid=${android.os.Process.myPid()} port=$port")
        System.out.flush()

        // Основной looper — ДО ActivityThread.systemMain (порядок как в OpenBYD EntryPoint).
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        val systemContext = acquireSystemContext()
        if (systemContext == null) {
            System.err.println("ERR: no system context")
            System.err.flush()
            exitProcess(2)
        }

        val session = Session(PermissiveContext(systemContext), port)
        // READY — сигнал для spawn-команды приложения (она ждёт его в логе).
        println("READY")
        System.out.flush()

        Thread({ session.run() }, "push-conn").apply { isDaemon = true }.start()

        // Keepalive: Looper.loop() держит main() живым.
        Looper.loop()
    }

    private fun acquireSystemContext(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("systemMain").invoke(null)
        at.getMethod("getSystemContext").invoke(thread) as? Context
    }.onFailure { Log.e(TAG, "system context failed: ${describe(it)}") }.getOrNull()

    private class Session(private val context: Context, private val port: Int) {

        private val stamp: String =
            PushWire.apkStamp(System.getenv("CLASSPATH") ?: System.getProperty("java.class.path"))

        fun run() {
            var lastContact = System.currentTimeMillis()
            while (true) {
                try {
                    Socket().use { s ->
                        s.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                        s.tcpNoDelay = true
                        lastContact = System.currentTimeMillis()
                        serve(s)
                        lastContact = System.currentTimeMillis()
                    }
                } catch (t: Throwable) {
                    Log.i(TAG, "session ended: ${describe(t)}")
                }
                if (System.currentTimeMillis() - lastContact > GIVE_UP_MS) {
                    Log.i(TAG, "app unreachable for ${GIVE_UP_MS / 1000}s — exit")
                    exitProcess(0)
                }
                Thread.sleep(RECONNECT_MS)
            }
        }

        private class Ev(val fid: Int, val i: Int, val d: Double, val ts: Long)

        private fun serve(s: Socket) {
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
            val writeLock = Any()
            val alive = AtomicBoolean(true)

            fun send(text: String) = synchronized(writeLock) {
                writer.write(text)
                writer.flush()
            }

            // События с вендорских binder-потоков копятся здесь; флашер шлёт последнее значение по FID.
            val lock = java.lang.Object()
            val pending = LinkedHashMap<Int, Ev>()
            var lastFlush = 0L

            val sink = PushSink { fid, i, d, ts ->
                synchronized(lock) {
                    pending[fid] = Ev(fid, i, d, ts)
                    if (pending.size == 1) lock.notifyAll()
                }
            }
            val registry = PushRegistry(context, sink)

            val flusher = Thread({
                var lastWrite = System.currentTimeMillis()
                try {
                    while (alive.get()) {
                        var batch: List<Ev>? = null
                        synchronized(lock) {
                            if (pending.isEmpty()) lock.wait(500)
                            if (pending.isNotEmpty()) {
                                val wait = PushWire.FLUSH_MS - (System.currentTimeMillis() - lastFlush)
                                if (wait > 0) lock.wait(wait)
                                batch = pending.values.toList()
                                pending.clear()
                                lastFlush = System.currentTimeMillis()
                            }
                        }
                        val b = batch
                        if (b != null) {
                            val sb = StringBuilder(b.size * 40)
                            for (e in b) sb.append("E ").append(e.fid).append(' ').append(e.i).append(' ')
                                .append(e.d).append(' ').append(e.ts).append('\n')
                            send(sb.toString())
                            lastWrite = System.currentTimeMillis()
                        } else if (System.currentTimeMillis() - lastWrite >= PushWire.HEARTBEAT_MS) {
                            send("H\n")
                            lastWrite = System.currentTimeMillis()
                        }
                    }
                } catch (t: Throwable) {
                    Log.i(TAG, "flusher stopped: ${describe(t)}")
                    runCatching { s.close() }
                }
            }, "push-flush").apply { isDaemon = true }

            try {
                send("HELLO $stamp ${android.os.Process.myPid()} ${android.os.Process.myUid()}\n")
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line == "QUIT" -> {
                            Log.i(TAG, "QUIT received")
                            registry.unsubscribeAll()
                            exitProcess(0)
                        }
                        line.startsWith("SUB ") -> {
                            val n = line.substring(4).trim().toInt()
                            val subs = ArrayList<Pair<Int, IntArray>>(n)
                            repeat(n) {
                                val parts = (reader.readLine() ?: error("EOF in SUB")).trim().split(' ')
                                subs += parts[0].toInt() to
                                    parts[1].split(',').map { it.toInt() }.toIntArray()
                            }
                            check(reader.readLine() == "GO") { "SUB not terminated by GO" }
                            val results = registry.subscribe(subs)
                            val sb = StringBuilder("RES ").append(results.size).append('\n')
                            for (r in results) sb.append(r.fid).append(' ').append(r.device)
                                .append(' ').append(r.outcome).append('\n')
                            send(sb.toString())
                            if (!flusher.isAlive && flusher.state == Thread.State.NEW) flusher.start()
                        }
                    }
                }
            } finally {
                alive.set(false)
                synchronized(lock) { lock.notifyAll() }
                registry.unsubscribeAll()
            }
        }
    }
}
