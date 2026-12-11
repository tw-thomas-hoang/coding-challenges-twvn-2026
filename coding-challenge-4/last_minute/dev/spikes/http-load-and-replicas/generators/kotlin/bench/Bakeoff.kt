package bench

import io.gatling.javaapi.core.CoreDsl.constantUsersPerSec
import io.gatling.javaapi.core.CoreDsl.scenario
import io.gatling.javaapi.core.Session
import io.gatling.javaapi.core.Simulation
import io.gatling.javaapi.http.HttpDsl.http
import io.gatling.javaapi.http.HttpDsl.status
import java.time.Duration
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.LongAdder
import org.HdrHistogram.Histogram
import org.HdrHistogram.Recorder

/**
 * Gatling open-model arm of the generator comparison: RATE users/s for DURATION_S seconds,
 * one GET per user. Records ordinary latency (send to response) and latency from the
 * user's scheduled start, where the schedule is first user start + (userId - 1) / RATE.
 * Prints one BENCH_RESULT line with both histograms in milliseconds at the end.
 */
class Bakeoff : Simulation() {
    private val rate = System.getenv("RATE")?.toInt() ?: 100
    private val durationSeconds = System.getenv("DURATION_S")?.toInt() ?: 2
    private val target = requireNotNull(System.getenv("TARGET")) { "TARGET env var is required" }

    private val firstStartNanos = AtomicLong(Long.MIN_VALUE)
    private val ordinary = Recorder(3)
    private val fromIntended = Recorder(3)
    private val startLag = Recorder(3)
    private val completed = LongAdder()
    private val badStatus = LongAdder()

    private val hubStateRequest = http("hub-state").get(target).check(status().saveAs("status"))

    private val traffic = scenario("open-arrivals")
        .exec(::recordStart)
        .exec(hubStateRequest)
        .exec(::recordCompletion)

    init {
        setUp(traffic.injectOpen(constantUsersPerSec(rate.toDouble()).during(Duration.ofSeconds(durationSeconds.toLong()))))
            .protocols(http.disableWarmUp())
            .maxDuration(Duration.ofSeconds(durationSeconds + 5L))
    }

    private fun recordStart(session: Session): Session {
        val now = System.nanoTime()
        if (firstStartNanos.compareAndSet(Long.MIN_VALUE, now)) println("BENCH_INJECTION_START")
        val intended = firstStartNanos.get() + (session.userId() - 1) * 1_000_000_000L / rate
        startLag.recordValue((now - intended).coerceAtLeast(0L))
        return session.set("intended", intended).set("sent", now)
    }

    private fun recordCompletion(session: Session): Session {
        val now = System.nanoTime()
        ordinary.recordValue(now - session.getLong("sent"))
        fromIntended.recordValue((now - session.getLong("intended")).coerceAtLeast(0L))
        completed.increment()
        if (!session.contains("status") || session.getInt("status") != 200) badStatus.increment()
        return session
    }

    private fun Histogram.toJson(): String =
        """{"p50_ms":%.3f,"p99_ms":%.3f,"p999_ms":%.3f,"max_ms":%.3f,"count":%d}""".format(
            Locale.ROOT,
            getValueAtPercentile(50.0) / 1e6,
            getValueAtPercentile(99.0) / 1e6,
            getValueAtPercentile(99.9) / 1e6,
            maxValue / 1e6,
            totalCount,
        )

    override fun after() {
        println(
            "BENCH_RESULT {\"offered\":${rate * durationSeconds},\"completed\":${completed.sum()}," +
                "\"bad_status\":${badStatus.sum()},\"ordinary\":${ordinary.intervalHistogram.toJson()}," +
                "\"from_intended\":${fromIntended.intervalHistogram.toJson()},\"start_lag\":${startLag.intervalHistogram.toJson()}}",
        )
    }
}
