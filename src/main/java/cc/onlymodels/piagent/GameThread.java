package cc.onlymodels.piagent;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * All Minecraft state is touched on the client thread. HTTP threads and the relay thread submit a
 * call and block until the next client tick drains the queue.
 */
public final class GameThread {
    private final ConcurrentLinkedQueue<Job<?>> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pending = new AtomicInteger();

    public <T> T call(Supplier<T> supplier, long timeoutMs) {
        Job<T> job = new Job<>(supplier);
        queue.add(job);
        pending.incrementAndGet();
        try {
            return job.future.get(Math.max(50, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new BridgeException("the game did not run the request in time (is it paused or loading?)");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof BridgeException be) {
                throw be;
            }
            throw new BridgeException(cause == null ? "game thread error" : cause.getMessage(), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BridgeException("interrupted while waiting for the game thread");
        } finally {
            job.done = true;
        }
    }

    public void post(Runnable runnable) {
        queue.add(new Job<>(() -> {
            runnable.run();
            return null;
        }));
        pending.incrementAndGet();
    }

    public int pending() {
        return pending.get();
    }

    public void drain(int maxJobs) {
        long budget = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(12);
        int done = 0;
        while (done < maxJobs && System.nanoTime() < budget) {
            Job<?> job = queue.poll();
            if (job == null) {
                break;
            }
            pending.decrementAndGet();
            if (job.done) {
                continue;
            }
            try {
                job.run();
            } catch (Throwable t) {
                job.future.completeExceptionally(t);
            }
            done++;
        }
    }

    private static final class Job<T> {
        final CompletableFuture<T> future = new CompletableFuture<>();
        final Supplier<T> supplier;
        volatile boolean done;

        Job(Supplier<T> supplier) {
            this.supplier = supplier;
        }

        @SuppressWarnings("unchecked")
        void run() {
            T value = supplier.get();
            future.complete(value);
        }
    }
}
