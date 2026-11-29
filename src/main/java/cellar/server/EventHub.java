package cellar.server;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Fans server-sent events out to every open tab. Each subscriber has its own bounded queue, so
 * one stalled browser cannot hold up the others; a subscriber that falls too far behind is dropped
 * and reconnects on its own.
 */
final class EventHub {

    private static final int QUEUE_LIMIT = 512;

    final class Subscriber implements AutoCloseable {
        private final BlockingQueue<String> queue = new LinkedBlockingQueue<>(QUEUE_LIMIT);
        private volatile boolean dropped;

        String poll(long timeout, TimeUnit unit) throws InterruptedException {
            return queue.poll(timeout, unit);
        }

        boolean dropped() {
            return dropped;
        }

        @Override
        public void close() {
            unsubscribe(this);
        }
    }

    private final CopyOnWriteArrayList<Subscriber> subscribers = new CopyOnWriteArrayList<>();

    Subscriber subscribe() {
        Subscriber subscriber = new Subscriber();
        subscribers.add(subscriber);
        publishPresence();
        return subscriber;
    }

    private void unsubscribe(Subscriber subscriber) {
        if (subscribers.remove(subscriber)) publishPresence();
    }

    void publish(String event, String json) {
        String frame = "event: " + event + "\ndata: " + json + "\n\n";
        for (Subscriber subscriber : subscribers) {
            if (!subscriber.queue.offer(frame)) {
                subscriber.dropped = true;
                subscribers.remove(subscriber);
            }
        }
    }

    int size() {
        return subscribers.size();
    }

    private void publishPresence() {
        publish("presence", "{\"clients\":" + subscribers.size() + "}");
    }
}
