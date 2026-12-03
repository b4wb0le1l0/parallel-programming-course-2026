package lab3;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

public class StudentAggregator implements Aggregator {
    private final Kit kit;
    private final ExecutorService workers;
    private final Map<String, Semaphore> slots = new HashMap<>();
    private final long reserve;
    private final boolean diagnostics;
    private final LongAdder calls = new LongAdder();
    private final LongAdder serviceNanos = new LongAdder();
    private final LongAdder waitNanos = new LongAdder();
    private final LongAdder expiredAtGate = new LongAdder();

    public StudentAggregator(Kit kit) {
        this.kit = kit;
        diagnostics = kit.intOption("stats", 0) == 1;
        workers = switch (kit.options().getOrDefault("mode", "virtual")) {
            case "blocking" -> Executors.newFixedThreadPool(kit.intOption("pool", 64));
            case "virtual" -> Executors.newVirtualThreadPerTaskExecutor();
            default -> throw new IllegalArgumentException("Expected blocking or virtual");
        };
        kit.limits().forEach((name, limit) -> slots.put(name, new Semaphore(limit)));
        reserve = TimeUnit.MILLISECONDS.toNanos(kit.intOption("reserveMs", 12));
    }

    private PriceResult fetch(Search search, PriceKey key) {
        Semaphore airline = slots.get(key.airline());
        try {
            long left = search.remainingNanos() - reserve;
            if (left <= 0) return PriceResult.TIMEOUT;
            long waiting = System.nanoTime();
            boolean acquired = airline.tryAcquire(left, TimeUnit.NANOSECONDS);
            if (diagnostics) waitNanos.add(System.nanoTime() - waiting);
            if (!acquired) {
                if (diagnostics) expiredAtGate.increment();
                return PriceResult.TIMEOUT;
            }
            try {
                for (int attempt = 0; attempt < 3; attempt++) {
                    left = search.remainingNanos() - reserve;
                    if (left <= 0) break;
                    long sent = System.nanoTime();
                    PriceResult result = kit.client().get(key, search.id(), Duration.ofNanos(left));
                    if (diagnostics) {
                        calls.increment();
                        serviceNanos.add(System.nanoTime() - sent);
                    }
                    if (result.kind() != PriceResult.Kind.ERR) return result;
                }
            } finally {
                airline.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return PriceResult.TIMEOUT;
    }

    @Override public CompletableFuture<Answer> search(Search search) {
        Map<PriceKey, CompletableFuture<PriceResult>> prices = new HashMap<>();
        for (Search.Route route : search.routes()) {
            for (Flight flight : route.flights()) {
                PriceKey key = flight.priceKey();
                if (!prices.containsKey(key)) {
                    prices.put(key, CompletableFuture.supplyAsync(() -> fetch(search, key), workers));
                }
            }
        }
        return CompletableFuture.allOf(prices.values().toArray(CompletableFuture[]::new))
                .thenApply(done -> {
                    List<Answer.RouteResult> results = new ArrayList<>();
                    for (Search.Route route : search.routes()) results.add(total(route, prices));
                    return Answer.of(search, results);
                });
    }

    private Answer.RouteResult total(Search.Route route, Map<PriceKey, CompletableFuture<PriceResult>> prices) {
        int sum = 0;
        boolean missing = false;
        for (Flight flight : route.flights()) {
            PriceResult reply = prices.get(flight.priceKey()).join();
            if (!reply.ok()) {
                missing = true;
                continue;
            }
            int price = reply.priceOf(flight.id());
            if (price < 0) return Answer.RouteResult.NO_SEATS;
            sum += price;
        }
        return missing ? Answer.RouteResult.UNPRICED : Answer.RouteResult.priced(sum);
    }

    @Override public void close() {
        workers.close();
        if (diagnostics) {
            double divisor = Math.max(1, calls.sum()) * 1e6;
            System.err.printf(Locale.ROOT, "mean call ms=%.2f, gate wait ms per call=%.2f, expired at gate=%d%n",
                    serviceNanos.sum()/divisor, waitNanos.sum()/divisor, expiredAtGate.sum());
        }
    }
}
