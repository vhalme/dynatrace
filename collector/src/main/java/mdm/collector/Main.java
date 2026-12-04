package mdm.collector;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Polls pg_stat_statements every POLL_INTERVAL_SECONDS until stopped (Ctrl+C). */
public final class Main {

    public static void main(String[] args) throws InterruptedException {
        System.setProperty("java.util.logging.SimpleFormatter.format", "%1$tF %1$tT %4$s %5$s%6$s%n");
        Logger log = Logger.getLogger(Main.class.getName());

        Config config = Config.fromEnvironment(System.getenv());
        log.info("Starting: " + config);
        Collector collector = new Collector(config);

        // One thread, so polls never overlap and nothing is shared between threads.
        // Fixed delay, not fixed rate: after a slow poll the next one still waits a full interval,
        // instead of following at once on a database that is already struggling.
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                collector.pollOnce();
            } catch (Exception e) {
                // An exception escaping here would silently cancel every later poll.
                log.log(Level.WARNING, "Poll failed, retrying at the next interval: " + e.getMessage());
            }
        }, 0, config.pollInterval().toSeconds(), TimeUnit.SECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            scheduler.shutdown();
            try {
                scheduler.awaitTermination(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            collector.close();
            // No log line here: java.util.logging resets its handlers in its own shutdown hook.
        }));
        scheduler.awaitTermination(Long.MAX_VALUE, TimeUnit.DAYS);
    }
}
