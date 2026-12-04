package mdm.collector;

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

        // One thread and a sleep after each poll: polls never overlap, and after a slow poll the
        // next one still waits a full interval instead of following at once on a struggling
        // database. Stopping at any moment is safe: a poll is one transaction, and the database
        // rolls back an unfinished one when the connection closes.
        while (true) {
            try {
                collector.pollOnce();
            } catch (Exception e) {
                log.log(Level.WARNING, "Poll failed, retrying at the next interval", e);
            }
            Thread.sleep(config.pollInterval());
        }
    }
}
